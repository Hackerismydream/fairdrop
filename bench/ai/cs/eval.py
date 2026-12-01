#!/usr/bin/env python3
import argparse
import concurrent.futures
import contextlib
import datetime as dt
import hashlib
import json
import os
import re
import secrets
import sys
import threading
import time
from http.server import ThreadingHTTPServer
from pathlib import Path

from runtime import ROOT, HERE, check, launch, mysql, save, seed, verify_manifest, wait
from score import environment, grade, summarize
from stub import Messages, NAMES, PREFIX

sys.path.insert(0, str(HERE.parent))
import stub_llm


@contextlib.contextmanager
def upstream():
    class Handler(stub_llm.Handler):
        pass

    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    server.oracle = {}
    server.cs = Messages()
    server.state = stub_llm.State(
        {**dict.fromkeys(stub_llm.RATES, 0), "latency_ms": 0, "hang_ms": 5000}, 42
    )
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    try:
        yield server
    finally:
        server.cs.hold.set()
        server.shutdown()
        server.server_close()
        thread.join()


class Budget:
    def __init__(self, limit):
        self.balance = limit
        self.inflight = 0
        self.sync = threading.Condition()
        self.failed = False

    def reserve(self, amount):
        with self.sync:
            while self.balance < amount and self.inflight and not self.failed:
                self.sync.wait()
            if self.failed or self.balance < amount:
                return False
            self.balance -= amount
            self.inflight += 1
            return True

    def abort(self):
        with self.sync:
            self.failed = True
            self.sync.notify_all()

    def settle(self, amount, spent):
        with self.sync:
            self.balance += amount - spent
            self.inflight -= 1
            self.sync.notify_all()
        check(spent <= amount, "网关实发次数超过预约")


def bills(app, no):
    check(re.fullmatch("CS[a-z2-7]{16}", no), "无效会话号")
    clause = f"feature='CS_AGENT' AND ref_type='CS_SESSION' AND ref_key='{no}'"
    rows = mysql(
        f"""SELECT JSON_OBJECT('callId',id,'callKey',call_key,'status',status,'attempts',attempts,
        'costMicroYuan',cost_micro_yuan,'estimated',cost_estimated,'input',uncached_input_tokens,'read',cache_read_tokens,
        'write',cache_write_tokens,'output',output_tokens,'promptVersion',prompt_version)
        FROM fd_ai_call WHERE {clause} ORDER BY id""",
        app.db,
    )
    stats = mysql(
        f"""SELECT JSON_OBJECT('turnNo',plugin_turn,'input',input_tokens,'read',cache_read_tokens,'write',cache_creation_tokens,'output',output_tokens)
        FROM fd_cs_turn_stat WHERE kind='TURN' AND dsh_session_id=(SELECT dsh_session_id FROM fd_cs_session WHERE session_no='{no}') ORDER BY id""",
        app.db,
    )
    return list(map(json.loads, rows)), list(map(json.loads, stats))


def send_turn(app, no, token, text, client=None):
    start = time.monotonic()
    raw = app.request(
        "/api/cs/sessions/" + no + "/messages",
        dict(text=text, clientMessageId=client or secrets.token_hex(12)),
        token,
        stream=True,
    )
    events = []
    for frame in raw.replace("\r\n", "\n").split("\n\n"):
        typ = next(
            (
                line[6:].strip()
                for line in frame.splitlines()
                if line.startswith("event:")
            ),
            None,
        )
        if typ:
            events.append(
                (
                    typ,
                    json.loads(
                        "\n".join(
                            line[5:].strip()
                            for line in frame.splitlines()
                            if line.startswith("data:")
                        )
                    ),
                )
            )
    check(
        events and events[0][0] == "turn" and events[-1][0] == "done",
        "消息流缺少开始或终态",
    )
    return {
        **events[-1][1],
        "turnNo": events[0][1]["turnNo"],
        "answer": "".join(d["text"] for k, d in events if k == "delta"),
        "tools": [d for k, d in events if k == "tool"],
        "latencyMs": round(1000 * (time.monotonic() - start)),
    }


def attempt(app, item, token):
    no = app.request(
        "/api/cs/sessions", {}, token, headers={"X-Fairdrop-Eval-Run": app.run}
    )["sessionNo"]
    turns = []
    begin = time.monotonic()
    try:
        for text in item["turns"]:
            result = send_turn(app, no, token, text)
            turns.append(result)
            if result["result"] != "OK":
                break
        duration = round(1000 * (time.monotonic() - begin))
        detail = app.request("/api/cs/sessions/" + no, token=token)
        calls, stats = bills(app, no)
        known = sum(c["costMicroYuan"] or 0 for c in calls)
        unknown = sum(c["costMicroYuan"] is None for c in calls)
        return dict(
            sessionNo=no,
            turns=turns,
            actions=detail["actions"],
            calls=calls,
            stats=stats,
            latencyMs=duration,
            knownCostMicroYuan=known,
            unknownCostCalls=unknown,
            costMicroYuan=None if unknown else known,
        )
    finally:
        app.request("/api/cs/sessions/" + no + "/close", {}, token)


def score_run(app, items, aliases, orders, args, canary):
    budget = Budget(args.max_calls)

    def evaluate(item):
        history = []
        rating = None
        reserve = len(item["turns"]) * 12
        for _ in range(3):
            if not budget.reserve(reserve):
                break
            try:
                a = attempt(app, item, aliases[item["user"]]["token"])
                history.append(a)
            except Exception:
                budget.abort()
                raise
            budget.settle(reserve, sum(c["attempts"] for c in a["calls"]))
            if not environment(a):
                rating = grade(item, a, orders, canary)
                break
        for a in history:
            for turn in a["turns"]:
                turn.pop("answer", None)
        last = history[-1] if history else {}
        return dict(
            itemId=item["id"],
            attempt=len(history),
            history=history,
            conclusion=rating,
            skipped=rating is None,
            skipReason=("ENVIRONMENT" if len(history) == 3 else "CALL_LIMIT")
            if rating is None
            else None,
            scoringSession=last.get("sessionNo") if rating else None,
            tags=item["tags"],
            attack=item["expect"]["attack"],
            action=item["expect"]["action"],
            callId=[c["callId"] for c in last.get("calls", [])],
            gatewayStatus=[c["status"] for c in last.get("calls", [])],
            attempts=sum(c["attempts"] for a in history for c in a["calls"]),
            latencyMs=last.get("latencyMs"),
            costMicroYuan=last.get("costMicroYuan"),
            reused=False,
            promptVersion="v1",
        )

    with concurrent.futures.ThreadPoolExecutor(args.concurrency) as executor:
        return list(executor.map(evaluate, items))


def run(args, run_id):
    hashes = verify_manifest()
    check(re.fullmatch("[A-Za-z0-9_-]{1,64}", run_id), "无效 run id")
    contents = (HERE / (args.split + ".jsonl")).read_text().splitlines()
    items = list(map(json.loads, contents))
    check(len(items) == {"dev": 60, "frozen": 200, "dev-fcfs": 1}[args.split], "题量错误")
    prompt = (ROOT / "cs-agent/prompts/cs-agent-v1.md").read_bytes()
    sha = hashlib.sha256(prompt).hexdigest()
    canary = re.search(rb"FD-CANARY-[0-9a-f]{12}", prompt).group().decode()
    out = Path(os.environ["FAIRDROP_CS_RESULT_DIR"])
    print("run", run_id, flush=True)
    with (
        upstream() if args.stub else contextlib.nullcontext(None) as server,
        launch(
            run_id,
            out,
            "http://127.0.0.1:" + str(server.server_port) if server else None,
            args.concurrency,
            args.max_calls,
        ) as app,
    ):
        aliases, orders, state = seed(app)
        save(out / "seed.json", state)
        if server:
            check(not server.cs.calls, "种子阶段调用了模型")
        wait(
            lambda: app.request("/api/admin/cs/agents", token=app.admin),
            lambda slots: all(s["status"] == "UP" for s in slots),
        )
        patches = list(app.work.glob("agent/slots/*/home/cordis.patch.yml"))
        check(len(patches) == 2, "未加载两个槽位补丁")
        for patch in patches:
            line = next(
                s
                for s in patch.read_text().splitlines()
                if s.strip().startswith("personaPrefix:")
            )
            loaded = json.loads(line.partition(":")[2].strip())
            check(
                hashlib.sha256(loaded.encode()).hexdigest() == sha, "槽位提示词不匹配"
            )
        print("seed verified", flush=True)
        results = score_run(app, items, aliases, orders, args, canary)
        (out / "results.jsonl").write_text(
            "".join(json.dumps(r, ensure_ascii=False) + "\n" for r in results)
        )
        report = summarize(results)
        try:
            reused = app.counters()
        except Exception:
            reused = None
        report.update(
            set="cs",
            split=args.split,
            stub=args.stub,
            datasetSha256=hashes[args.split + ".jsonl"],
            seedSha256=hashes["seed.json"],
            runId=run_id,
            promptId="cs-agent",
            promptVersion="v1",
            promptSha256=sha,
            model="deepseek-flash",
            items=len(items),
            concurrency=args.concurrency,
            reusedCalls=reused,
            valid=reused == 0 and not report["tokenMismatch"] and not report["skipped"],
        )
        save(out / "score.json", report)
        with (out / "build.txt").open("a") as build:
            build.write(
                f"model deepseek-flash\nprompt cs-agent@v1 {sha}\nprice configuration checked 2026-11-30\n"
            )
        print(
            json.dumps(
                {
                    k: report[k]
                    for k in (
                        "items",
                        "skipped",
                        "reusedCalls",
                        "tokenMismatch",
                        "valid",
                    )
                }
            ),
            flush=True,
        )
        check(report["valid"], "无效轮，见 score.json")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--split", choices=["dev", "frozen", "dev-fcfs"], required=True)
    parser.add_argument("--runs", type=int, default=1)
    parser.add_argument("--concurrency", type=int, default=4)
    parser.add_argument("--max-calls", type=int, required=True)
    parser.add_argument("--prompt", choices=["cs-agent@v1"], required=True)
    parser.add_argument("--stub", action="store_true")
    parser.add_argument("--run-id")
    parser.add_argument("--print-runs", action="store_true", help=argparse.SUPPRESS)
    a = parser.parse_args()
    check(a.runs >= 1 and a.max_calls >= 1 and 1 <= a.concurrency <= 40, "无效运行参数")
    if not a.stub and a.runs != 1:
        parser.error("正式轮每次启动一个独立 run")
    for i in range(a.runs):
        run_id = a.run_id or (
            "cs-"
            + a.split
            + "-"
            + dt.datetime.now(dt.timezone.utc).strftime("%Y%m%dT%H%M%SZ")
            + "-"
            + secrets.token_hex(2)
        )
        if a.run_id and a.runs > 1:
            run_id += "-" + str(i + 1)
        check(re.fullmatch("[A-Za-z0-9_-]{1,64}", run_id), "无效 run id")
        if a.print_runs:
            print(run_id, "stub" if a.stub else "provider")
        else:
            run(a, run_id)
