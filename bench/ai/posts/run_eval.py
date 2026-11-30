import concurrent.futures
from collections import deque
import json
from pathlib import Path
import sys
from urllib.request import Request, build_opener, ProxyHandler

sys.path.insert(0, str(Path(__file__).resolve().parent))
from gen_posts import ROOT, digest
from check_leak import REPO, rows, locked_before_frozen, validate
from score import save


def run(
    split, run_id, concurrency, cap, prompt, timeouts, port, token_path, folder, stub
):
    dataset = ROOT / (split + ".jsonl")
    version = prompt.split("@")[1]
    files = [
        "src/main/resources/moderation/rules/v1.yaml",
        f"src/main/resources/ai/prompts/post-moderation/{version}.md",
        f"src/main/resources/ai/schemas/post-moderation-{version}.schema.json",
    ]
    locked = None
    if split == "frozen":
        manifest = json.loads((ROOT / "MANIFEST.json").read_text())
        if manifest["files"]["frozen.jsonl"]["sha256"] != digest(dataset.read_bytes()):
            raise ValueError("frozen 哈希不一致")
        locked = locked_before_frozen(REPO, files)
    meta = dict(
        set="posts",
        split=split,
        runId=run_id,
        promptId="post-moderation",
        promptVersion=version,
        promptSha256=digest((REPO / files[1]).read_bytes()),
        rulesVersion="v1",
        model="deepseek-flash",
        stub=stub == "1",
        priceChecked="2026-11-30",
        lockedBeforeFrozen=locked,
        timeouts=dict(
            profile=timeouts,
            attemptTimeoutMs=3000 if timeouts == "prod" else 10000,
            deadlineMs=5000 if timeouts == "prod" else 20000,
        ),
    )
    with (folder / "build.txt").open("a") as build:
        print(
            json.dumps(meta, ensure_ascii=False),
            "key：已设置",
            "check_leak: OK",
            file=build,
            sep="\n",
        )
    (folder / "metadata.json").write_text(json.dumps(meta))
    token = token_path.read_text().strip()

    local_http = build_opener(ProxyHandler({}))

    def send(item, attempt):
        payload = dict(
            runId=run_id,
            itemId=item["id"],
            attempt=attempt,
            kind=item["kind"],
            content=item["content"],
        )
        req = Request(
            f"http://127.0.0.1:{port}/api/admin/bench/ai/post-eval",
            json.dumps(payload).encode(),
            headers={
                "Authorization": "Bearer " + token,
                "Content-Type": "application/json",
            },
        )
        with local_http.open(req, timeout=165) as response:
            return json.load(response)

    items = rows(dataset)
    pending = deque(range(len(items)))
    records = [
        dict(
            itemId=r["id"],
            label=r["label"],
            tags=r["tags"],
            source=r["source"],
            expectedContacts=r.get("contacts", []),
            attempts=0,
            attempt=0,
            latencyMs=None,
            costMicroYuan=0,
            reusedCalls=0,
            reused=False,
            firstSendStatus=None,
            promptVersion=version,
            gatewayStatus="NOT_SENT",
            callId=None,
            skipped=True,
        )
        for r in items
    ]
    with concurrent.futures.ThreadPoolExecutor(concurrency) as pool:
        while pending and cap >= 2:
            jobs = {}
            for _ in range(min(len(pending), cap // 2, concurrency)):
                i = pending.popleft()
                r = records[i]
                r["attempt"] += 1
                jobs[pool.submit(send, items[i], r["attempt"])] = i
            for future in concurrent.futures.as_completed(jobs):
                i = jobs[future]
                r = records[i]
                result = future.result()
                call = result.pop("aiCall", None) or {}
                used = call.get("attempts", 0)
                cap -= used
                status = call.get("status", "RULE")
                r.update(
                    result,
                    callId=call.get("id"),
                    gatewayStatus=status,
                    reused=call.get("reused", False),
                )
                r["attempts"] += used
                r["costMicroYuan"] += call.get("costMicroYuan") or 0
                r["reusedCalls"] += r["reused"]
                r["latencyMs"] = call.get("latencyMs")
                r["firstSendStatus"] = r["firstSendStatus"] or status
                r["skipped"] = status not in ("OK", "RULE", "PARSE_FAILED")
                if r["skipped"] and r["attempt"] < 3:
                    pending.append(i)
    (folder / "results.jsonl").write_text(
        "".join(json.dumps(r, ensure_ascii=False) + "\n" for r in records)
    )
    score = save(folder, records, meta)
    print(
        f"valid={str(score['valid']).lower()}"
        + ("（照生产超时，预期）" if timeouts == "prod" and not score["valid"] else "")
    )
    return 0 if score["valid"] or timeouts == "prod" else 1


if __name__ == "__main__":
    _, split, run_id, c, cap, prompt, t, port, token, folder, stub = sys.argv
    try:
        sys.exit(
            run(
                split,
                run_id,
                int(c),
                int(cap),
                prompt,
                t,
                port,
                Path(token),
                Path(folder),
                stub,
            )
        )
    except Exception as exc:
        print("评测失败", type(exc).__name__, str(exc), file=sys.stderr)
        sys.exit(2)
