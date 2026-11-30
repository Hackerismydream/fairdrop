"""安排到期边界回调，等队列、退款和主动查询都处理完，再独立对账。"""

import concurrent.futures
import csv
import hashlib
import json
import subprocess
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

from audit_payment import audit, rows, save


def run(port, work, directory, quota):
    base = f"http://127.0.0.1:{port}"
    admin = (work / "admin.token").read_text().strip()

    def api(method, path, body=None, token=admin):
        req = urllib.request.Request(
            base + path,
            method=method,
            data=None if body is None else json.dumps(body).encode(),
            headers={"Authorization": "Bearer " + token, "Content-Type": "application/json"},
        )
        try:
            with urllib.request.urlopen(req, timeout=120) as response:
                return json.load(response)
        except urllib.error.HTTPError as exc:
            raise RuntimeError(f"{method} {path} HTTP {exc.code}: {exc.read(400).decode()}") from exc

    start = api("GET", "/api/admin/bench/clock")["nowMs"]
    api(
        "PUT",
        "/api/admin/bench/payment-faults",
        {"closeAfterUpdate": 0.05, "relayAfterConfirm": 0.05, "extraCopies": 2, "refundFailRate": 0.2},
    )
    drop = api("POST", f"/api/admin/bench/drops?quota={quota}&priceCents=59900&paymentWindowMinutes=1")
    did, sku = drop["dropId"], drop["skuIds"][0]
    with (work / "users.csv").open() as f:
        users = list(csv.DictReader(f))
    if len(users) != quota * 3 // 2:
        raise ValueError("压测用户数不符")
    with concurrent.futures.ThreadPoolExecutor(20) as pool:
        list(
            pool.map(
                lambda u: api("POST", f"/api/drops/{did}/registrations", {"skuId": sku}, u["token"]), users
            )
        )
    api("POST", f"/api/admin/bench/drops/{did}/close?delayMs=1000")
    limit = time.monotonic() + 600
    while time.monotonic() < limit:
        if rows(f"SELECT winner_count FROM fd_order_issue WHERE drop_id={did}") == [[str(quota)]]:
            break
        time.sleep(2)
    else:
        raise TimeoutError("没有发完中签订单")

    def schedule(p):
        n = int.from_bytes(hashlib.sha256(("payment-race:" + p["orderNo"]).encode()).digest(), "big")
        at = p["expireAtMs"]
        path = f"/api/mock-channel/payments/{p['paymentNo']}/succeed"
        if p["source"] == "BACKFILL":
            if n % 10 < 3:
                api("POST", f"{path}?repeat=3&force=true&arriveAtMs={at - 200 + (n // 10) % 401}")
        elif n % 10 < 8:
            api("POST", f"{path}?repeat=3&force=true&arriveAtMs={at - 200 + (n // 10) % 401}")
        elif n % 10 == 8:
            (other,) = api("POST", f"/api/admin/bench/payments?dropId={did}&orderNo={p['orderNo']}")
            for no in (p["paymentNo"], other["paymentNo"]):
                api("POST", f"/api/mock-channel/payments/{no}/succeed?arriveAtMs={at - 3000 + n % 1900}")
        else:
            api("POST", path + "?repeat=0")

    def database_drained():
        return (
            rows(f"""SELECT
            (SELECT COUNT(*) FROM fd_order WHERE drop_id={did} AND status='PENDING_PAYMENT'),
            (SELECT COUNT(*) FROM fd_outbox WHERE event_type='BACKFILL' AND event_key LIKE '{did}:%' AND status='NEW'),
            (SELECT COUNT(*) FROM fd_refund r JOIN fd_order o ON o.id=r.order_id WHERE o.drop_id={did} AND r.status='PENDING')""")[
                0
            ]
            == ["0", "0", "0"]
        )

    last = start
    first = True
    while time.monotonic() < limit:
        payments = api("POST", f"/api/admin/bench/payments?dropId={did}")
        if first and len(payments) != quota:
            raise ValueError(f"预期 {quota} 张中签订单，实际 {len(payments)}")
        first = False
        if payments:
            with concurrent.futures.ThreadPoolExecutor(12) as pool:
                list(pool.map(schedule, payments))
            last = api("GET", "/api/admin/bench/clock")["nowMs"]
        ledger = api("GET", f"/api/admin/bench/channel?dropId={did}")
        if (
            database_drained()
            and not ledger["callbacksPending"]
            and api("GET", "/api/admin/bench/clock")["nowMs"] - last >= 40000
        ):
            # messages 包含 ready 和 unacknowledged。第七项由独立对账判断。
            q = subprocess.check_output(
                [
                    "docker",
                    "exec",
                    "fairdrop-rabbitmq-1",
                    "rabbitmqctl",
                    "-q",
                    "list_queues",
                    "name",
                    "messages",
                ],
                text=True,
            )
            counts = dict(line.split() for line in q.splitlines() if line.startswith("fairdrop.backfill"))
            if (
                all(counts.get(k) == "0" for k in ("fairdrop.backfill.bench", "fairdrop.backfill.dlq.bench"))
                and database_drained()
            ):
                save(directory / "channel.json", api("GET", f"/api/admin/bench/channel?dropId={did}"))
                save(directory / "faults.json", api("GET", f"/api/admin/bench/payment-faults?dropId={did}"))
                report = audit(did, directory)
                print(json.dumps(report, ensure_ascii=False), flush=True)
                failed = [f"{k}={n}" for k, n in report["violations"].items() if n]
                if failed or not report["valid"]:
                    save(directory / "FAILED", {"invariant": failed, "validity": report["missing"]})
                    raise ValueError("演练有效性或对账未通过")
                return
        time.sleep(2)
    raise TimeoutError(f"发售 {did} 十分钟内未排空")


if __name__ == "__main__":
    run(int(sys.argv[1]), Path(sys.argv[2]), Path(sys.argv[3]), int(sys.argv[4]))
