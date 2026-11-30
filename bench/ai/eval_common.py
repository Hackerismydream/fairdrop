"""Shared call budget, retries, and accounting for structured-output evaluations."""

from collections import deque
from concurrent.futures import ThreadPoolExecutor, as_completed
from http.client import HTTPException
import json
import math
from tempfile import NamedTemporaryFile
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


def record_response(r, response, per_item_cap):
    c = response["aiCall"]
    used = c["attempts"]
    if not 0 <= used <= per_item_cap or c["status"] in ("PENDING", "IN_FLIGHT"):
        raise ValueError("网关返回的调用次数或终态无法确认")
    r.update({key: value for key, value in response.items() if key != "aiCall"})
    r.update(callId=c["id"], gatewayStatus=c["status"], attempts=r["attempts"] + used)
    r["reusedCalls"] += int(c["reused"])
    r["reused"] = r["reusedCalls"] > 0
    if c.get("costMicroYuan") is None:
        r["costMicroYuan"] = None
    elif r["costMicroYuan"] is not None:
        r["costMicroYuan"] += c["costMicroYuan"]
    if c.get("latencyMs") is not None:
        r["latencyMs"] = (r["latencyMs"] or 0) + c["latencyMs"]
    r["skipped"] = c["status"] not in ("OK", "PARSE_FAILED")
    return used


def evaluate(
    items,
    send,
    version,
    concurrency,
    cap,
    per_item_cap,
    *,
    journal=None,
    reconcile=None,
):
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
    interrupted = False
    with ThreadPoolExecutor(concurrency) as pool:
        while not interrupted and pending and cap >= per_item_cap:
            jobs = {}
            for _ in range(min(len(pending), concurrency, cap // per_item_cap)):
                i = pending.popleft()
                r = records[i]
                r["attempt"] += 1
                if journal:
                    journal(
                        "DISPATCHED",
                        dict(
                            itemId=r["itemId"],
                            attempt=r["attempt"],
                            reservedAttempts=per_item_cap,
                        ),
                    )
                jobs[pool.submit(send, items[i], r["attempt"])] = i
            # Drain the entire admitted batch even when one endpoint loses its response.
            lost = []
            for future in as_completed(jobs):
                i = jobs[future]
                r = records[i]
                try:
                    settled = r.copy()
                    used = record_response(settled, future.result(), per_item_cap)
                    records[i] = r = settled
                except (
                    OSError,
                    ValueError,
                    KeyError,
                    TypeError,
                    HTTPException,
                ) as error:
                    interrupted = True
                    r["transportInterrupted"] = True
                    r["failure"] = type(error).__name__
                    lost.append((i, r.copy()))
                    r.update(
                        knownAttempts=r["attempts"],
                        attempts=None,
                        knownCostMicroYuan=r["costMicroYuan"],
                        costMicroYuan=None,
                        reservedAttempts=per_item_cap,
                        gatewayStatus="RESULT_UNKNOWN",
                        callId=None,
                        skipped=True,
                    )
                    used = per_item_cap
                cap -= used
                if journal:
                    journal("UNKNOWN" if r["attempts"] is None else "COMPLETED", r)
                if r["gatewayStatus"] in RETRYABLE and r["attempt"] < 3:
                    pending.append(i)
            # Persist all available responses before waiting on a separate lookup.
            for i, previous in lost:
                if reconcile is None:
                    continue
                r = records[i]
                evidence, replay = reconcile(items[i], r["attempt"])
                if replay is not None:
                    try:
                        record_response(previous, replay, per_item_cap)
                    except (KeyError, TypeError, ValueError) as error:
                        evidence["lookup"] = type(error).__name__
                    else:
                        records[i] = r = previous
                r["gatewayLookup"] = evidence
                if r["attempts"] is None:
                    r["callId"] = evidence.get("id")
                if journal:
                    journal("UNKNOWN" if r["attempts"] is None else "RECONCILED", r)
    return records


def common_score(meta, records):
    unknown = [r for r in records if r.get("gatewayStatus") == "RESULT_UNKNOWN"]
    valid = [r for r in records if not r["skipped"]]
    latency = sorted(r["latencyMs"] for r in valid if r["latencyMs"] is not None)
    skipped = [r["itemId"] for r in records if r["skipped"]]
    reused = sum(r["reusedCalls"] for r in records)
    return dict(
        meta,
        items=len(records),
        skipped=skipped,
        reusedCalls=reused,
        knownAttempts=sum(r.get("knownAttempts", r["attempts"]) for r in records),
        reservedUnknownAttempts=sum(r["reservedAttempts"] for r in unknown),
        unknownItems=[r["itemId"] for r in unknown],
        valid=not skipped
        and not reused
        and not any(r.get("transportInterrupted") for r in records),
        meanCostYuan=sum(r["costMicroYuan"] for r in valid) / len(valid) / 1e6
        if valid and not unknown and all(r["costMicroYuan"] is not None for r in valid)
        else None,
        latencyMs={
            f"p{p}": latency[math.ceil(len(latency) * p / 100) - 1] if latency else None
            for p in (50, 95)
        },
    )


def rows(path):
    return [json.loads(line) for line in Path(path).read_text().splitlines()]


def write_json(path, value):
    with NamedTemporaryFile(mode="w", dir=path.parent, delete=False) as temp:
        temp.write(json.dumps(value, ensure_ascii=False, indent=2) + "\n")
    Path(temp.name).replace(path)
