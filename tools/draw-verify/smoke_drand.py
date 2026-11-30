#!/usr/bin/env python3
"""在持有 compose 锁的本机 dev 上演练一场真实 quicknet 抽签。用短承诺窗口启动后端。"""

import argparse
import json
import secrets
import subprocess
import sys
import time
from datetime import datetime, timedelta, timezone
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import Request, urlopen


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, default=8080)
    args = parser.parse_args()
    base = f"http://127.0.0.1:{args.port}"

    def api(path, body=None, token=None):
        headers = {"Content-Type": "application/json"}
        if token:
            headers["Authorization"] = "Bearer " + token
        request = Request(base + "/api/" + path, None if body is None else json.dumps(body).encode(), headers)
        with urlopen(request, timeout=10) as response:
            return json.load(response)

    def login(phone):
        for attempt in range(2):
            try:
                code = api("auth/code", {"phone": phone})["devCode"]
                return api("auth/login", {"phone": phone, "code": code})["token"]
            except HTTPError as error:
                if error.code != 429 or attempt:
                    raise
                time.sleep(min(int(error.headers.get("Retry-After", "60")) + 1, 65))

    admin = login("13800000000")
    user = login("170" + f"{secrets.randbelow(100000000):08d}")
    # 演示地区码 + 合法日期与校验位，和浏览器走查使用相同的校验规则。
    prefix = "999999" + (datetime(1980, 1, 1) + timedelta(days=secrets.randbelow(10000))).strftime("%Y%m%d")
    prefix += f"{secrets.randbelow(1000):03d}"
    weights = [7, 9, 10, 5, 8, 4, 2, 1, 6, 3, 7, 9, 10, 5, 8, 4, 2]
    check = sum(int(c) * w for c, w in zip(prefix, weights)) % 11
    api("users/me/real-name", {"realName": "演示用户", "idNumber": prefix + "10X98765432"[check]}, user)
    now = datetime.now(timezone(timedelta(hours=8))).replace(tzinfo=None, microsecond=0)
    draft = api(
        "admin/drops",
        dict(
            title="公开信标冒烟",
            opensAt=(now - timedelta(minutes=1)).isoformat(),
            closesAt=(now + timedelta(seconds=10)).isoformat(),
            drawAt=(now + timedelta(seconds=45)).isoformat(),
            paymentWindowMinutes=5,
            skus=[dict(name="演示款", totalQuota=1)],
        ),
        admin,
    )
    drop = draft["id"]
    api(f"admin/drops/{drop}/publish", {}, admin)
    api(f"drops/{drop}/registrations", {"skuId": draft["skus"][0]["id"]}, user)
    deadline = time.monotonic() + 120
    previous = None
    while time.monotonic() < deadline:
        doc = api(f"drops/{drop}/draw")
        chain = json.loads(doc["configSnapshot"])["beacon"]["chain"]
        if chain["source"] != "drand":
            raise SystemExit("dev 信标应为 drand")
        if doc["status"] != previous:
            previous = doc["status"]
            print(f"drop={drop} status={previous}", flush=True)
        if previous == "PUBLISHED":
            if doc["commitment"]["entryCount"] != 1:
                raise SystemExit("演练用户未进入名单")
            return subprocess.call(
                [
                    sys.executable,
                    str(Path(__file__).with_name("verify_draw.py")),
                    "--base-url",
                    base,
                    "--drop",
                    str(drop),
                    "--log",
                    "--check-drand",
                ]
            )
        time.sleep(1)
    raise SystemExit(f"等待超时，drop={drop} status={previous}；可用复算脚本继续核对")


if __name__ == "__main__":
    sys.exit(main())
