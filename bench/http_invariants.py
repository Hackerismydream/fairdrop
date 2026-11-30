"""从已落盘的请求、主轮时间线和各轮汇总核对 HTTP 不变量。"""
import csv
import json
from collections import Counter


def request_failures(row):
    # switchPass 是加入换款式演练后新增的列。两种请求的 round 都可能是 0。
    switch = row.get("switchPass", "false")
    status = int(row["http"])
    batch = None
    if switch == "true":
        batch = "switch"
    elif switch == "false" and (row["round"] or "").isdecimal():
        batch = int(row["round"])
    return batch, 500 <= status < 600 and status != 503, status == 503 and row["code"] == "ASYNC_TIMEOUT"


def timeline_failures(row):
    # 旧 timeline 的 http5xx 含 503，且两版都没有响应码明细。
    other = int(row["http5xx"]) if "http503" in row else 0
    if other < 0:
        raise ValueError("负计数")
    return 0, other, 0


def csv_counts(path, columns, parse, missing):
    other, timeouts = Counter(), Counter()
    if not path.exists():
        return other, timeouts
    try:
        with path.open(encoding="utf-8", newline="") as source:
            rows = csv.DictReader(source, strict=True)
            if not columns.issubset(rows.fieldnames or ()):
                raise ValueError("缺少 HTTP 计数所需的列")
            reported_bad_row = False
            for row in rows:
                try:
                    batch, failed, timed_out = parse(row)
                except (TypeError, ValueError):
                    if not reported_bad_row:
                        missing.append(f"{path.name} 第 {rows.line_num} 行的 HTTP 证据不完整")
                        reported_bad_row = True
                    continue
                other[batch] += failed
                timeouts[batch] += timed_out
    except (OSError, ValueError, csv.Error) as exc:
        missing.append(f"{path.name} 无法核对（{exc.strerror if isinstance(exc, OSError) else exc}）")
    return other, timeouts


def http_checks(directory, *, drill, sku_switch=False, archive=False):
    missing = []
    other, timeouts = csv_counts(directory / "requests.csv", {"round", "http", "code"}, request_failures, missing)
    # 单行可能写到了 http/code，却没写到 switchPass。它仍属于明细总数，不能再和已归轮的计数相加。
    request_other = sum(other.values())
    request_timeouts = sum(timeouts.values())
    if None in other:
        missing.append("requests.csv 有请求无法确定轮次")
        del other[None], timeouts[None]
    timeline, _ = csv_counts(directory / "timeline.csv", {"http5xx"}, timeline_failures, missing)
    # 一轮在不同产物中可能只写了一部分。取各自已知的最大次数，再跨轮相加。
    other |= timeline

    def read(name):
        path = directory / name
        if archive and not path.exists():
            return {}
        try:
            data = json.loads(path.read_text())
            if not isinstance(data, dict):
                raise ValueError("需要 JSON 对象")
            return data
        except (OSError, ValueError) as exc:
            missing.append(f"{name} 无法读取（{exc.strerror if isinstance(exc, OSError) else exc}）")
            return {}

    def count(batch, label, round_id):
        statuses = batch.get("byStatus") if isinstance(batch, dict) else None
        other_count = 0
        if isinstance(statuses, dict) and all(type(n) is int and n >= 0 for n in statuses.values()):
            other_count = sum(n for key, n in statuses.items() if key.startswith("5") and key.partition(":")[0] != "503")
            timeouts[round_id] = max(timeouts[round_id], statuses.get("503:ASYNC_TIMEOUT", 0))
        else:
            missing.append(f"{label}/byStatus 缺失或无法读取")
        if isinstance(batch, dict) and "http5xxOther" in batch:
            explicit = batch["http5xxOther"]
            if type(explicit) is int and explicit >= 0:
                other_count = max(other_count, explicit)
            else:
                missing.append(f"{label}/http5xxOther 不是有效计数")
        other[round_id] = max(other[round_id], other_count)

    summary = read("summary.json")
    if "main" in summary or not archive:
        count(summary.get("main"), "summary.json/main", 0)
    retries = summary.get("retryRounds", [] if archive else None)
    if isinstance(retries, list):
        for i, batch in enumerate(retries, 1):
            number = batch.get("round", i) if isinstance(batch, dict) else i
            if type(number) is not int or number < 1:
                missing.append(f"summary.json/retryRounds 第 {i} 项的轮次无效")
                continue
            count(batch, f"summary.json/retryRounds 第 {number} 轮", number)
    else:
        missing.append("summary.json/retryRounds 缺失或无法读取")
    # 总汇总的 asyncTimeouts 只含主轮与补登，换款式要单独并入。
    async_timeouts = sum(value for key, value in timeouts.items() if key != "switch")
    if "asyncTimeouts" in summary:
        recorded = summary["asyncTimeouts"]
        if type(recorded) is int and recorded >= 0:
            async_timeouts = max(async_timeouts, recorded)
        else:
            missing.append("summary.json/asyncTimeouts 不是有效计数")
    if drill:
        failover = read("failover.json")
        embedded = summary.get("failover")
        if "skuSwitch" in failover:
            count(failover["skuSwitch"], "failover.json/skuSwitch", "switch")
        elif sku_switch:
            missing.append("failover.json/skuSwitch 缺失")
        if isinstance(embedded, dict) and "skuSwitch" in embedded:
            count(embedded["skuSwitch"], "summary.json/failover/skuSwitch", "switch")

    # 缺证据时这些是已知的下限。先保留已观察到的失败，不能因为另一轮没写完而漏计。
    other_total = max(request_other, sum(other.values()))
    async_total = max(request_timeouts, async_timeouts + timeouts["switch"])
    for total, label in [(other_total, "503 以外的 5xx"), (async_total, "ASYNC_TIMEOUT")]:
        if total or not missing:
            yield "invariant", total == 0, f"{label} 共 {total} 次，要求 0"
    for reason in missing:
        yield "validity", False, reason
