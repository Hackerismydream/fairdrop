"""用标准 redis-app 代理切断两实例与 Redis 的连接，冷启动第二个 JVM。"""
import argparse
import json
import os
from pathlib import Path
import subprocess
import tempfile
import time
from contextlib import ExitStack
from urllib.error import URLError
from urllib.request import Request, urlopen

from smoke import DB, PORTS, ROOT, create, http, launch, mysql, redis, request_sql, wait_for


def proxy(enabled=None):
    url = 'http://127.0.0.1:8474/proxies/redis-app'
    req = Request(url, data=json.dumps({'enabled': enabled}).encode() if enabled is not None else None,
                  headers={'Content-Type': 'application/json'})
    with urlopen(req, timeout=5) as response:
        result = json.load(response)
    if enabled is not None:
        assert result['enabled'] == enabled
    return result


def subscribers():
    return int(redis('PUBSUB', 'NUMSUB', 'drop-page:changes:14').splitlines()[-1])


def browser_ready(vite):
    if vite.poll() is not None:
        raise RuntimeError('本地走查服务器未启动')
    try:
        with urlopen('http://127.0.0.1:15272/api/skin', timeout=2) as response:
            return response.status == 200
    except URLError:
        return False


def browser_check(did, stage, output):
    subprocess.run(['node', 'bench/cache/page.cjs', str(did), stage, str(output / (stage + '.png'))],
                   cwd=ROOT, check=True)


def exercise(output, browser, jar):
    mysql(f"CREATE DATABASE IF NOT EXISTS {DB} CHARACTER SET utf8mb4; GRANT ALL ON {DB}.* TO 'fairdrop'@'%';")
    state = proxy()
    assert state['enabled'] and state['upstream'] == 'redis-master:6379', state
    with tempfile.TemporaryDirectory() as temp, ExitStack() as stack:
        work = Path(temp)
        launch(stack, jar, work, 0)
        admin = (work / 'admin').read_text().strip()
        did, sku = create(admin, 'cache cold smoke', 300, 360)
        path = f'/api/drops/{did}'
        wait_for(lambda: subscribers() == 1, '第一实例未订阅')
        stack.callback(proxy, True)
        proxy(False)
        log = launch(stack, jar, work, 1)
        wait_for(lambda: '发售页缓存订阅未建立' in log.read_text(), '未观测到离线订阅失败')
        offset = log.stat().st_size
        status, offline = http(1, 'GET', path)
        sql = request_sql(log, offset)
        assert status == 200 and offline['drop']['skus'][0]['id'] == sku
        assert any('fd_drop_sku' in stmt for stmt in sql), sql
        if browser:
            vite = subprocess.Popen([ROOT / 'web/node_modules/.bin/vite', '--port', '15272', '--strictPort'],
                                    cwd=ROOT / 'web', env={**os.environ, 'FAIRDROP_API': f'http://127.0.0.1:{PORTS[1]}'},
                                    stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            stack.callback(vite.wait)
            stack.callback(vite.terminate)
            wait_for(lambda: browser_ready(vite), '浏览器入口未就绪')
            browser_check(did, 'offline', output)
        proxy(True)
        wait_for(lambda: subscribers() == 2, '冷启动实例连接恢复后未订阅')
        for _ in range(2):
            assert http(1, 'GET', path)[1]['drop']['status'] == 'PUBLISHED'
        assert f'page local hit id={did}\n' in log.read_text()
        mark = log.stat().st_size
        before = time.monotonic()
        result, cancelled = http(0, 'POST', f'/api/admin/drops/{did}/cancel', admin, {'reason': 'cache smoke recovery'})
        assert result == 200 and cancelled['status'] == 'CANCELLED'
        # 这一段不向第二实例发请求。只有订阅回调会写这行，TTL 清除会得到 resident=false。
        event = f'page subscriber evicted id={did} resident=true'
        wait_for(lambda: event in log.read_bytes()[mark:].decode(), '未收到使驻留快照失效的广播', timeout=20)
        elapsed = round((time.monotonic() - before) * 1000)
        http_after, after = http(1, 'GET', path)
        assert http_after == 404 and after['code'] == 'DROP_NOT_FOUND'
        result = {'drop': did, 'cold_http': status, 'offline_detail': offline, 'offline_request_sql': sql,
                'subscribers_after_recovery': subscribers(), 'subscriber_callback': event,
                'cancel_to_eviction_ms': elapsed, 'after_http': http_after, 'after_code': after['code'],
                'proxy_restored': proxy()['enabled']}
        (output / 'recovery.json').write_text(json.dumps(result, indent=2, ensure_ascii=False))
        if browser:
            browser_check(did, 'cancelled', output)
        result['browser'] = browser
        return result


if __name__ == '__main__':
    assert os.environ.get('FAIRDROP_COMPOSE_LOCK_HELD'), 'use smoke.sh --cold-start'
    options = argparse.ArgumentParser()
    options.add_argument('--browser', action='store_true')
    options.add_argument('--jar', type=Path, default=ROOT / 'target/fairdrop-0.1.0-SNAPSHOT.jar')
    args = options.parse_args()
    output = ROOT / 'bench/results' / time.strftime('local-cache-cold-smoke-%Y%m%d-%H%M%S')
    output.mkdir(parents=True)
    result = exercise(output, args.browser, args.jar)
    (output / 'recovery.json').write_text(json.dumps(result, indent=2, ensure_ascii=False))
    print('cold-start smoke', result['cold_http'], result['subscriber_callback'], result['after_http'])
