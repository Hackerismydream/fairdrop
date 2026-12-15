"""本机球鞋演示和 README 截图数据。先用 FAIRDROP_SKIN=sneaker make run-e2e 启动后端。
运行 make demo-data 或 python3 scripts/demo_data.py --base-url http://127.0.0.1:8080。
可重跑，短信冷却时会等待。
"""

import argparse
import json
import re
import sys
import time
from datetime import datetime, timedelta
from http.client import HTTPConnection, HTTPException
from urllib.parse import urlsplit

FRIDAY = "【示例】周五球鞋 抽签发售"
SEED = "【示例】限量球鞋 首发登记"
RETRO = "【示例】复古跑鞋 补货登记"
NAMES = "阿宁 小林 老周 小夏 小鹿 阿杰 大伟 小满 小雨 阿青 小江 小何".split()
PORT = 8080
ERRORS = (RuntimeError, OSError, HTTPException, KeyError, ValueError)


class Busy(RuntimeError):
    pass


def api(path, token=None, data=None, method=None):
    method = method or ("GET" if data is None else "POST")
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    body = json.dumps(data) if data is not None else None
    for attempt in range(5):
        conn = HTTPConnection("127.0.0.1", PORT, timeout=30)
        try:
            conn.request(method, "/api" + path, body, headers)
            response = conn.getresponse()
            raw = response.read()
        finally:
            conn.close()
        try:
            result = json.loads(raw) if raw else {}
        except ValueError:
            raise RuntimeError(f"{method} /api{path} HTTP {response.status} 非 JSON 响应")
        if 200 <= response.status < 300:
            return result
        message = result.get("message") or result.get("detail") or response.reason
        message = re.sub(r"999999\d{11}[\dXx]|[\w.-]{24,}", "***", message, flags=re.ASCII)
        error = f"{method} /api{path} HTTP {response.status} {message}"
        retry = response.status == 429 or (response.status == 503 and (path == "/auth/code" or method == "GET"))
        if not retry or attempt == 4:
            if response.status == 503:
                raise Busy(error)
            raise RuntimeError(error)
        delay = max(1, int(response.getheader("Retry-After", "1")))
        print(f"{error}，等待 {delay} 秒", flush=True)
        time.sleep(delay)


def server_now():
    # 小数秒位数不固定，Python 3.11 之前的 fromisoformat 读不了，只取到秒
    return datetime.fromisoformat(api("/drops")["serverTime"][:19])


def phone(i):
    return f"1706990{i:04d}"


def login(i=None):
    number = "13800000000" if i is None else phone(i)
    # 登录失败可能已消费验证码，重新取码并遵守短信冷却。
    for attempt in range(3):
        code = api("/auth/code", data={"phone": number}).get("devCode")
        if not code:
            raise RuntimeError("未返回 devCode，请启用 dev profile")
        try:
            session = api("/auth/login", data={"phone": number, "code": code})
            break
        except Busy as exc:
            if attempt == 2:
                raise
            print(exc, flush=True)
            time.sleep(1)
    token = session["token"]
    if i is not None and not session["user"]["realNameVerified"]:
        first = f"99999919960606{i+1:03d}"
        weights = (7, 9, 10, 5, 8, 4, 2, 1, 6, 3, 7, 9, 10, 5, 8, 4, 2)
        check = sum(int(d) * w for d, w in zip(first, weights)) % 11
        api("/users/me/real-name", token, {
            "realName": NAMES[i], "idNumber": first + "10X98765432"[check]})
    return token


def find_drops(admin):
    found = {}
    page = 1
    while True:
        rows = api(f"/admin/drops?page={page}&size=100", admin)
        for d in rows["items"]:
            if d["skin"] == "sneaker" and d["status"] != "CANCELLED":
                found.setdefault(d["title"], d)
        if page * 100 >= rows["total"]:
            return found
        page += 1


def publish(admin, title, existing, now):
    if existing and existing["status"] != "DRAFT":
        print(f"{title} id={existing['id']} 已发布，跳过创建")
        return existing
    if title == FRIDAY:
        start = now - timedelta(minutes=1)
        close = now + timedelta(seconds=45)
        quotas = {42: 2, 43: 3}
    else:
        start = (now + timedelta(days=1)).replace(hour=20, minute=0, second=0, microsecond=0)
        close = start + timedelta(days=1)
        quotas = dict.fromkeys(range(40, 45), 10)
    form = dict(title=title, opensAt=start.isoformat(), closesAt=close.isoformat(),
                drawAt=(close + timedelta(seconds=35)).isoformat(), paymentWindowMinutes=30,
                skus=[dict(name=f"{size} 码", totalQuota=q, priceCents=69900)
                      for size, q in quotas.items()])
    if existing:
        draft = api(f"/admin/drops/{existing['id']}", admin, form, "PUT")
    else:
        draft = api("/admin/drops", admin, form)
    drop_id = draft["id"]
    published = api(f"/admin/drops/{drop_id}/publish", admin, method="POST")
    print(f"{title} id={drop_id} 已发布，北京时间 {start} 至 {close}", flush=True)
    return published


def wait_for(label, read, timeout=120):
    deadline = time.monotonic() + timeout
    while True:
        value = read()
        if value:
            return value
        if time.monotonic() >= deadline:
            raise RuntimeError(f"等待{label}超时，请重跑")
        time.sleep(1)


def register(drop, users, sizes, fresh=False):
    path = f"/drops/{drop['id']}/registrations"
    skus = {s["name"]: s["id"] for s in drop["skus"]}
    missing = []
    pending = []
    for token, size in zip(users, sizes):
        sku = skus[f"{size} 码"]
        if fresh:
            missing.append((token, sku))
            continue
        current = api(path + "/me", token)
        if current["status"] == "PROCESSING" and drop["phase"] != "OPEN":
            pending.append((token, sku))
        elif current["status"] != "REGISTERED":
            missing.append((token, sku))
        elif current["skuId"] != sku:
            raise RuntimeError(f"{drop['title']} 已登记其他鞋码")
    if missing and drop["phase"] != "OPEN":
        if pending or drop["phase"] != "CLOSED" or api(f"/drops/{drop['id']}/draw")["status"] != "PUBLISHED":
            raise RuntimeError(f"{drop['title']} 名单尚未确定，暂不重复建场")
        return False
    print(f"{drop['title']} 待补登记 {len(missing)} 人", flush=True)
    for token, sku in missing:
        api(path, token, {"skuId": sku})
    for token, sku in missing + pending:
        statuses = set()

        def confirmed():
            row = api(path + "/me", token)
            if row["status"] == "REGISTERED":
                if row["skuId"] != sku:
                    raise RuntimeError("登记鞋码不符")
                return True
            if row["status"] not in statuses:
                print(f"GET /api{path}/me HTTP 200 {row['status']} {row['message']}", flush=True)
                statuses.add(row["status"])
            return False

        wait_for(f"{drop['title']} id={drop['id']} 登记入名单", confirmed)
    action = f"新增 {len(missing)} 人" if missing else "跳过登记"
    print(f"{drop['title']} id={drop['id']} 已确认 {len(sizes)} 人，{action}", flush=True)
    return True


def draw(admin, drop_id):
    path = f"/drops/{drop_id}/draw"

    def freeze():
        if api(path)["status"] != "PENDING":
            return True
        if api(f"/admin/drops/{drop_id}/draw-readiness", admin)["ready"]:
            api("/admin" + path, admin, method="POST")
            print("管理员已冻结名单，等待公布", flush=True)
            return True
        return False

    wait_for("冻结", freeze)
    wait_for("公布", lambda: api(path)["status"] == "PUBLISHED")


def order_status(token, drop_id, pay):
    def mine():
        rows = api(f"/orders/me?dropId={drop_id}", token)["page"]["items"]
        return rows and rows[0]

    order = wait_for("生成订单", mine)
    if pay and order["status"] == "PENDING_PAYMENT":
        payment = api(f"/orders/{order['orderNo']}/payments", token, method="POST")
        api(f"/mock-channel/payments/{payment['paymentNo']}/succeed", token, method="POST")
        wait_for("付款确认", lambda: mine()["status"] == "PAID")
        return "已付款"
    if pay and order["status"] == "PAID":
        return "已付款，跳过支付"
    if not pay and order["status"] == "PENDING_PAYMENT":
        return "待付款"
    raise RuntimeError(f"发售 {drop_id} 订单状态已变化 {order['status']}")


def results(drop_id, users):
    for i, token in enumerate(users):
        me = api(f"/drops/{drop_id}/draw/me", token)
        result = me["drawResult"]
        rank = result["bucketRank"]
        if result["outcome"] == "WON":
            pay = me["skuName"] == "42 码" and rank == 1
            status = "中签 " + order_status(token, drop_id, pay)
        else:
            status = f"候补第 {result['waitlistPosition']} 位"
        print(f"id={drop_id} {NAMES[i]} {phone(i)} {me['skuName']} 第 {rank} 名 {status}")


def main():
    global PORT
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-url", default="http://127.0.0.1:8080")
    args = parser.parse_args()
    if not re.fullmatch(r"http://127\.0\.0\.1(?::[0-9]{1,5})?/?", args.base_url):
        parser.error("仅允许 http://127.0.0.1[:端口]")
    PORT = urlsplit(args.base_url).port
    if PORT == 0:
        parser.error("端口无效")
    if api("/skin").get("skin") != "sneaker":
        sys.exit("请用 FAIRDROP_SKIN=sneaker make run-e2e 启动 dev 后端")
    # 后端刚启动时接口先通、种子数据后写，等有了发售再登录管理员
    wait_for("种子数据", lambda: api("/drops")["drops"])
    admin = login()
    drops = find_drops(admin)
    seed = drops.get(SEED)
    if not seed:
        sys.exit(f"找不到自带发售 {SEED}")
    now = server_now()
    retro = drops.get(RETRO)
    tomorrow = (now + timedelta(days=1)).replace(hour=20, minute=0, second=0)
    if retro and retro["status"] != "DRAFT" and datetime.fromisoformat(retro["opensAt"]) != tomorrow:
        retro = None
    publish(admin, RETRO, retro, now)
    print("管理员已登录，准备 12 个演示账号", flush=True)
    users = [login(i) for i in range(12)]
    failure = None
    try:
        friday_demo(admin, drops, users)
    except ERRORS as exc:
        failure = f"{FRIDAY} {exc}"
        print(failure, file=sys.stderr)
    if not register(seed, users, [42] * 9 + [43] * 3):
        sys.exit("首发登记窗口已关闭，无法补登记")
    if failure:
        sys.exit(1)


def friday_demo(admin, drops, users):
    friday = drops.get(FRIDAY)
    sizes = [42] * 6 + [43] * 2
    if friday and friday["status"] != "DRAFT" and not register(friday, users, sizes):
        print("旧场已截止且名单不全，重新开场")
        friday = None
    if not friday or friday["status"] == "DRAFT":
        now = server_now()
        friday = publish(admin, FRIDAY, friday, now)
        if not register(friday, users, sizes, fresh=True):
            sys.exit("周五场未开放")
    draw(admin, friday["id"])
    results(friday["id"], users[:8])


if __name__ == "__main__":
    try:
        main()
    except ERRORS as exc:
        sys.exit(f"演示数据生成失败：{exc}")
