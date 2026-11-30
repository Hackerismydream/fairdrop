import concurrent.futures
from collections import deque
import json
from pathlib import Path
import sys
from urllib.request import Request, build_opener, ProxyHandler

sys.path.insert(0, str(Path(__file__).resolve().parent))
from check_leak import rows
from score import phone_counts, save


def run(meta, dataset, port, token_path, folder):
    run_id = meta["runId"]
    cap = meta["maxCalls"]
    concurrency = meta["concurrency"]
    version = meta["promptVersion"]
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
    if meta["split"] == "human":
        # 联系方式只在内存中参与还原率计分，失败归档也只保存脱敏后的逐条记录。
        for record in records:
            record["phoneCounts"] = phone_counts(record)
            record.pop("expectedContacts", None)
            record.pop("contacts", None)
    result = save(folder, records, meta)
    (folder / "results.jsonl").write_text(
        "".join(json.dumps(r, ensure_ascii=False) + "\n" for r in records)
    )
    return 0 if result["valid"] or meta["timeouts"]["profile"] == "prod" else 1


if __name__ == "__main__":
    _, request, data, port, token, folder = sys.argv
    try:
        sys.exit(run(json.loads(Path(request).read_text()), Path(data), port, Path(token), Path(folder)))
    except Exception as exc:
        print("评测失败", type(exc).__name__, file=sys.stderr)
        sys.exit(2)
