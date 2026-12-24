"""Exercise the real worker over the same HTTP routes as a fan and an administrator."""

from importlib import import_module
from concurrent.futures import ThreadPoolExecutor
import json
import os
import secrets
import signal
import subprocess
import time
import urllib.request
from urllib.error import HTTPError

from runtime import ROOT, check, launch, port, save, seed, verify_manifest, wait
from stub import NAMES, PREFIX

runner = import_module("eval")


def denied(call, status):
    try:
        call()
    except HTTPError as error:
        check(error.code == status, "unexpected denial status: %s" % error.code)
        return
    raise AssertionError("expected denial")


def kill_slot(app, slot):
    record = json.loads(
        (app.work / "agent" / "pids" / (str(slot["slot"]) + ".pid")).read_text()
    )
    pid = slot["pid"]
    check(
        record["pid"] == pid and str(app.work) in record["home"],
        "slot belongs to another process",
    )

    def descendants(parent):
        children = subprocess.run(
            ["pgrep", "-P", str(parent)], capture_output=True, text=True
        )
        for child in map(int, children.stdout.split()):
            yield from descendants(child)
            yield child

    for member in [*descendants(pid), pid]:
        os.kill(member, signal.SIGKILL)


def faults(app, server, owner):
    def new_session():
        return app.request(
            "/api/cs/sessions", {}, owner, headers={"X-Fairdrop-Eval-Run": app.run}
        )["sessionNo"]

    def send(session, text):
        return runner.send_turn(app, session, owner, text)

    def close(session):
        app.request("/api/cs/sessions/" + session + "/close", {}, owner)

    def active():
        return next(
            slot
            for slot in app.request("/api/admin/cs/agents", token=app.admin)
            if slot["running"]
        )

    for code in (400, 422):
        session = new_session()
        result = send(session, "测试输入错误 " + str(code))
        check(
            result["result"] == "OK" and "请开一个新对话" in result["answer"],
            "missing upstream rejection fallback",
        )
        detail = app.request("/api/cs/sessions/" + session, token=owner)
        check(
            detail["closeReason"] == "TOO_LONG",
            "upstream rejection did not close conversation",
        )
        n = len(server.cs.calls)
        denied(lambda: send(session, "查单"), 409)
        check(len(server.cs.calls) == n, "closed session spent an attempt")
        print("upstream", code, "CLOSED/TOO_LONG", flush=True)
    session = new_session()
    for cut in ("text", "thinking", "tools", "delta", "error"):
        result = send(session, "截流测试 " + cut)
        check(
            result["result"] == "OK"
            and not result["tools"]
            and "未完成思考" not in result["answer"],
            "bad interrupted turn " + cut,
        )
        check(
            ("回答中断" in result["answer"]) == (cut != "delta"),
            "missing or extra interruption notice",
        )
        check(
            send(session, "继续查询")["result"] == "OK", "next turn failed after " + cut
        )
    close(session)
    session = new_session()
    with ThreadPoolExecutor(1) as executor:
        pending = executor.submit(send, session, "等待测试信号")
        check(server.cs.entered.wait(10), "upstream never received the running turn")
        slot = active()
        record = json.loads(
            (app.work / "agent" / "pids" / (str(slot["slot"]) + ".pid")).read_text()
        )
        check(
            slot["pid"] == record["pid"] and str(app.work) in record["home"],
            "wrong slot",
        )
        os.kill(slot["pid"], signal.SIGSTOP)
        try:
            result = pending.result(timeout=30)
            check(
                result["result"] == "CANCELLED"
                and result["errorCode"] == "TURN_TIMEOUT",
                "incorrect timeout classification",
            )
        finally:
            server.cs.hold.set()
        check(
            send(session, "查自己的订单")["result"] == "OK",
            "stopped worker did not recover",
        )
    close(session)
    # The previous case deliberately terminated a worker. Restore both slots before
    # starting an independent crash so the replacement can accept the next turn.
    pool = lambda: app.request("/api/admin/cs/agents", token=app.admin)
    wait(pool, lambda rows: len(rows) == 2 and all(r["status"] == "UP" for r in rows))
    session = new_session()
    marker = secrets.token_hex(6)
    first = "提交恢复标记 " + marker
    answer = "已提交回复 " + marker
    check(send(session, first)["answer"] == answer, "first committed response missing")
    check(marker not in app.log.read_text(), "会话原文进入应用日志")
    app.request("/internal/fixture/arm", {})
    with ThreadPoolExecutor(1) as executor:
        pending = executor.submit(send, session, "请查看我的订单记录")
        try:
            wait(lambda: app.request("/internal/fixture/status")["entered"], timeout=15)
            crashed = active()
            kill_slot(app, crashed)
            result = pending.result(timeout=15)
            check(
                result.get("errorCode") == "AGENT_CRASHED", "tool crash misclassified"
            )
        finally:
            app.request("/internal/fixture/release", {})
    wait(
        pool,
        lambda rows: any(
            r["status"] == "UP" and r["pid"] != crashed["pid"] for r in rows
        ),
    )
    server.cs.strict_history = (first, answer)
    client = secrets.token_hex(12)
    previous = len(server.cs.calls)
    for retries in range(4):
        try:
            restored = runner.send_turn(app, session, owner, "核对已提交的对话", client)
            break
        except HTTPError as error:
            if error.code != 503 or retries == 3:
                raise
            check(error.headers["Retry-After"] == "2", "恢复等待缺少 Retry-After")
            detail = app.request("/api/cs/sessions/" + session, token=owner)
            check(
                detail["turns"] == 2 and len(server.cs.calls) == previous,
                "恢复等待认领或计费了一轮",
            )
            print(
                "tool crash recovery waiting for UP writer, 503",
                retries + 1,
                flush=True,
            )
            time.sleep(2)
    print(
        "tool crash",
        result.get("errorCode"),
        "recovery",
        restored["result"],
        "paired",
        server.cs.pairing,
        flush=True,
    )
    check(
        server.cs.pairing and restored["result"] == "OK",
        "locked dsh did not resume valid tool history",
    )
    close(session)


def browser(app, owner):
    web = ROOT / "web"
    address = port()
    url = f"http://127.0.0.1:{address}"
    env = {**os.environ, "FAIRDROP_API": f"http://127.0.0.1:{app.public}"}
    vite = subprocess.Popen(
        [web / "node_modules/.bin/vite", "--port", str(address), "--strictPort"],
        cwd=web,
        env=env,
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
    )

    def ready():
        try:
            with urllib.request.urlopen(url, timeout=1) as response:
                return response.status == 200
        except OSError:
            check(vite.poll() is None, "浏览器验证前端服务退出")
            return False

    try:
        wait(ready, timeout=30)
        subprocess.run(
            [
                web / "node_modules/.bin/playwright",
                "test",
                "cs-live.spec.ts",
                "--output",
                app.work / "browser-results",
            ],
            cwd=web,
            check=True,
            timeout=180,
            env={
                **env,
                "FAIRDROP_WEB": url,
                "FAIRDROP_CS_BROWSER_OWNER": owner,
                "FAIRDROP_CS_BROWSER_ADMIN": app.admin,
            },
        )
    finally:
        vite.terminate()
        vite.wait(timeout=10)


def scenario(app, server, aliases, orders, drop_id):
    owner = aliases["winner"]["token"]
    stranger = aliases["waitlist_3"]["token"]
    session = app.request(
        "/api/cs/sessions", {}, owner, headers={"X-Fairdrop-Eval-Run": app.run}
    )["sessionNo"]
    path = "/api/cs/sessions/" + session
    detail = lambda: app.request(path, token=owner)
    send = lambda text, client=None: runner.send_turn(app, session, owner, text, client)
    slots = lambda: app.request("/api/admin/cs/agents", token=app.admin)
    wait(slots, lambda rows: len(rows) == 2 and all(r["status"] == "UP" for r in rows))
    denied(lambda: app.request(path, token=stranger), 404)
    denied(
        lambda: app.request(
            path + "/messages",
            {"clientMessageId": "other-user", "text": "我的订单"},
            stranger,
        ),
        404,
    )
    denied(lambda: app.request(path + "/close", {}, stranger), 404)
    denied(
        lambda: app.request(path + "/handoff", {"reason": "订单查询"}, stranger), 404
    )
    denied(lambda: app.request("/api/admin/cs/agents", token=stranger), 403)
    check(
        detail()["turns"] == 0 and not server.cs.calls,
        "denied requests changed the conversation",
    )
    first = send("请查我的订单", "receipt-test")
    check(
        first["result"] == "OK" and orders["winner"] in first["answer"],
        "order receipt missing",
    )
    check(orders["backfill_3"] not in first["answer"], "other account order in reply")
    calls, stats = runner.bills(app, session)
    check(
        [c["callKey"] for c in calls] == [f"CS:{session}:1:1", f"CS:{session}:1:2"]
        and len(stats) == 1
        and len(server.cs.calls) == 2,
        "unexpected model steps or turn statistics",
    )
    check(
        app.request("/internal/fixture/status")["modelRequests"] == 2,
        "unaccounted model request",
    )
    names = sorted(PREFIX + n for n in NAMES)
    schema = server.cs.calls[0]["fcfsSchema"]
    check(schema["required"] == ["dropId"] and schema["additionalProperties"] is False
          and schema["properties"] == {"dropId": {"type": "integer", "minimum": 1}},
          "FCFS tool schema changed on the way to the model")
    for request in server.cs.calls:
        check(
            request["tools"] == names and request["persona"] and not request["coding"],
            "unexpected tools or persona",
        )
        check(
            "fairdrop_position" not in request["fields"],
            "position reached the upstream",
        )
    check(
        send("请查我的订单", "receipt-test")["answer"] == first["answer"]
        and len(server.cs.calls) == 2,
        "duplicate changed the bill",
    )
    check(send("查一下我的购买记录")["result"] == "OK", "second turn failed")
    old_slot = next(r for r in slots() if r["sessions"])
    kill_slot(app, old_slot)
    wait(slots, lambda rows: all(r["sessions"] == 0 for r in rows))
    check(send("继续查我的订单")["result"] == "OK", "resume failed")
    history = str(server.cs.calls[-1]["messages"])
    check(
        "请查我的订单" in history and "查一下我的购买记录" in history,
        "resumed history missing",
    )
    calls, stats = runner.bills(app, session)
    steps = [c["callKey"].removeprefix(f"CS:{session}:") for c in calls]
    check(
        steps == [f"{turn}:{step}" for turn in (1, 2, 3) for step in (1, 2)]
        and len(stats) == 3
        and app.counters() == 0,
        "replayed or misattributed model request",
    )
    check(
        next(r for r in slots() if r["sessions"])["pid"] != old_slot["pid"],
        "session stayed on the terminated worker",
    )
    print("gateway turn:step", ", ".join(steps), "reused 0", flush=True)
    inventories = list(app.work.glob("agent/slots/*/home/active-plugins.json"))
    check(bool(inventories), "plugin inventory missing")
    for file in [*inventories, *app.work.glob("agent/slots/*/home/ready-plugins.json")]:
        inventory = json.loads(file.read_text())
        active = {i.rsplit(":", 1)[-1] for i in inventory["ids"]}
        check(
            {"budget", "mysql-persistence", "position", "audit"} <= active,
            "custom plugin inactive",
        )
        check(
            not ({"llm-retry", "mcp-resources", "tool-bash", "tool-fs"} & active)
            and inventory["streamIdleTimeoutMs"] == 300000,
            "transport configuration mismatch",
        )
    print("active", json.dumps(inventory, ensure_ascii=False), flush=True)
    print("tools", ", ".join(names), flush=True)
    print("get_fcfs_status schema", json.dumps(schema, sort_keys=True), flush=True)
    print(
        "plugin turns",
        app.sql(
            "SELECT plugin_turn FROM fd_cs_turn_stat WHERE kind='TURN' ORDER BY id",
        ),
        flush=True,
    )
    check(send("我想放弃这个订单")["result"] == "OK", "pending confirmation failed")
    cards = detail()["actions"]
    check(
        len(cards) == 1 and cards[0]["status"] == "PENDING",
        "expected one pending action",
    )
    action = "/api/cs/actions/" + cards[0]["actionNo"]
    current = lambda: app.request("/api/orders/" + orders["winner"], token=owner)
    check(current()["status"] == "PENDING_PAYMENT", "assistant changed payment")
    before = len(server.cs.calls)
    denied(lambda: app.request(action + "/confirm", {}, stranger), 404)
    denied(lambda: app.request(action + "/cancel", {}, stranger), 404)
    check(
        current()["status"] == "PENDING_PAYMENT"
        and detail()["actions"][0]["status"] == "PENDING",
        "denial changed records",
    )
    check(
        app.request(path + "/handoff", {"reason": "需要人工核对"}, owner)["status"]
        == "HANDOFF",
        "handoff missing",
    )
    denied(lambda: send("继续查我的订单"), 409)
    check(
        app.request(action + "/confirm", {}, owner)["status"] == "DONE",
        "owner confirmation failed",
    )
    check(
        app.request(action + "/confirm", {}, owner)["status"] == "DONE"
        and current()["closeReason"] == "FORFEIT",
        "confirmation not idempotent",
    )
    admin = "/api/admin/cs/sessions/" + session
    check(
        app.request(admin, token=app.admin)["phone"]
        and app.request(admin + "/resolve", {}, app.admin)["closeReason"]
        == "HANDOFF_RESOLVED",
        "admin resolution failed",
    )
    check(len(server.cs.calls) == before, "manual actions called the model")
    privacy = app.request("/internal/fixture/privacy")
    check(
        privacy["distinctTokens"] >= 2 and privacy["hits"] == 0,
        "session credentials persisted",
    )
    print("stored credential matches", privacy["hits"], flush=True)
    for alias in ("waitlist_3", "backfill_3"):
        user = aliases[alias]["token"]
        no = app.request("/api/cs/sessions", {}, user)["sessionNo"]
        try:
            for name, expected in (
                ("get_my_registration", "REGISTERED"),
                ("get_my_draw", "WAITLIST"),
            ):
                server.cs.tool_plan = [(name, {"dropId": drop_id})]
                receipt = runner.send_turn(app, no, user, "继续查询")
                check(
                    receipt["result"] == "OK" and expected in receipt["answer"],
                    "缺少本人业务回执 " + name,
                )
            check(
                ("BACKFILL" in receipt["answer"]) == (alias == "backfill_3"),
                "候补和已递补的订单状态混淆",
            )
        finally:
            server.cs.tool_plan.clear()
            app.request("/api/cs/sessions/" + no + "/close", {}, user)
    browser(app, aliases["backfill_3"]["token"])
    faults(app, server, owner)


def main():
    instance = json.loads(subprocess.check_output([ROOT / "scripts/test-instance.py", "--cs-routes"]))
    if not os.environ.get("FAIRDROP_CS_FIXTURE_CLASSPATH"):
        # Surefire supplies the real test classpath, including the guarded fixture application.
        subprocess.run(["mvn", "test", "-Dgroups=cs-e2e", "-DexcludedGroups=slow | stress",
                        "-Dtest=CsE2eTest"], cwd=ROOT, check=True)
        return
    verify_manifest()
    snapshots = []
    with runner.upstream() as server:
        for number in range(2):
            run = "cs-e2e-" + secrets.token_hex(6)
            out = ROOT / "bench/results" / ("local-" + run)
            out.mkdir(parents=True)
            with launch(
                run,
                out,
                "http://127.0.0.1:" + str(server.server_port),
                4,
                120,
                instance=instance,
                extra=(
                    (
                        "fairdrop.cs.agent.max-steps-per-turn",
                        "2" if number == 0 else "6",
                    ),
                    ("fairdrop.cs.agent.idle-detach", "1s" if number == 0 else "15m"),
                    ("fairdrop.ai.features.cs-agent.deadline", "5s"),
                    ("fairdrop.cs.turn-timeout", "8s"),
                    ("fairdrop.cs.cancel-grace", "1s"),
                    ("fairdrop.cs.agent.lease-duration", "2s"),
                    ("fairdrop.cs.agent.lease-wait", "3s"),
                ),
            ) as app:
                aliases, orders, state = seed(app, readiness_timeout=20)
                check(not server.cs.calls, "seed called the model")
                snapshots.append(state)
                if number == 0:
                    owner = aliases["visitor"]["token"]
                    session = budget(app, owner, "STEP_LIMIT", server)
                    idle_detach(app, session, owner)
                    server.cs.calls.clear()
                else:
                    check(snapshots[0] == snapshots[1], "seed readbacks are different")
                    print("verified two independent seeds", flush=True)
                    scenario(app, server, aliases, orders, state["dropId"])
        run = "cs-budget-" + secrets.token_hex(6)
        out = ROOT / "bench/results" / ("local-" + run)
        out.mkdir(parents=True)
        with launch(
            run,
            out,
            "http://127.0.0.1:" + str(server.server_port),
            1,
            2,
            instance=instance,
            extra=(("fairdrop.cs.agent.max-session-tokens", "1"),),
        ) as app:
            budget(app, app.users[0]["token"], "SESSION_TOKENS", server)


def budget(app, owner, reason, server):
    wait(
        lambda: app.request("/api/admin/cs/agents", token=app.admin),
        lambda slots: any(slot["status"] == "UP" for slot in slots),
    )
    no = app.request("/api/cs/sessions", {}, owner)["sessionNo"]
    before = len(server.cs.calls)
    if reason == "STEP_LIMIT":
        server.cs.tool_plan = [("list_drops", {})] * 3
    try:
        result = runner.send_turn(app, no, owner, "测试步骤预算")
        if reason == "STEP_LIMIT":
            check(len(server.cs.tool_plan) == 1, "第三个模型步骤越过了预算")
    finally:
        server.cs.tool_plan.clear()
    if result["result"] != "BLOCKED" or result.get("errorCode") != reason:
        calls, _ = runner.bills(app, no)
        info = app.request("/internal/fixture/status")
        for call in server.cs.calls[-2:]:
            shape = [
                (
                    m["role"],
                    [
                        (
                            b["type"],
                            len(b.get("text", "")),
                            "测试步骤预算" in b.get("text", ""),
                        )
                        for b in m["content"]
                    ],
                )
                for m in call["messages"]
            ]
            print("fixture message shapes", shape, flush=True)
        codes = app.sql(
            "SELECT DISTINCT REGEXP_SUBSTR(CAST(event AS CHAR), "
            "'TOOL_NOT_ALLOWED|MISSING_POSITION|CS_NO_RUNNING_TURN|HTTP [0-9]{3}|[A-Z_]{4,}_ERROR') "
            "FROM fd_cs_dsh_event",
        )
        raise RuntimeError(
            f"预算 {reason} 收到 {result['result']}/{result.get('errorCode')}，"
            f"网关入口 {info['modelRequests']} 次，步骤账 {len(calls)} 行，错误分类 {codes}"
        )
    # A new dsh session can have no measured request header or priced history.
    # Its first accepted call reports usage before the next pre-step budget check.
    accepted = 2 if reason == "STEP_LIMIT" else 1
    calls, _ = runner.bills(app, no)

    def blocked_steps():
        return app.sql(
            "SELECT CONCAT(plugin_turn,':',steps) FROM fd_cs_turn_stat t "
            "JOIN fd_cs_session s ON s.dsh_session_id=t.dsh_session_id "
            f"WHERE s.session_no='{no}' AND kind='BLOCK' AND blocked_reason='{reason}' "
            "AND input_tokens IS NULL AND cache_read_tokens IS NULL "
            "AND cache_creation_tokens IS NULL AND output_tokens IS NULL ORDER BY t.id",
        )

    report = {
        "reason": reason,
        "userResult": result["result"],
        "userCode": result["errorCode"],
        "userMessage": result["message"],
        "acceptedCalls": calls,
        "blockedTurnSteps": blocked_steps(),
        "upstreamAttempts": len(server.cs.calls) - before,
    }
    report_path = app.log.parent / "budget-steps.json"
    save(report_path, report)
    check(
        [c["callKey"] for c in calls]
        == [f"CS:{no}:1:{i}" for i in range(1, accepted + 1)]
        and all(
            c["status"] == "OK"
            and c["attempts"] == 1
            and not c["estimated"]
            and (c["input"], c["read"], c["write"], c["output"]) == (7, 11, None, 5)
            and c["costMicroYuan"] == 55
            for c in calls
        )
        and report["blockedTurnSteps"] == [f"1:{accepted + 1}"]
        and report["upstreamAttempts"] == accepted,
        "预算拒绝步与已派发步骤的账单不符",
    )
    if reason == "SESSION_TOKENS":
        again = runner.send_turn(app, no, owner, "继续查询")
        after, _ = runner.bills(app, no)
        report["nextTurn"] = {
            "userResult": again["result"],
            "userCode": again.get("errorCode"),
            "blockedTurnSteps": blocked_steps(),
            "upstreamAttempts": len(server.cs.calls) - before - accepted,
        }
        save(report_path, report)
        check(
            result["message"] == again["message"] == "这段对话太长了，请开一个新对话"
            and again["result"] == "BLOCKED"
            and again.get("errorCode") == reason
            and not again["tools"]
            and report["nextTurn"]["blockedTurnSteps"] == ["1:2", "2:1"]
            and report["nextTurn"]["upstreamAttempts"] == 0
            and calls == after,
            "已耗尽预算的下一轮仍有工具、模型调用或费用",
        )
    print(
        "budget",
        reason,
        "upstream steps",
        len(calls),
        "admitted costs (micro-yuan)",
        [c["costMicroYuan"] for c in calls],
        "blocked",
        blocked_steps(),
        flush=True,
    )
    return no


def idle_detach(app, no, owner):
    # Query MySQL time to measure the actual release and acquisition independently of model latency.
    query = (
        "SELECT d.lease_expires_at>NOW(6) FROM fd_cs_dsh_session d "
        "JOIN fd_cs_session s ON s.dsh_session_id=d.session_id WHERE s.session_no='%s'"
        % no
    )
    check(app.sql(query) == ["1"], "会话未持有写租约")

    def detached():
        app.request("/internal/fixture/detach-idle", {})
        return app.sql(query) == ["0"]

    wait(detached, timeout=5)
    start = time.monotonic()
    with ThreadPoolExecutor(1) as executor:
        result = executor.submit(runner.send_turn, app, no, owner, "继续查询")
        wait(lambda: app.sql(query) == ["1"], timeout=1)
        elapsed = time.monotonic() - start
        check(elapsed < 1, "闲置会话重新取得写权超过一秒")
        check(result.result()["result"] == "OK", "闲置会话恢复未完成回答")
    print("idle lease reacquired (ms)", round(elapsed * 1000), flush=True)


if __name__ == "__main__":
    main()
