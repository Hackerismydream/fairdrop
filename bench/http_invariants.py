"""从独立落盘的主轮、补登和换款式汇总核对 HTTP 不变量。"""
import json


def http_checks(directory, *, drill, sku_switch=False, archive=False):
    missing = []
    other = async_timeouts = 0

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

    def count(batch, label):
        nonlocal other, async_timeouts
        statuses = batch.get("byStatus") if isinstance(batch, dict) else None
        other_count = 0
        if isinstance(statuses, dict) and all(type(n) is int and n >= 0 for n in statuses.values()):
            other_count = sum(n for key, n in statuses.items() if key.startswith("5") and key.partition(":")[0] != "503")
            async_timeouts += statuses.get("503:ASYNC_TIMEOUT", 0)
        else:
            missing.append(f"{label}/byStatus 缺失或无法读取")
        if isinstance(batch, dict) and "http5xxOther" in batch:
            explicit = batch["http5xxOther"]
            if type(explicit) is int and explicit >= 0:
                other_count = max(other_count, explicit)
            else:
                missing.append(f"{label}/http5xxOther 不是有效计数")
        other += other_count

    summary = read("summary.json")
    if "main" in summary or not archive:
        count(summary.get("main"), "summary.json/main")
    retries = summary.get("retryRounds", [] if archive else None)
    if isinstance(retries, list):
        for i, batch in enumerate(retries, 1):
            count(batch, f"summary.json/retryRounds 第 {i} 轮")
    else:
        missing.append("summary.json/retryRounds 缺失或无法读取")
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
            count(failover["skuSwitch"], "failover.json/skuSwitch")
        elif isinstance(embedded, dict) and "skuSwitch" in embedded:
            # LoadGen 结束时把同一份切主报告也写进了总汇总，不能重复计数。
            count(embedded["skuSwitch"], "summary.json/failover/skuSwitch")
            if sku_switch:
                missing.append("failover.json/skuSwitch 缺失")
        elif sku_switch:
            missing.append("failover.json/skuSwitch 缺失")

    # 缺证据时这些是已知的下限。先保留已观察到的失败，不能因为另一轮没写完而漏计。
    for total, label in [(other, "503 以外的 5xx"), (async_timeouts, "ASYNC_TIMEOUT")]:
        if total or not missing:
            yield "invariant", total == 0, f"{label} 共 {total} 次，要求 0"
    for reason in missing:
        yield "validity", False, reason
