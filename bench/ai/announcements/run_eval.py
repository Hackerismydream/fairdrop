"""Invoke the bench endpoint once per item and gateway call key."""

from datetime import date
from http.client import HTTPException
import os
import json
from pathlib import Path
from time import monotonic, sleep
import sys
from urllib.parse import urlencode
from urllib.request import Request, build_opener, ProxyHandler

ROOT = Path(__file__).resolve().parent
sys.path.insert(0, str(ROOT))
from score import score, verified_items
from eval_common import evaluate, write_json


RESPONSE_TIMEOUT = 190


def verify_done(folder, expected):
    if not (folder / "DONE").is_file():
        raise ValueError("缺少 DONE")
    metadata = json.loads((folder / "metadata.json").read_text())
    archived = json.loads((folder / "score.json").read_text())
    if not expected["runId"]:
        expected = dict(expected, runId=metadata.get("runId"))
    if (
        not isinstance(expected["runId"], str)
        or not expected["runId"]
        or archived.get("valid") is not True
    ):
        raise ValueError("归档缺少 runId 或有效成绩")
    for name, value in expected.items():
        if any(
            name not in doc or doc[name] != value or type(doc[name]) is not type(value)
            for doc in (metadata, archived)
        ):
            raise ValueError(
                f"已完成的运行与当前请求的 {name} 不同或缺少证据，请使用新窗口"
            )


def reconcile_call(api, send, run_id, item, attempt, deadline):
    key = f"EVAL:{run_id}:{item['id']}:{attempt}"
    filters = dict(
        feature="ANNOUNCEMENT_CHECK",
        refType="ANNOUNCEMENT",
        refKey=item["id"],
        evalRunId=run_id,
        size=100,
    )
    evidence = {}
    try:
        while True:
            reply = api(
                "/api/admin/ai/calls?" + urlencode(filters),
                timeout=max(1, min(5, deadline - monotonic())),
            )
            matches = [row for row in reply["items"] if row["callKey"] == key]
            if len(matches) > 1:
                return {"lookup": "AMBIGUOUS"}, None
            if matches:
                row = matches[0]
                evidence = {
                    k: row.get(k)
                    for k in ("id", "callKey", "status", "attempts", "costYuan")
                }
                if row["status"] == "ABANDONED":
                    return evidence, None
                if row["status"] not in ("PENDING", "IN_FLIGHT"):
                    break
            else:
                evidence = {"lookup": "NOT_FOUND"}
            remaining = deadline - monotonic()
            if remaining <= 0:
                return evidence, None
            sleep(min(1, remaining))
        # A persisted terminal row owns this exact key. Its idempotent replay returns
        # the business verdict and the original cost in micros (the list rounds yuan).
        replay = send(item, attempt)
        c = replay["aiCall"]
        if c["reused"] and c["id"] == row["id"] and c["status"] == row["status"]:
            return evidence, replay
        evidence["lookup"] = "REPLAY_MISMATCH"
    except (OSError, ValueError, KeyError, TypeError, HTTPException) as error:
        evidence["lookup"] = type(error).__name__
    return evidence, None


def run(
    split, run_id, concurrency, cap, prompt, port, token_path, folder, stub, mode="run"
):
    folder = Path(folder)
    token = Path(token_path).read_text().strip()
    base = f"http://127.0.0.1:{int(port)}"
    http = build_opener(ProxyHandler({}))

    def api(path, payload=None, *, timeout=RESPONSE_TIMEOUT):
        req = Request(
            base + path,
            None if payload is None else json.dumps(payload).encode(),
            headers={
                "Authorization": "Bearer " + token,
                "Content-Type": "application/json",
            },
        )
        with http.open(req, timeout=timeout) as res:
            return json.load(res)

    prompt_id, version = prompt.split("@")
    features = api("/api/admin/ai/features")
    feature = next(
        f for f in features["features"] if f["feature"] == "ANNOUNCEMENT_CHECK"
    )
    active = next(p for p in features["prompts"] if p["promptId"] == prompt_id)
    if (
        not feature.get("provider")
        or not feature.get("model")
        or not active.get("sha256")
    ):
        raise ValueError("运行中的模型来源、名称或提示词内容散列缺失")
    if active["version"] != version:
        raise ValueError("运行中的提示词版本与评测参数不一致")
    if feature["maxConcurrency"] != int(concurrency):
        raise ValueError("运行中的并发与请求不一致")
    digest = json.loads((ROOT / "MANIFEST.json").read_text())["files"][
        split + ".jsonl"
    ]["sha256"]
    items = verified_items(ROOT, split, digest)
    meta = dict(
        set="announcements",
        split=split,
        concurrency=int(concurrency),
        maxCalls=int(cap),
        runId=run_id,
        promptId=prompt_id,
        promptVersion=version,
        promptSha256=active["sha256"],
        provider=feature["provider"],
        model=feature["model"],
        priceChecked="2026-11-30",
        datasetSha256=digest,
        stub=stub == "1",
    )
    if mode == "verify":
        verify_done(folder, meta)
        return 0
    if (folder / "attempts.jsonl").exists() or (folder / "DONE").exists():
        raise ValueError("已有派发记录或已完成，保留原归档")
    write_json(folder / "metadata.json", meta)
    with (folder / "build.txt").open("a") as f:
        print(json.dumps(meta, ensure_ascii=False), file=f)
    if split == "frozen" and stub != "1":
        with (ROOT / "RUNS.md").open("a") as f:
            print(f"| {date.today()} | {prompt} | {run_id} | 冻结集评测 |", file=f)

    def send(item, attempt):
        return api(
            "/api/admin/bench/ai/announcement-eval",
            dict(
                runId=run_id,
                itemId=item["id"],
                attempt=attempt,
                today=item["today"],
                config=item["config"],
                **item["announcement"],
            ),
        )

    lookup_deadline = None

    def reconcile(item, attempt):
        nonlocal lookup_deadline
        if lookup_deadline is None:
            lookup_deadline = monotonic() + RESPONSE_TIMEOUT
        return reconcile_call(api, send, run_id, item, attempt, lookup_deadline)

    with (folder / "attempts.jsonl").open("x") as log:

        def journal(state, record):
            print(
                json.dumps(dict(record, runId=run_id, state=state), ensure_ascii=False),
                file=log,
            )
            log.flush()
            os.fsync(log.fileno())

        results = evaluate(
            items,
            send,
            version,
            int(concurrency),
            int(cap),
            4,
            journal=journal,
            reconcile=reconcile,
        )
    (folder / "results.jsonl").write_text(
        "".join(json.dumps(r, ensure_ascii=False) + "\n" for r in results)
    )
    report = score(meta, items, results)
    write_json(folder / "score.json", report)
    print(
        f"items={len(items)} skipped={len(report['skipped'])} reusedCalls={report['reusedCalls']} valid={report['valid']}"
    )
    if any(r.get("transportInterrupted") for r in results):
        message = "调用中断，本轮停止。按 attempts.jsonl 的调用键核对，未知项保留预算。"
        write_json(folder / "FAILED", dict(invariant=[], validity=[message]))
        print(message, file=sys.stderr)
        return 2
    return 0 if report["valid"] else 1


if __name__ == "__main__":
    try:
        sys.exit(run(*sys.argv[1:]))
    except (OSError, ValueError, KeyError, HTTPException) as error:
        print(f"评测失败：{error}", file=sys.stderr)
        sys.exit(2)
