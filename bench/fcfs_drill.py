"""启动私有 JVM，达到库存进度后杀掉同一个子进程，再用原来的会话重试。"""

import base64
import signal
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


def run(jar, directory, count, work, controlled=False):
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        port = sock.getsockname()[1]
    boundary = directory / "confirm-boundary" if controlled else None
    if boundary:
        if count != 10000:
            raise ValueError("确认时序控制仅用于一万人的隔离冒烟")
        boundary.mkdir()
    logfile = directory / "app.log"
    child = load = None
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
        options = []
        if boundary:
            options = [f"--fairdrop.bench.fcfs-confirm-directory={boundary.resolve()}",
                       f"--fairdrop.bench.fcfs-recover-delivery={str(seeds == 0).lower()}",
                       "--logging.level.com.fairdrop.fcfs.infrastructure.RabbitOrders=DEBUG"]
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
                    "--fairdrop.ai.deepseek.base-url=http://127.0.0.1:9",
                    f"--fairdrop.bench.seed-users={seeds}",
                    f"--fairdrop.bench.token-file={work}/users.csv",
                    f"--fairdrop.bench.admin-token-file={work}/admin.token",
                    "--fairdrop.fcfs.reserve-grace=10s",
                    "--fairdrop.fcfs.reconcile-interval=2s",
                    f"--fairdrop.fcfs.listener.start-delay={delay}s",
                    *options,
                    "--logging.level.com.fairdrop.fcfs.application.Reconciliation=DEBUG",
                    "--logging.level.com.fairdrop.fcfs.application.FcfsOrderWriter=DEBUG",
                ],
                stdout=out,
                stderr=out,
            )

    def request(method, path, token, body=None):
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
        status, data, _ = request(method, path, token, body)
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
        selected = work / "cohort.csv"
        if len(cohort) != count:
            raise ValueError("压测账户数量不足")
        with selected.open("w") as file:
            writer = csv.DictWriter(file, fieldnames=["userId", "token"])
            writer.writeheader()
            writer.writerows(cohort)
        monitor.start()
        wait_until(
            lambda: (
                api("GET", f"/api/drops/{drop}/fcfs", admin)["sale"]["phase"] == "OPEN"
            ),
            30,
        )
        with (directory / "load.log").open("w") as log:
            load = subprocess.Popen(
                [
                    "java",
                    "--source",
                    "17",
                    "-Xmx1g",
                    "-XX:ActiveProcessorCount=4",
                    str(Path(__file__).with_name("LoadGen.java")),
                    "--fcfs",
                    "--base",
                    f"http://127.0.0.1:{port}",
                    "--drop",
                    str(drop),
                    "--sku",
                    str(sku),
                    "--out",
                    str(directory),
                    "--tokens",
                    str(selected),
                    "--concurrency",
                    "200",
                ],
                stdout=log,
                stderr=log,
            )

            def threshold():
                if load.poll() is not None:
                    raise RuntimeError("客户端在达到库存阈值以前退出")
                stock = remaining(sid, sku)
                if stock > quantity * 0.6:
                    return False
                if boundary:
                    receipt = json.loads((boundary / "confirmed.json").read_text())
                    order = receipt["order"]
                    if (order["saleId"], order["skuId"], order["dropId"]) != (sid, sku, drop):
                        raise ValueError("在途确认属于其他场次")
                    key = f"fcfs:{{{sid}:{order['stockBucket']}}}:resv"
                    value = subprocess.check_output(["docker", "exec", "fairdrop-redis-master-1", "redis-cli",
                        "--raw", "-n", "2", "HGET", key, str(order["userId"])], text=True).strip()
                    fields = value.split("|")
                    if fields != [order["orderNo"], str(sku), "R", str(order["acceptedAtMs"])]:
                        raise ValueError("杀进程前的确认单号、款式或预留状态不符")
                    save(boundary / "before-kill.json", dict(remaining=stock, reservation=fields,
                         user=order["userId"], sale=sid, bucket=order["stockBucket"], checkedMs=time.time_ns() // 1_000_000))
                return True

            wait_until(threshold, 90, interval=0.2)
            kill_at = time.time()
            child.kill()
            child.wait()
            time.sleep(5)
            restart_at = time.time()
            child = launch(0, 15)
            if load.wait(timeout=600):
                raise RuntimeError("客户端未能完成，请检查 load.log")
        attempts = []
        with (directory / "requests.csv").open() as file:
            for row in csv.DictReader(file):
                attempts.append(
                    dict(
                        user=int(row["user"]),
                        start=int(row["startMs"]) / 1000,
                        end=int(row["endMs"]) / 1000,
                        status=int(row["status"]),
                        result=row["result"],
                        orderNo=row["orderNo"],
                        visible=row.get("visible") == "true",
                        queryStatus=int(row["queryStatus"]) if row.get("queryStatus") else None,
                        queryAttempts=int(row["queryAttempts"]) if row.get("queryAttempts") else None,
                        queryStart=int(row["queryStartMs"]) / 1000 if row.get("queryStartMs") else None,
                        observed=int(row["observedMs"]) / 1000 if row.get("observedMs") else None,
                    )
                )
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
            interval=2,
        )
        lines = logfile.read_text().splitlines()
        skipped = {line.split()[-1] for line in lines if f"FCFS_SKIP {sid} " in line}
        dropped = [line.split()[-1] for line in lines if f"FCFS_DROP {sid} " in line]
        reclaimed = [line.split()[-1] for line in lines if f"FCFS_RECLAIM {sid} " in line]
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
            reclaimed,
            max(queue_depths),
            dead,
            count,
            boundary,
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
        if load and load.poll() is None:
            load.terminate()
            try:
                load.wait(10)
            except subprocess.TimeoutExpired:
                load.kill()
                load.wait()
        if child and child.poll() is None:
            child.terminate()
            try:
                child.wait(20)
            except subprocess.TimeoutExpired:
                child.kill()
                child.wait()


if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as temp:
        run(Path(sys.argv[1]), Path(sys.argv[2]), int(sys.argv[3]), Path(temp), "--confirm-boundary" in sys.argv[4:])
