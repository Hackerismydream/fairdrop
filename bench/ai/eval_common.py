"""Shared call budget, retries, and accounting for structured-output evaluations."""

from collections import deque
from concurrent.futures import ThreadPoolExecutor, as_completed
import json
import math
from pathlib import Path

RETRYABLE = {
    "TIMEOUT",
    "ERROR",
    "ABANDONED",
    "CIRCUIT_OPEN",
    "CONCURRENCY_LIMITED",
    "BUDGET_EXCEEDED",
    "DISABLED",
}


def evaluate(items, send, version, concurrency, cap, per_item_cap):
    records = [
        dict(
            itemId=item["id"],
            attempt=0,
            callId=None,
            gatewayStatus="NOT_SENT",
            attempts=0,
            latencyMs=None,
            costMicroYuan=0,
            reused=False,
            reusedCalls=0,
            skipped=True,
            promptVersion=version,
        )
        for item in items
    ]
    pending = deque(range(len(items)))
    with ThreadPoolExecutor(concurrency) as pool:
        while pending and cap >= per_item_cap:
            # Reserve the worst case for every in-flight item before dispatch.
            jobs = {}
            for _ in range(min(len(pending), concurrency, cap // per_item_cap)):
                i = pending.popleft()
                records[i]["attempt"] += 1
                jobs[pool.submit(send, items[i], records[i]["attempt"])] = i
            for future in as_completed(jobs):
                i = jobs[future]
                r = records[i]
                response = future.result()
                c = response.pop("aiCall")
                used = c["attempts"]
                if not 0 <= used <= per_item_cap:
                    raise ValueError("网关实际请求次数超出每条预算")
                cap -= used
                r.update(response, callId=c["id"], gatewayStatus=c["status"])
                r["attempts"] += used
                r["reusedCalls"] += int(c["reused"])
                r["reused"] = r["reusedCalls"] > 0
                if c.get("costMicroYuan") is None:
                    r["costMicroYuan"] = None
                elif r["costMicroYuan"] is not None:
                    r["costMicroYuan"] += c["costMicroYuan"]
                if c.get("latencyMs") is not None:
                    r["latencyMs"] = (r["latencyMs"] or 0) + c["latencyMs"]
                r["skipped"] = c["status"] not in ("OK", "PARSE_FAILED")
                if c["status"] in RETRYABLE and r["attempt"] < 3:
                    pending.append(i)
    return records


def common_score(meta, records):
    valid = [r for r in records if not r["skipped"]]
    latency = sorted(r["latencyMs"] for r in valid if r["latencyMs"] is not None)
    skipped = [r["itemId"] for r in records if r["skipped"]]
    reused = sum(r["reusedCalls"] for r in records)
    return dict(
        meta,
        items=len(records),
        skipped=skipped,
        reusedCalls=reused,
        valid=not skipped and not reused,
        meanCostYuan=sum(r["costMicroYuan"] for r in valid) / len(valid) / 1e6
        if valid and all(r["costMicroYuan"] is not None for r in valid)
        else None,
        latencyMs={
            f"p{p}": latency[math.ceil(len(latency) * p / 100) - 1] if latency else None
            for p in (50, 95)
        },
    )


def rows(path):
    return [json.loads(line) for line in Path(path).read_text().splitlines()]


def write_json(path, value):
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n")
