"""本地烟测。原版与候选各起两实例，共享本轮专用 MySQL 库与队列。"""
import csv
import datetime as dt
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import time
from contextlib import ExitStack
from urllib.error import HTTPError
from urllib.request import Request, urlopen

ROOT = Path(__file__).resolve().parents[2]
PORTS = (18271, 18272)
DB = "fairdrop_cache_smoke"
REDIS_DB = 14


def mysql(sql):
    return subprocess.check_output(
        ["bash", "-c", 'source bench/lib.sh; mysql_root -e "$1"', "cache-smoke", sql],
        cwd=ROOT, text=True).strip()


def redis(*args):
    return subprocess.check_output(["docker", "exec", "fairdrop-redis-master-1", "redis-cli",
                                    "--raw", "-n", str(REDIS_DB), *args], text=True).strip()


def http(node, method, path, token=None, body=None):
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    req = Request(f"http://127.0.0.1:{PORTS[node]}" + path, method=method, headers=headers,
                  data=json.dumps(body).encode() if body is not None else None)
    try:
        with urlopen(req, timeout=10) as res:
            return res.status, json.loads(res.read() or 'null')
    except HTTPError as exc:
        return exc.code, json.loads(exc.read())


def wait_for(fn, label, timeout=90):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        result = fn()
        if result:
            return result
        time.sleep(.25)
    raise RuntimeError(label)


def launch(stack, jar, work, node):
    log = work / f'app-{node}.log'
    stream = stack.enter_context(log.open('wb'))
    env = {k: v for k, v in os.environ.items() if k != 'DEEPSEEK_API_KEY'}
    env["FAIRDROP_REAL_NAME_PEPPER"] = hashlib.sha256(b'synthetic smoke only').hexdigest()
    proc = subprocess.Popen(["java", "-Xmx384m", "-XX:ActiveProcessorCount=3", "-jar", str(jar),
        "--spring.profiles.active=dev,bench", f"--server.port={PORTS[node]}", "--server.address=127.0.0.1",
        f"--spring.datasource.url=jdbc:mysql://127.0.0.1:13306/{DB}?characterEncoding=UTF-8&profileSQL=true&logger=Slf4JLogger&maxQuerySizeToLog=4096",
        f"--spring.data.redis.database={REDIS_DB}",
        "--fairdrop.registration.ack-mode=BROKER_CONFIRM",
        "--fairdrop.registration.rabbit.exchange=fairdrop.cache.smoke",
        "--fairdrop.registration.rabbit.queue=fairdrop.cache.smoke",
        "--fairdrop.registration.rabbit.dead-letter-exchange=fairdrop.cache.smoke.dlx",
        "--fairdrop.registration.rabbit.dead-letter-queue=fairdrop.cache.smoke.dlq",
        "--fairdrop.draw.freeze-margin=2s", "--fairdrop.draw.commit-lead=5s",
        "--fairdrop.draw.cancel-guard=1s", "--fairdrop.draw.beacon=fixed",
        "--fairdrop.ai.deepseek.base-url=http://127.0.0.1:9",
        f"--fairdrop.bench.seed-users={12 if node == 0 else 0}",
        f"--fairdrop.bench.token-file={work}/users.csv", f"--fairdrop.bench.admin-token-file={work}/admin",
        "--logging.pattern.console=%thread %logger %msg%n", "--logging.level.com.fairdrop.cache=DEBUG"],
        stdout=stream, stderr=subprocess.STDOUT, env=env)

    def stop():
        proc.terminate()
        try:
            proc.wait(timeout=15)
        except subprocess.TimeoutExpired:
            proc.kill()
            proc.wait()
    stack.callback(stop)

    def ready():
        if proc.poll() is not None:
            details = log.read_text(errors='replace').splitlines()
            causes = [line.strip() for line in details if 'Failed to start bean' in line
                      or line.startswith('Caused by:') or line.startswith('\tat com.fairdrop.')]
            for cause in causes[-30:]:
                print(cause, flush=True)
            raise RuntimeError(f"node {node} exited {proc.returncode}: {causes[-1] if causes else 'startup failed'}")
        return "压测初始化" in log.read_text(errors="replace")
    wait_for(ready, "应用未就绪")
    return log


def create(admin, title, close, draw):
    now = dt.datetime.now(dt.timezone(dt.timedelta(hours=8))).replace(tzinfo=None, microsecond=0)
    def stamp(seconds):
        return (now + dt.timedelta(seconds=seconds)).isoformat()
    status, body = http(0, "POST", "/api/admin/drops", admin, {
        "title": title, "opensAt": stamp(-10), "closesAt": stamp(close), "drawAt": stamp(draw),
        "paymentWindowMinutes": 15, "skus": [{"name": "smoke", "totalQuota": 4, "priceCents": 0}]})
    assert status == 201, (status, body)
    did = body["id"]
    status, result = http(0, "POST", f"/api/admin/drops/{did}/publish", admin)
    assert status == 200 and result["status"] == "PUBLISHED", (status, result)
    return did, body["skus"][0]["id"]


def request_sql(log, offset):
    # Connector/J 的执行回执，不计后台线程、连接管理和事务控制语句。
    with log.open('rb') as src:
        src.seek(offset)
        block = src.read().decode(errors='replace')
    # Connector/J 允许 SQL 跨多行。日志前缀选中本次请求线程，结束标记由驱动写入。
    return [m.group(1).strip() for m in re.finditer(
        r'^http-\S+-exec-\d+ [^\n]*?\[QUERY\]\s+(.*?)\s+\[Created on:',
        block, re.IGNORECASE | re.MULTILINE | re.DOTALL)]


def exercise(jar, candidate, idx):
    mysql(f"CREATE DATABASE IF NOT EXISTS {DB} CHARACTER SET utf8mb4; GRANT ALL ON {DB}.* TO 'fairdrop'@'%';")
    with tempfile.TemporaryDirectory() as temp, ExitStack() as stack:
        work = Path(temp)
        logs = [launch(stack, jar, work, n) for n in range(2)]
        admin = (work / "admin").read_text().strip()
        users = list(csv.reader((work / "users.csv").read_text().splitlines()))[1:]
        did, sku = create(admin, f"cache smoke {idx}", 180, 240)
        key = f"drop-page:v1:{did}"
        samples = []
        checks = {}
        if candidate:
            checks["prewarmed"] = json.loads(redis("HVALS", key))
            assert checks["prewarmed"]["status"] == "PUBLISHED"
            assert checks["prewarmed"]["skus"][0]["id"] == sku
            for node in range(2):
                wait_for(lambda: f"page subscriber evicted id={did}" in logs[node].read_text(), "发布通知")
                for _ in range(2):
                    assert http(node, "GET", f"/api/drops/{did}")[1]["drop"]["status"] == "PUBLISHED"
                trace = logs[node].read_text()
                for tier in ("shared", "local"):
                    assert f"page {tier} hit id={did}\n" in trace, (node, tier)
        for i in range(6):
            node = i % 2
            mark = logs[node].stat().st_size
            status, body = http(node, "POST", f"/api/drops/{did}/registrations", users[i][1], {"skuId": sku})
            observed = request_sql(logs[node], mark)
            sql = [stmt for stmt in observed if re.search(r'\bfd_\w+', stmt, re.I)]
            assert status == 200 and body["status"] == "REGISTERED", (status, body)
            assert any("fd_user" in s for s in sql), sql
            samples.append({"node": node, "user": int(users[i][0]), "status": body["status"],
                            "acceptedAt": body["acceptedAt"], "selects": sum(s.lower().startswith("select") for s in sql), "sql": sql,
                            "connection_sql": [stmt for stmt in observed if stmt not in sql]})
        def persisted():
            return int(mysql(f"SELECT COUNT(*) FROM {DB}.fd_registration WHERE drop_id={did}"))
        wait_for(lambda: persisted() == len(samples), "已确认登记未落库")
        offsets = [log.stat().st_size for log in logs]
        status, result = http(0, "POST", f"/api/admin/drops/{did}/cancel", admin, {"reason": "smoke"})
        assert status == 200 and result["status"] == "CANCELLED", result
        rejected = []
        for i in range(6,12):
            status, body = http(i % 2, "POST", f"/api/drops/{did}/registrations", users[i][1], {"skuId": sku})
            rejected.append({"user": int(users[i][0]), "http": status, "code": body.get("code")})
        after = sum(r["http"] // 100 == 2 for r in rejected)
        assert all(r["http"] == 404 and r["code"] == "DROP_NOT_FOUND" for r in rejected)
        landed = mysql(f"SELECT user_id FROM {DB}.fd_registration WHERE drop_id={did} ORDER BY user_id")
        assert set(map(int,landed.split())) == {s["user"] for s in samples}
        if candidate:
            checks["shared_after_cancel"] = redis("HVALS", key)
            assert checks["shared_after_cancel"] == ""
            for node in range(2):
                wait_for(lambda: f"page subscriber evicted id={did}" in logs[node].read_bytes()[offsets[node]:].decode(), "取消通知")
                assert http(node, "GET", f"/api/drops/{did}")[0] == 404
            checks["cancelled_nodes"] = [0,1]
            drawn, _ = create(admin, "cache smoke draw", 4, 18)
            draw_offsets = []
            for node in range(2):
                assert http(node, "GET", f"/api/drops/{drawn}")[1]["drop"]["status"] == "PUBLISHED"
                draw_offsets.append(logs[node].stat().st_size)
            checks["draw_views"] = []
            for node in range(2):
                wait_for(lambda: f"page subscriber evicted id={drawn}" in logs[node].read_bytes()[draw_offsets[node]:].decode(), "开奖通知")
                view = http(node, "GET", f"/api/drops/{drawn}")[1]["drop"]
                assert view["status"] == "DRAWN"
                checks["draw_views"].append(view)
            checks["drawn_nodes"] = [0,1]
        return {"variant": "candidate" if candidate else "original", "round": idx, "drop": did,
                "jar_sha256": hashlib.sha256(jar.read_bytes()).hexdigest(),
                "requests": samples, "after_cancel": rejected, "accepted_after_cancel": after,
                "persisted_users": list(map(int, landed.split())), "checks": checks}


if __name__ == '__main__':
    assert os.environ.get('FAIRDROP_COMPOSE_LOCK_HELD'), 'use smoke.sh'
    output = ROOT / "bench/results" / time.strftime("local-cache-smoke-%Y%m%d-%H%M%S")
    output.mkdir(parents=True)
    jars = (Path(os.environ["BASELINE_JAR"]), ROOT / "target/fairdrop-0.1.0-SNAPSHOT.jar")
    for idx in (1,2):
        for variant, jar in enumerate(jars):
            result = exercise(jar, bool(variant), idx)
            (output / f'{idx}-{variant}.json').write_text(json.dumps(result, ensure_ascii=False, indent=2))
            print(result["variant"], idx, [s["selects"] for s in result["requests"]],
                  "after_cancel", result["accepted_after_cancel"], flush=True)
