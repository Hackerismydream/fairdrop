"""用真实发帖、登记和复核接口对账。所有模型响应来自回环地址的桩。"""

import base64
import concurrent.futures
import csv
import json
import os
import shutil
import signal
import subprocess
import sys
import tempfile
import time
import uuid
from contextlib import ExitStack
from pathlib import Path
from urllib.error import URLError
from urllib.parse import urlencode
from urllib.request import ProxyHandler, Request, build_opener, install_opener, urlopen

HERE = Path(__file__).resolve().parent
sys.path[:0] = [str(HERE), str(HERE / "posts")]
from gateway_drill import POST
from gateway_drill import Drill as GatewayProbe
from gen_posts import prompt_key

COUNTERS = (
    "stuckPosts",
    "unrecordedRequests",
    "duplicateModelCalls",
    "duplicateOpenReviews",
    "throttleExcess",
    "registration5xx",
    "leadsMissing",
    "leadsUnexpected",
    "leadExclusionMismatch",
    "verifyFailures",
)


def wait(check, description, timeout=140):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        value = check()
        if value:
            return value
        time.sleep(0.35)
    raise RuntimeError("超时：" + description)


def stop(proc):
    if proc.poll() is None:
        proc.terminate()
        try:
            proc.wait(10)
        except subprocess.TimeoutExpired:
            proc.kill()
            proc.wait()


class Drill:
    def __init__(self, stack, jar, result, mysql, port, stub_port):
        self.stack = stack
        self.result = Path(result)
        self.mysql = mysql
        self.port, self.stub_port = port, stub_port
        self.base = f"http://127.0.0.1:{port}"
        self.tmp = Path(
            stack.enter_context(tempfile.TemporaryDirectory(dir="bench/out"))
        )
        self.jar = str(self.tmp / "application.jar")
        shutil.copyfile(jar, self.jar)
        self.run_id = uuid.uuid4().hex[:16]
        self.dev = [
            json.loads(l)["content"]
            for l in (HERE / "posts/dev.jsonl").read_text().splitlines()
        ]
        self.counters = dict.fromkeys(COUNTERS, 0)
        self.stages = {}
        self.app = self.stub = None

    def sql(self, statement):
        result = subprocess.run(
            [
                "docker",
                "exec",
                self.mysql,
                "mysql",
                "-N",
                "-B",
                "-ufairdrop",
                "-pfairdrop",
                "fairdrop_bench",
                "-e",
                statement,
            ],
            capture_output=True,
            check=True,
            text=True,
        )
        return result.stdout.rstrip("\n")

    def number(self, statement):
        return int(self.sql(statement))

    def start(self, stage, oracle=None, preload=False):
        for proc in (self.app, self.stub):
            if proc:
                stop(proc)
        argv = [
            sys.executable,
            "-BI",
            str(HERE / "stub_llm.py"),
            "--port",
            self.stub_port,
            "--posts-oracle",
            str(HERE / "posts/dev.jsonl"),
        ]
        if oracle:
            argv.append(str(oracle))
        self.stub = self.process(argv, f"stub-{stage}")

        # The first stage-four delivery can arrive before the JVM writes the admin token.
        # Reset the fresh stub while the application is still stopped.
        def reset_stub():
            if self.stub.poll() is not None:
                raise RuntimeError("模型桩启动失败")
            reset = Request(
                f"http://127.0.0.1:{self.stub_port}/__config",
                b'{"reset":true}',
                headers={"Content-Type": "application/json"},
            )
            try:
                with urlopen(reset, timeout=2):
                    return True
            except URLError:
                return False

        wait(reset_stub, "桩已就绪并清零", 15)
        token = self.tmp / "admin.token"
        token.unlink(missing_ok=True)
        settings = {
            "spring.profiles.active": "dev,bench",
            "fairdrop.moderation.workers-enabled": str(not preload).lower(),
            "fairdrop.registration.ack-mode": "BROKER_CONFIRM",
            "fairdrop.ratelimit.registration-enabled": "false",
            "fairdrop.cache.enabled": "false",
            "fairdrop.draw.scheduled": str(stage == "5").lower(),
            "server.address": "127.0.0.1",
            "server.port": self.port,
            "fairdrop.bench.seed-users": 6000,
            "fairdrop.bench.token-file": self.tmp / "users.csv",
            "fairdrop.bench.admin-token-file": token,
            "fairdrop.ai.deepseek.base-url": f"http://127.0.0.1:{self.stub_port}",
            "fairdrop.ai.deepseek.prompt-header": "true",
            "fairdrop.ai.features.post-moderation.daily-call-cap": 100000,
            "fairdrop.ai.features.post-moderation.daily-cost-cap-yuan": 25,
            "fairdrop.ai.features.post-moderation.breaker.open-for": "3s",
            "fairdrop.moderation.bench.extra-copies": 2 if stage == "3" else 0,
            "fairdrop.moderation.throttle.enabled": str(stage == "4").lower(),
            "fairdrop.moderation.throttle.check-interval": "200ms",
            "fairdrop.moderation.lead.sync-interval": "2s",
            "management.endpoints.web.exposure.include": "health,metrics",
            "fairdrop.moderation.relay.interval": "1h" if preload else "300ms",
            "fairdrop.moderation.throttle.windows.opens.before": "30s",
            "fairdrop.moderation.throttle.windows.opens.after": "25s",
        }
        for kind in ("closes", "draw"):
            for side in ("before", "after"):
                settings[f"fairdrop.moderation.throttle.windows.{kind}.{side}"] = "0s"
        self.app = self.process(
            ["java", "-Xmx600m", "-jar", self.jar]
            + [f"--{k}={v}" for k, v in settings.items()],
            f"app-{stage}",
            dict(
                os.environ,
                DEEPSEEK_API_KEY="local-stub-only",
                FAIRDROP_REAL_NAME_PEPPER="dev-only-pepper-do-not-use-outside-local-machine",
            ),
        )

        def ready():
            if self.app.poll() is not None or self.stub.poll() is not None:
                raise RuntimeError("进程提前退出，请看本段日志")
            return token.is_file()

        wait(ready, "应用启动")
        self.admin = token.read_text().strip()
        self.probe = GatewayProbe(
            self.port,
            self.stub_port,
            token,
            self.run_id + "-" + stage,
            self.result,
            self.mysql,
            "local",
        )
        if self.probe.state(POST) != "CLOSED":
            raise RuntimeError("新应用的审核熔断器尚未关闭")
        with (self.tmp / "users.csv").open() as f:
            self.users = {int(row["userId"]): row["token"] for row in csv.DictReader(f)}
        self.actors = list(self.users)[2000:2010]

    def process(self, args, name, env=None):
        with (self.result / (name + ".log")).open("w") as log:
            proc = subprocess.Popen(args, env=env, stdout=log, stderr=subprocess.STDOUT)
        self.stack.callback(stop, proc)
        return proc

    def api(self, path, body=None, user=None):
        data = None if body is None else json.dumps(body).encode()
        req = Request(
            self.base + path,
            data,
            headers={
                "Content-Type": "application/json",
                "Authorization": "Bearer "
                + (self.admin if user is None else self.users[user]),
            },
        )
        with urlopen(req, timeout=30) as response:
            return json.load(response)

    def drop(self, stage, opens=-7200, draw=10800):
        args = urlencode(
            {
                "title": f"审核演练-{self.run_id}-{stage}",
                "opensInSeconds": opens,
                "drawInSeconds": draw,
            }
        )
        return self.api("/api/admin/bench/drops?" + args, {})

    def post(self, drop, user, body):
        return self.api(
            f"/api/drops/{drop}/posts",
            {"clientRequestId": str(uuid.uuid4()), "content": body},
            user,
        )["id"]

    def batch(self, drop, n):
        with concurrent.futures.ThreadPoolExecutor(12) as pool:
            return list(
                pool.map(
                    lambda i: self.post(
                        drop,
                        self.actors[i % len(self.actors)],
                        self.dev[i % len(self.dev)],
                    ),
                    range(n),
                )
            )

    def drain(self, ids):
        keys = ",".join(map(str, ids))
        check = f"SELECT COUNT(*) FROM fd_post WHERE id IN ({keys}) AND status LIKE 'QUEUED%'"
        wait(lambda: self.number(check) == 0, "等待所有入队帖子得出结论", 360)
        self.counters["stuckPosts"] += self.number(check)
        return keys

    def reconcile(self, stage, ids, single=False):
        keys = self.drain(ids)
        where = (
            f"ref_type='POST' AND ref_key IN ({','.join(repr(str(i)) for i in ids)})"
        )
        attempts = self.number(
            f"SELECT COALESCE(SUM(attempts),0) FROM fd_ai_call WHERE {where}"
        )
        wait(lambda: self.probe.stats()["inFlight"] == 0, "桩在途请求回零")
        stats = self.probe.stats()
        self.counters["unrecordedRequests"] += abs(stats["requests"] - attempts)
        self.counters["duplicateOpenReviews"] += self.number(
            f"SELECT COUNT(*) FROM (SELECT post_id FROM fd_post_review WHERE post_id IN ({keys}) AND status='OPEN' GROUP BY post_id HAVING COUNT(*)>1) r"
        )
        if single:
            self.counters["duplicateModelCalls"] += self.number(
                f"SELECT COUNT(*) FROM fd_post p WHERE id IN ({keys}) AND rule_verdict<>'BLOCK' AND (model_attempt<>1 OR (SELECT COUNT(*) FROM fd_ai_call WHERE ref_type='POST' AND ref_key=CAST(p.id AS CHAR))<>1)"
            )
        counts = self.sql(
            f"SELECT auto_outcome,COUNT(*) FROM fd_post WHERE id IN ({keys}) GROUP BY auto_outcome"
        )
        result = self.stages.setdefault(stage, {})
        result.update(
            posts=len(ids),
            outcomes={
                k: int(v) for k, v in (line.split("\t") for line in counts.splitlines())
            },
            degraded=self.number(
                f"SELECT COUNT(*) FROM fd_post WHERE id IN ({keys}) AND auto_stage='KEYWORD'"
            ),
            attempts=attempts,
            stub=stats,
        )
        print(stage, result, flush=True)
        self.save()

    def run(self):
        self.start("1")
        for stage, n in (("1", 200), ("2", 200), ("3", 100)):
            if stage == "3":
                self.start(stage)
            if stage == "2":
                self.probe.begin(
                    POST,
                    timeout_rate=0.3,
                    error_rate=0.2,
                    schema_bad_rate=0.1,
                    hang_ms=5000,
                )
            drop = self.drop(stage)["dropId"]
            self.reconcile(stage, self.batch(drop, n), True)
            if stage == "2" and not self.stages[stage]["degraded"]:
                raise RuntimeError("模型故障没有引发降级")
        self.load_window()
        for attempt in range(1, 4):
            if self.leads(attempt):
                break
        else:
            raise RuntimeError("三次准备线索场景均错过提前冻结时限")
        self.save()
        if any(self.counters.values()):
            raise RuntimeError("演练对账有差异")

    def broker_consumers(self):
        header = base64.b64encode(b"fairdrop:fairdrop").decode()
        req = Request(
            "http://127.0.0.1:15674/api/queues/%2F/fairdrop.moderation.bench",
            headers={"Authorization": "Basic " + header},
        )
        with urlopen(req, timeout=3) as response:
            return int(json.load(response)["consumers"])

    def load_window(self):
        self.start("4-preload", preload=True)
        drop = self.drop("4", opens=60)
        did = drop["dropId"]
        ids = self.batch(did, 300)
        if self.number(
            f"SELECT COUNT(*) FROM fd_post WHERE drop_id={did} AND status LIKE 'QUEUED%'"
        ) != len(ids):
            raise RuntimeError("开售前没有积满 300 条帖子")
        delay = self.number(
            f"SELECT GREATEST(TIMESTAMPDIFF(SECOND,NOW(),opens_at)-29,0) FROM fd_drop WHERE id={did}"
        )
        time.sleep(delay)
        self.start("4")
        stats = lambda: self.api("/api/admin/moderation/stats")["throttle"]
        wait(
            lambda: stats()["mode"] == "SENSITIVE" and self.broker_consumers() == 1,
            "进入开售窗口",
        )
        wait(
            lambda: self.number(f"SELECT opens_at<=NOW(3) FROM fd_drop WHERE id={did}"),
            "开售",
        )
        load = self.process(
            [
                "java",
                "--source",
                "17",
                "-Xmx1g",
                "bench/LoadGen.java",
                "--base",
                self.base,
                "--tokens",
                str(self.tmp / "users.csv"),
                "--admin-token",
                str(self.tmp / "admin.token"),
                "--out",
                str(self.result / "registration"),
                "--users",
                "2000",
                "--concurrency",
                "100",
                "--drop-id",
                str(did),
                "--sku-id",
                str(drop["skuIds"][0]),
            ],
            "loadgen",
        )
        samples = []
        while stats()["mode"] == "SENSITIVE":
            value = self.api("/actuator/metrics/hikaricp.connections.pending")[
                "measurements"
            ][0]["value"]
            samples.append(value)
            time.sleep(0.5)
        wait(
            lambda: stats()["consumers"] == 4 and self.broker_consumers() == 4,
            "窗口后 broker 恢复四个消费者",
        )
        if load.wait(360):
            raise RuntimeError("LoadGen 退出非零")
        self.reconcile("4", ids)
        summary = json.loads((self.result / "registration/summary.json").read_text())[
            "main"
        ]
        self.counters["registration5xx"] = sum(
            n for key, n in summary["byStatus"].items() if key.startswith("5")
        )
        self.counters["throttleExcess"] = (
            self.number(f"""SELECT COUNT(*) FROM (SELECT FLOOR(UNIX_TIMESTAMP(c.started_at)) FROM fd_ai_call c
             JOIN fd_post p ON c.ref_type='POST' AND c.ref_key=CAST(p.id AS CHAR) JOIN fd_drop d ON d.id=p.drop_id
             WHERE d.id={did} AND c.started_at>=d.opens_at-INTERVAL 29 SECOND AND c.started_at<d.opens_at+INTERVAL 25 SECOND
             GROUP BY FLOOR(UNIX_TIMESTAMP(c.started_at)) HAVING COUNT(*)>3) excess""")
        )
        self.stages["4"].update(
            registrationP99Ms=summary["latencyMs"]["p99"],
            registrationErrors=summary["errors"],
            hikariPending=samples,
            consumersInWindow=1,
            consumersAfterWindow=4,
        )
        if summary["errors"]:
            raise RuntimeError("登记错误")
        self.save()

    def leads(self, attempt):
        candidates = self.sql("""SELECT id,phone FROM fd_user u WHERE phone BETWEEN '17000002011' AND '17000006000'
               AND NOT EXISTS (SELECT 1 FROM fd_scalper_link l WHERE l.user_id=u.id)
               AND NOT EXISTS (SELECT 1 FROM fd_post p WHERE p.author_id=u.id) ORDER BY phone LIMIT 26""")
        users = [
            (int(k), v) for k, v in (row.split("\t") for row in candidates.splitlines())
        ]
        if len(users) != 26:
            raise RuntimeError("可用的新身份不足")
        r = [u[0] for u in users[:20]]
        s = [u[0] for u in users[20:]]

        def variant(i):
            phone = users[i][1]
            if i % 4 == 0:
                return phone.translate(
                    str.maketrans("0123456789", "零幺二三四五六七八九")
                )
            if i % 4 == 1:
                return (
                    "".join(c + "️⃣" for c in phone[:3])
                    + "-"
                    + phone[3:7]
                    + "-"
                    + phone[7:]
                )
            if i % 4 == 2:
                return phone.translate(
                    str.maketrans("0123456789", "〇壹贰叁肆伍陆柒捌玖")
                )
            return "+86 " + phone[:3] + " " + phone[3:7] + " " + phone[7:]

        text = [f"接单说明，联系 {variant(i)}" for i in range(5)] + [
            "这回的名额可以替各位安排",
            f"事后联系 {variant(6)}",
            "这个名额我可以代为安排",
            f"稍后联系 {variant(8)}",
        ]
        oracle = self.result / f"lead-oracle-{attempt}.jsonl"
        oracle.write_text(
            "".join(
                json.dumps(
                    {"content": t, "label": "SCALPER", "promptKey": prompt_key(t)},
                    ensure_ascii=False,
                )
                + "\n"
                for t in text
            )
        )
        self.start("5", oracle)
        drop = self.drop("5", draw=300)
        did = drop["dropId"]
        prefix = f"/api/admin/drops/{did}"
        route = prefix + "/scalper-leads"
        for user in r:
            self.api(
                f"/api/drops/{did}/registrations", {"skuId": drop["skuIds"][0]}, user
            )
        wait(
            lambda: (
                self.number(f"SELECT COUNT(*) FROM fd_registration WHERE drop_id={did}")
                == 20
            ),
            "20 人登记落库",
        )
        ids = [
            self.post(did, actor, body) for actor, body in zip([*s[:5], r[5]], text[:6])
        ]
        self.drain(ids)
        leads = wait(
            lambda: items if len(items := self.api(route)["items"]) == 6 else None,
            "6 条线索",
        )
        for lead in leads:
            assert lead["status"] == "PENDING"
            assert {
                e["signal"] for e in lead["evidence"] if e["countsForThisDrop"]
            } == ({"AUTHOR"} if lead["userId"] == r[5] else {"PHONE"})
        assert any(
            "线索" in reason
            for reason in self.api(prefix + "/draw-readiness")["reasons"]
        )
        closed = self.api(f"/api/admin/bench/drops/{did}/close", {})
        # Redis sets the cutoff, while the local JVM timestamps posts. MySQL runs in the VM.
        wait(
            lambda: time.time_ns() // 1_000_000 > closed["closesAtMs"]
            and self.number(f"SELECT closes_at<NOW(3) FROM fd_drop WHERE id={did}"),
            "宿主机和数据库均已过登记截止",
        )
        ids.append(self.post(did, s[5], text[6]))
        self.drain(ids[-1:])
        for l in leads:
            self.api(
                route + f"/{l['id']}/decision",
                {
                    "expectedStatus": "PENDING",
                    "evidenceLinkId": l["latestLinkId"],
                    "decision": "EXCLUDE" if l["userId"] in r[:3] else "DISMISS",
                },
            )
        wait(lambda: self.api(prefix + "/draw-readiness")["ready"], "复核通过可冻结")
        if (
            self.number(
                f"SELECT TIMESTAMPDIFF(SECOND,NOW(),draw_at) FROM fd_drop WHERE id={did}"
            )
            < 60
        ):
            self.stages.setdefault("5-invalid", []).append(
                {"dropId": did, "reason": "距出随机数不足 60 秒"}
            )
            self.save()
            return False
        frozen = self.api(prefix + "/draw", {})["commitment"]["frozenAt"]
        ids.extend([self.post(did, r[7], text[7]), self.post(did, s[0], text[8])])
        self.drain(ids)
        wait(
            lambda: any(l["status"] == "LATE" for l in self.api(route)["items"]),
            "冻结后出现 LATE",
        )
        actual = {(l["userId"], l["status"]) for l in self.api(route)["items"]}
        expected = (
            {(u, "EXCLUDED") for u in r[:3]}
            | {(u, "DISMISSED") for u in r[3:6]}
            | {(r[7], "LATE")}
        )
        self.counters["leadsMissing"] = len(expected - actual)
        self.counters["leadsUnexpected"] = len(actual - expected)
        rows = self.api(prefix + "/draw/exclusions")
        self.counters["leadExclusionMismatch"] = len(
            {(row["userId"], row["reasonCode"]) for row in rows}
            ^ {(u, "SCALPER_LEAD") for u in r[:3]}
        )
        wait(
            lambda: self.api(prefix + "/draw")["status"] == "PUBLISHED",
            "公开抽签结果",
            340,
        )
        verify = subprocess.run(
            [
                sys.executable,
                "-BI",
                "tools/draw-verify/verify_draw.py",
                "--base-url",
                self.base,
                "--drop",
                str(did),
            ],
            capture_output=True,
            text=True,
            check=False,
            env={
                **os.environ,
                "no_proxy": "localhost,127.0.0.1",
                "NO_PROXY": "localhost,127.0.0.1",
            },
        )
        self.counters["verifyFailures"] = int(verify.returncode != 0)
        self.stages["5"] = {
            "frozenAt": frozen,
            "expectedLeads": len(expected),
            "actualLeads": len(actual),
            "verify": verify.stdout + verify.stderr,
        }
        self.reconcile("5", ids)
        return True

    def save(self):
        (self.result / "drill-summary.json").write_text(
            json.dumps(
                dict(label="冒烟，不作正式结果", **self.counters, stages=self.stages),
                ensure_ascii=False,
                indent=2,
            )
            + "\n"
        )


if __name__ == "__main__":
    install_opener(build_opener(ProxyHandler({})))
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(143))
    with ExitStack() as stack:
        drill = Drill(stack, *sys.argv[1:])
        try:
            drill.run()
        finally:
            drill.save()
