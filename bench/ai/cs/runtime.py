"""Local, loopback-only bench JVM. Each run owns its database, process and temp directory."""

import contextlib
import csv
import datetime as dt
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import socket
import subprocess
import tempfile
import time
import urllib.error
import urllib.request
from zoneinfo import ZoneInfo

ROOT = Path(__file__).resolve().parents[3]
HERE = Path(__file__).resolve().parent
SEED = json.loads((HERE / "seed.json").read_text())
SEED_ZONE = ZoneInfo(SEED["timezone"])


def check(condition, why):
    if not condition:
        raise RuntimeError(why)


def save(path, value):
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n")


def verify_manifest():
    manifest = json.loads((HERE / "MANIFEST.json").read_text())
    for name, expected in manifest["sha256"].items():
        check(
            hashlib.sha256((HERE / name).read_bytes()).hexdigest() == expected,
            name + " hash changed",
        )
    return manifest["sha256"]


def port():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


def mysql(statement, database=None, *, container):
    args = [
        "docker",
        "exec",
        "-i",
        container,
        "sh",
        "-c",
        'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -N -B --default-character-set=utf8mb4 -uroot "$@"',
        "sh",
    ]
    if database:
        args.append(database)
    return subprocess.check_output(args, input=statement, text=True).splitlines()


def wait(read, predicate=bool, timeout=75):
    until = time.monotonic() + timeout
    while time.monotonic() < until:
        result = read()
        if predicate(result):
            return result
        time.sleep(0.25)
    raise TimeoutError("等待业务状态超时")


class App:
    def __init__(self, run, internal, container):
        self.mysql_container = container
        self.public, self.internal, self.run, self.secret = (
            port(),
            port(),
            run,
            internal,
        )
        self.db = "fd_cs_bench_" + secrets.token_hex(8)

    def sql(self, statement):
        return mysql(statement, self.db, container=self.mysql_container)

    def request(
        self, path, payload=None, token=None, headers=None, method=None, stream=False
    ):
        internal = path.startswith("/internal/")
        hdr = dict(headers or {})
        if internal:
            hdr["x-api-key"] = self.secret
        if token:
            hdr["Authorization"] = "Bearer " + token
        hdr["Content-Type"] = "application/json"
        req = urllib.request.Request(
            "http://127.0.0.1:%d%s"
            % (self.internal if internal else self.public, path),
            data=None
            if payload is None
            else json.dumps(payload, ensure_ascii=False).encode(),
            headers=hdr,
            method=method,
        )
        try:
            response = urllib.request.urlopen(req, timeout=200)
        except urllib.error.HTTPError as error:
            # The code and path suffice for fixture diagnostics. Never dump the body or headers.
            try:
                code = json.loads(error.read()).get("code", "")
            except (ValueError, TypeError):
                code = ""
            raise urllib.error.HTTPError(
                req.full_url,
                error.code,
                str(code) + " " + path,
                {"Retry-After": error.headers.get("Retry-After", "")},
                None,
            ) from None
        with response:
            if stream:
                return response.read().decode()
            raw = response.read()
            return json.loads(raw) if raw else None

    def clock(self, instant=None):
        self.request("/internal/bench/ai/cs/clock", {"instant": instant})

    def counters(self):
        return self.request("/internal/bench/ai/cs/runs/" + self.run + "/counters")[
            "reusedCalls"
        ]


@contextlib.contextmanager
def launch(run, out, stub, concurrency, max_calls, extra=(), *, instance=None):
    if instance is None:
        check(os.environ.get("FAIRDROP_COMPOSE_LOCK_HELD"), "缺少 compose 锁")
        mysql_container, mysql_port = "fairdrop-mysql-1", 13306
    else:
        check(stub, "专用测试实例只用于回环模型桩")
        mysql_container, mysql_port = instance["containers"]["mysql"], instance["ports"]["mysql"]
    model_key = os.environ.pop("DEEPSEEK_API_KEY", None)
    if stub:
        model_key = "local-stub"
    check(model_key, "需要提供评测凭据")
    app = App(run, secrets.token_urlsafe(32), mysql_container)
    mysql(
        "CREATE DATABASE "
        + app.db
        + " DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci",
        container=mysql_container,
    )
    try:
        mysql("GRANT ALL ON " + app.db + ".* TO 'fairdrop'@'%'", container=mysql_container)
        with tempfile.TemporaryDirectory(prefix="fd-cs-") as temporary:
            work = Path(temporary)
            env = os.environ.copy()
            env["FAIRDROP_AI_INTERNAL_TOKEN"] = app.secret
            if not env.get("FAIRDROP_REAL_NAME_PEPPER"):
                env["FAIRDROP_REAL_NAME_PEPPER"] = next(
                    line.partition("=")[2].strip()
                    for line in (ROOT / ".env.example").read_text().splitlines()
                    if line.startswith("FAIRDROP_REAL_NAME_PEPPER=")
                )
            env["DEEPSEEK_API_KEY"] = model_key
            del model_key
            cfg = {
                "server.address": "127.0.0.1",
                "server.port": app.public,
                "spring.profiles.active": "dev,bench",
                "spring.datasource.url": f"jdbc:mysql://127.0.0.1:{mysql_port}/{app.db}?characterEncoding=UTF-8",
                "fairdrop.cs.enabled": "true",
                "fairdrop.internal.enabled": "true",
                "fairdrop.internal.port": app.internal,
                "fairdrop.cs.agent.work-dir": work / "agent",
                "fairdrop.cs.agent.project-dir": ROOT / "cs-agent",
                "fairdrop.cs.max-open-per-user": 1000,
                "fairdrop.cs.daily-new-per-user": 100000,
                "fairdrop.bench.cs.seed-clock": "true",
                "fairdrop.bench.cs.run-id": run,
                "fairdrop.bench.cs.counter-dir": out / "counter",
                "fairdrop.bench.seed-users": 13,
                "fairdrop.bench.token-file": work / "users.csv",
                "fairdrop.bench.admin-token-file": work / "admin",
                "fairdrop.cache.enabled": "false",
                "fairdrop.cs.agent.prompt-version": "v1",
                "fairdrop.registration.ack-mode": "SYNC_DB",
                "fairdrop.ratelimit.registration-enabled": "false",
                "fairdrop.draw.beacon": "fixed",
                "fairdrop.draw.fixed-seed": SEED["beacon"]["fixedSeed"],
                "fairdrop.draw.genesis": SEED["beacon"]["genesis"],
                "fairdrop.draw.period": SEED["beacon"]["period"],
                "fairdrop.draw.commit-lead": str(SEED["beacon"]["commitLeadSeconds"])
                + "s",
                "fairdrop.payment.backfill-window": "24h",
                "fairdrop.ai.features.cs-agent.enabled": "true",
                "fairdrop.ai.provider": "deepseek",
                "fairdrop.ai.features.cs-agent.max-concurrency": concurrency,
                "fairdrop.ai.features.cs-agent.acquire-timeout": "120s",
                "fairdrop.ai.features.cs-agent.daily-cost-cap-yuan": 384,
                "fairdrop.ai.features.cs-agent.daily-call-cap": 2000,
            }
            if stub:
                cfg["fairdrop.ai.deepseek.messages-base-url"] = stub
            cfg.update(dict(extra))
            if instance is not None:
                routes = instance["ports"]
                cfg.update({
                    "spring.config.location": "classpath:/",
                    "spring.data.redis.host": "127.0.0.1",
                    "spring.data.redis.port": routes["redis"],
                    "spring.rabbitmq.host": "127.0.0.1",
                    "spring.rabbitmq.port": routes["rabbit"],
                    "fairdrop.registration.management.url": "http://127.0.0.1:" + str(routes["management"]),
                })
                env["FAIRDROP_CS_TEST_DATABASE"] = app.db
            jar = ROOT / "target/fairdrop-0.1.0-SNAPSHOT.jar"
            check(jar.is_file(), "请先 make package")
            java = ["java", "-jar", str(jar)]
            fixture = env.pop("FAIRDROP_CS_FIXTURE_CLASSPATH", None)
            if fixture:
                check(stub is not None, "测试类路径只允许回环模型桩")
                java = ["java", "-cp", fixture, "fairdrop.fixture.CsFixtureMain"]
                cfg["spring.profiles.active"] = "dev,bench,cs-fixture"
                cfg["fixture.log-file"] = out / "app.log"
            with (out / "app.log").open("w") as log:
                jvm = subprocess.Popen(
                    java + ["--%s=%s" % pair for pair in cfg.items()],
                    cwd=ROOT,
                    env=env,
                    stdout=log,
                    stderr=subprocess.STDOUT,
                )
                env.pop("DEEPSEEK_API_KEY", None)
                try:

                    def ready():
                        check(jvm.poll() is None, "评测 JVM 提前退出，见 app.log")
                        return (work / "admin").exists()

                    wait(ready, timeout=100)
                    app.admin = (work / "admin").read_text().strip()
                    with (work / "users.csv").open() as file:
                        app.users = list(csv.DictReader(file))
                    check(app.counters() == 0, "run counters 未从零开始")
                    app.work = work
                    app.log = out / "app.log"
                    yield app
                finally:
                    jvm.terminate()
                    try:
                        jvm.wait(25)
                    except subprocess.TimeoutExpired:
                        jvm.kill()
                        jvm.wait()
    finally:
        mysql("DROP DATABASE " + app.db, container=mysql_container)


def seed_time(value):
    # LocalDateTime may trim fractional zeros. Only the public order view supplies an offset.
    fmt = "%Y-%m-%dT%H:%M:%S"
    if "." in value:
        fmt += ".%f"
    if re.search(r"(?:Z|[+-]\d{2}:\d{2})$", value):
        return dt.datetime.strptime(value, fmt + "%z")
    return dt.datetime.strptime(value, fmt).replace(tzinfo=SEED_ZONE)


def verify_order_window(db_window, order):
    created = seed_time(db_window["createdAt"])
    expiry = seed_time(db_window["expireAt"])
    check(expiry - created == dt.timedelta(minutes=1440), "数据库发单与到期必须恰好相差 1440 分钟")
    check(expiry == seed_time(order["expireAt"]), "订单截止与建单记录不一致")


def seed(app, *, readiness_timeout=0):
    def clock(local):
        app.clock(seed_time(local).astimezone(dt.timezone.utc).isoformat())

    clock("2026-04-30T08:00:00")
    skus = [
        dict(name=s["name"], totalQuota=s["quota"], priceCents=s["priceCents"])
        for s in SEED["skus"]
    ]
    form = {
        k: SEED[k]
        for k in ("title", "opensAt", "closesAt", "drawAt", "paymentWindowMinutes")
    }
    form["skus"] = skus
    api = app.request
    drop = api("/api/admin/drops", form, app.admin)
    did = drop["id"]
    root = f"/api/drops/{did}"
    manage = f"/api/admin/drops/{did}"
    api(manage + "/publish", {}, app.admin)
    clock("2026-05-01T12:00:00")
    registrations = []
    for i, user in enumerate(app.users[:12]):
        sku = drop["skus"][i // 6]
        got = api(root + "/registrations", {"skuId": sku["id"]}, user["token"])
        check(got["status"] == "REGISTERED", "登记未受理")
        row = api(root + "/registrations/me", token=user["token"])
        check(
            row["status"] == "REGISTERED" and row["skuId"] == sku["id"],
            "本人登记读回不一致",
        )
        registrations.append([i + 1, sku["name"]])
    clock("2026-05-02T11:00:00")
    # A fresh browser-test broker may not have sampled the newly declared queues yet.
    deadline = time.monotonic() + readiness_timeout
    while True:
        ready = api(manage + "/draw-readiness", token=app.admin)
        reasons = ready["reasons"]
        if ready["dbRegistrations"] != 12 or ready["ready"]:
            break
        missing_stats = reasons and all(r.endswith("管理 API 还没有这个队列的统计") for r in reasons)
        remaining = deadline - time.monotonic()
        if not missing_stats or remaining <= 0:
            break
        time.sleep(min(0.5, remaining))
    check(ready["ready"] and ready["dbRegistrations"] == 12,
          f"名单未就绪（等待上限 {readiness_timeout}s）：dbRegistrations={ready['dbRegistrations']}, reasons={reasons}")
    frozen = api(manage + "/draw", {}, app.admin)
    target = (
        1
        + int(seed_time(SEED["drawAt"]).timestamp())
        // SEED["beacon"]["period"]
    )
    check(frozen["commitment"]["beaconRound"] == target, "信标轮次不同")
    clock(SEED["drawAt"])
    wait(
        lambda: api(manage + "/draw", token=app.admin),
        lambda d: d["status"] == "PUBLISHED",
    )
    view = api(manage, token=app.admin)
    for field in ("opensAt", "closesAt", "drawAt"):
        check(
            seed_time(view[field]) == seed_time(SEED[field]),
            "发售日期不一致",
        )
    check(view["paymentWindowMinutes"] == 1440, "付款时限不符")
    ranks = {}
    for i, u in enumerate(app.users[:12]):
        draw = api(root + "/draw/me", token=u["token"])
        ranks[(i // 6, draw["drawResult"]["bucketRank"])] = u

    def orders(u):
        return api("/api/orders/me?dropId=" + str(did), token=u["token"])["page"][
            "items"
        ]

    def pending(u):
        return next((o for o in orders(u) if o["status"] == "PENDING_PAYMENT"), None)

    aliases = {
        name: app.users[12] if role is None else ranks[tuple(role)]
        for name, role in SEED["aliases"].items()
    }
    checks = []
    for rank in SEED["releaseRanks"]:
        u = ranks[(1, rank)]
        order = wait(lambda: pending(u))
        check(
            order["source"] == ("DRAW" if rank == 1 else "BACKFILL"),
            "释放的订单来源错误",
        )
        closed = api("/api/orders/" + order["orderNo"] + "/forfeit", {}, u["token"])
        check(closed["closeReason"] == "FORFEIT", "放弃未生效")
    named = {}
    for name, sku, source in [("winner", 0, "DRAW"), ("backfill_3", 1, "BACKFILL")]:
        u = aliases[name]
        order = wait(lambda: pending(u))
        check(
            order["amountCents"] == skus[sku]["priceCents"]
            and order["source"] == source,
            "订单状态/金额与种子不符",
        )
        times = api(
            "/api/admin/bench/order-windows?dropId=" + str(did), token=app.admin
        )
        db_window = next(row for row in times if row["orderNo"] == order["orderNo"])
        verify_order_window(db_window, order)
        named[name] = order["orderNo"]
        checks.append([name, source, order["status"], order["amountCents"]])
    for name in ("waitlist_3", "backfill_3"):
        u = aliases[name]
        d = api(root + "/draw/me", token=u["token"])
        check(d["drawResult"]["waitlistPosition"] == 3, "抽签候补位次错误")
    check(not orders(aliases["waitlist_3"]), "仍候补者已有订单")
    app.clock()
    return (
        aliases,
        named,
        {
            "dropId": did,
            "registrations": registrations,
            "targetRound": target,
            "ranks": sorted([b, r, int(u["userId"])] for (b, r), u in ranks.items()),
            "orders": checks,
            "windowMinutes": 1440,
        },
    )
