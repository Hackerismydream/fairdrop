"""启动私有 JVM，达到库存进度后杀掉同一个子进程，再用原来的会话重试。"""

import base64
import signal
import concurrent.futures
import csv
import datetime as dt
import http.client
import json
import random
import socket
import subprocess
import sys
import tempfile
import threading
import time
from collections import Counter
from pathlib import Path

from audit_payment import rows, save
from fcfs_audit import remaining, audit


def run(jar, directory, count, work):
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        port = sock.getsockname()[1]
    logfile = directory / "app.log"
    child = None
    monitor_stop = threading.Event()
    queue_depths = []

    def monitor_depth():
        # Management samples include ready and in-flight deliveries.
        auth = base64.b64encode(b"fairdrop:fairdrop").decode()
        while not monitor_stop.is_set():
            conn = http.client.HTTPConnection("127.0.0.1", 15674, timeout=2)
            try:
                conn.request(
                    "GET",
                    "/api/queues/%2F/fairdrop.fcfs-order.bench",
                    headers={"Authorization": "Basic " + auth},
                )
                resp = conn.getresponse()
                if resp.status == 200:
                    value = json.loads(resp.read())
                    if "messages" in value:
                        queue_depths.append(value["messages"])
            except (OSError, http.client.HTTPException):
                pass
            finally:
                conn.close()
            monitor_stop.wait(1)

    monitor = threading.Thread(target=monitor_depth, daemon=True)
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(143))

    def launch(seeds, delay):
        with logfile.open("a") as out:
            return subprocess.Popen(
                [
                    "java",
                    "-Xms512m",
                    "-Xmx2g",
                    "-XX:ActiveProcessorCount=4",
                    "-jar",
                    str(jar),
                    "--spring.profiles.active=dev,bench",
                    "--server.address=127.0.0.1",
                    f"--server.port={port}",
                    "--fairdrop.registration.ack-mode=SYNC_DB",
                    "--fairdrop.ai.provider=stub",
                    "--fairdrop.ai.deepseek.base-url=http://127.0.0.1:9",
                    f"--fairdrop.bench.seed-users={seeds}",
                    f"--fairdrop.bench.token-file={work}/users.csv",
                    f"--fairdrop.bench.admin-token-file={work}/admin.token",
                    "--fairdrop.fcfs.reserve-grace=10s",
                    "--fairdrop.fcfs.reconcile-interval=2s",
                    f"--fairdrop.fcfs.listener.start-delay={delay}s",
                    "--logging.level.com.fairdrop.fcfs.application.Reconciliation=DEBUG",
                    "--logging.level.com.fairdrop.fcfs.application.FcfsOrderWriter=DEBUG",
                ],
                stdout=out,
                stderr=out,
            )

    def http(method, path, token, body=None):
        connection = http.client.HTTPConnection("127.0.0.1", port, timeout=12)
        try:
            connection.request(
                method,
                path,
                None if body is None else json.dumps(body),
                {
                    "Authorization": "Bearer " + token,
                    "Content-Type": "application/json",
                },
            )
            response = connection.getresponse()
            return (
                response.status,
                json.loads(response.read() or b"{}"),
                int(response.getheader("Retry-After") or 1),
            )
        except (OSError, http.client.HTTPException):
            return 0, {}, 1
        finally:
            connection.close()

    def api(method, path, token, body=None):
        status, data, _ = http(method, path, token, body)
        if not 200 <= status < 300:
            raise RuntimeError(f"{method} {path} {status} {data.get('code')}")
        return data

    def wait_until(check, timeout, interval=0.3):
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            if child.poll() is not None:
                raise RuntimeError("演练 JVM 提前退出")
            if check():
                return
            time.sleep(interval)
        raise TimeoutError("等待演练条件超时")

    try:
        child = launch(count * 3, 15)
        wait_until(lambda: (work / "admin.token").exists(), 180)
        admin = (work / "admin.token").read_text().strip()
        with (work / "users.csv").open() as f:
            users = list(csv.DictReader(f))
        d = api("POST", "/api/admin/bench/drops?quota=10&priceCents=59900", admin)
        drop, sku = d["dropId"], d["skuIds"][0]
        for u in users[:3]:
            api("POST", f"/api/drops/{drop}/registrations", u["token"], {"skuId": sku})
        api("POST", f"/api/admin/bench/drops/{drop}/close?delayMs=1000", admin)
        wait_until(
            lambda: api("GET", f"/api/admin/drops/{drop}/fcfs", admin)[
                "backfillFinished"
            ],
            360,
        )
        clock = api("GET", "/api/admin/bench/clock", admin)["nowMs"] / 1000
        opening = clock + 10
        iso = lambda t: dt.datetime.fromtimestamp(t, dt.timezone.utc).isoformat(
            timespec="milliseconds"
        )
        sale = api(
            "POST",
            f"/api/admin/drops/{drop}/fcfs-sales",
            admin,
            dict(
                opensAt=iso(opening),
                closesAt=iso(opening + 180),
                stockBuckets=8,
                poolPercent=20,
                restocks=[dict(skuId=sku, quantity=count // 10)],
            ),
        )
        sid = sale["saleId"]
        quantity = sale["skus"][0]["quantity"]
        assert quantity == count // 10 + 7
        hot = [u for u in users[3:] if int(u["userId"]) % 8 == 0][: 3 * count // 10]
        other = [u for u in users[3:] if int(u["userId"]) % 8 != 0][: count - len(hot)]
        cohort = hot + other
        random.Random(16).shuffle(cohort)
        attempts = []
        monitor.start()

        def buy(u):
            uid = int(u["userId"])
            first_error = None
            while True:
                start = time.time()
                status, data, retry = http(
                    "POST",
                    f"/api/drops/{drop}/fcfs/purchases",
                    u["token"],
                    {"skuId": sku},
                )
                a = dict(
                    user=uid,
                    start=start,
                    end=time.time(),
                    status=status,
                    result=data.get("result", data.get("code", "")),
                    orderNo=data.get("orderNo", ""),
                )
                attempts.append(a)
                if status == 200:
                    stop = time.monotonic() + 30
                    while time.monotonic() < stop:
                        code, page, delay = http(
                            "GET", f"/api/orders/me?dropId={drop}", u["token"]
                        )
                        if code == 200 and any(
                            o["orderNo"] == a["orderNo"]
                            for o in page["pending"] + page["page"]["items"]
                        ):
                            a["visible"] = True
                            break
                        time.sleep(delay)
                    else:
                        a["visible"] = False
                if status not in (0, 503) or (status == 0 and uid % 10 == 3):
                    return
                first_error = first_error or start
                if time.time() + retry > first_error + 30:
                    return
                time.sleep(retry)

        wait_until(
            lambda: (
                api("GET", f"/api/drops/{drop}/fcfs", admin)["sale"]["phase"] == "OPEN"
            ),
            30,
        )
        with concurrent.futures.ThreadPoolExecutor(200) as pool:
            jobs = [pool.submit(buy, u) for u in cohort]
            wait_until(lambda: remaining(sid, sku) <= quantity * 0.6, 90, interval=0.2)
            kill_at = time.time()
            child.kill()
            child.wait()
            time.sleep(5)
            restart_at = time.time()
            child = launch(0, 15)
            for j in jobs:
                j.result()
        with (directory / "requests.csv").open("w") as f:
            w = csv.DictWriter(
                f,
                fieldnames=[
                    "user",
                    "start",
                    "end",
                    "status",
                    "result",
                    "orderNo",
                    "visible",
                ],
            )
            w.writeheader()
            w.writerows(attempts)
        final = {a["user"]: a for a in attempts}
        save(
            directory / "summary.json",
            dict(
                users=len(final),
                statuses=Counter(str(a["status"]) for a in final.values()),
                saleId=sid,
                killAt=kill_at,
                restartAt=restart_at,
                quantity=quantity,
            ),
        )
        wait_until(
            lambda: (
                rows(f"SELECT status FROM fd_fcfs_sale WHERE id={sid}") == [["SETTLED"]]
            ),
            600,
        )
        lines = logfile.read_text().splitlines()
        skipped = {line.split()[-1] for line in lines if f"FCFS_SKIP {sid} " in line}
        dropped = sum(f"FCFS_DROP {sid} " in line for line in lines)
        dead = api("GET", f"/api/admin/fcfs-sales/{sid}", admin)["deadLetters"]
        if not queue_depths:
            raise RuntimeError("没有取到队列采样")
        report = audit(
            directory,
            sid,
            sku,
            quantity,
            attempts,
            kill_at,
            restart_at,
            skipped,
            dropped,
            max(queue_depths),
            dead,
        )
        print(
            json.dumps(
                {
                    k: report[k]
                    for k in ("stockDiff", "missingOrders", "valid", "missing")
                }
            ),
            flush=True,
        )
        if not report["valid"]:
            raise ValueError("演练有效性未通过")
    finally:
        monitor_stop.set()
        if child and child.poll() is None:
            child.terminate()
            try:
                child.wait(20)
            except subprocess.TimeoutExpired:
                child.kill()
                child.wait()


if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as temp:
        run(Path(sys.argv[1]), Path(sys.argv[2]), int(sys.argv[3]), Path(temp))
