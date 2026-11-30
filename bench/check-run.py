"""根据实际名单和隔离时刻写演练证据，再判断本次运行能否发布。"""
import argparse
import csv
import json
import pathlib
import sys


def read(directory, name):
    return json.loads((directory / name).read_text())


def data_rows(path):
    with path.open() as f:
        rows = csv.reader(f)
        next(rows)  # 无表头的空文件不能当成“零丢失”。
        return sum(1 for _ in rows)


def other_5xx(batch):
    return sum(n for key, n in batch["byStatus"].items()
               if key.startswith("5") and key.partition(":")[0] != "503")


def http_checks(summary, switch_round=None):
    rounds = [summary["main"], *summary["retryRounds"]]
    other = sum(batch["http5xxOther"] if "http5xxOther" in batch else other_5xx(batch) for batch in rounds)
    async_timeouts = (summary["asyncTimeouts"] if "asyncTimeouts" in summary
                      else sum(batch["byStatus"].get("503:ASYNC_TIMEOUT", 0) for batch in rounds))
    if switch_round is not None:
        other += other_5xx(switch_round)
        async_timeouts += switch_round["byStatus"].get("503:ASYNC_TIMEOUT", 0)
    yield "invariant", other == 0, f"503 以外的 5xx 共 {other} 次，要求 0"
    yield "invariant", async_timeouts == 0, f"ASYNC_TIMEOUT 共 {async_timeouts} 次，要求 0"


def drill_checks(d, s, mode, switch):
    w = read(d, "windows.json")
    f = read(d, "failover.json")
    yield from http_checks(s, f["skuSwitch"] if switch else f.get("skuSwitch"))
    main, r = s["main"], s["reconcile"]
    isolated = f["isolatedAtMsSinceMainStart"]
    bits = f["lostOnFailover"]["bitsOnOldMasterNotOnNewMaster"]
    users = s["users"]
    last = w["allToldSuccessAtMs"] if w["usersToldSuccess"] == users else None
    summary = dict(main200=main["http200"], main202=main["http202"], main202Percent=100*main["http202"]/users,
                   lostUsers=r["toldSuccessButNotInDb"], switchToldSuccessButNotInDb=r["switchToldSuccessButNotInDb"],
                   finalRows=r["dbRows"], usersToldSuccess=w["usersToldSuccess"], skuMismatch=r["toldSkuDiffersFromDb"],
                   allUsersConfirmed=r["dbRows"] == users and w["usersToldSuccess"] == users,
                   bitsLostOnFailover=bits, bitsReallyLost=bits > 0,
                   lastFirst200AfterMainSeconds=max(0, (last-s["mainDurationMs"])/1000) if last is not None else None,
                   isolatedAtMsSinceMainStart=isolated, mainSeconds=s["mainDurationMs"]/1000)
    for side, field in [("beforeIsolation", "main202BeforeIsolation"), ("afterIsolation", "main202AfterIsolation")]:
        segment = w[side]
        count = sum(n for status, n in segment["byStatus"].items() if status.split(":")[0] == "202")
        summary[field] = count
        summary[field + "PercentOfMain"] = 100*count/users
        summary[field + "Percent"] = 100*count/segment["requests"] if segment["requests"] else None
    (d / "drill-summary.json").write_text(json.dumps(summary, indent=2) + "\n")

    yield "validity", 0 <= isolated < s["mainDurationMs"], f"隔离发生在主轮内（{isolated} ms）"
    aligned = (w["beforeIsolation"]["requests"] + w["afterIsolation"]["requests"] == main["requests"]
               and summary["main202BeforeIsolation"] + summary["main202AfterIsolation"] == main["http202"])
    yield "validity", aligned, "隔离前后响应数与主轮对齐"
    if mode in ("BROKER_CONFIRM", "REDIS_STREAM"):
        yield "validity", bits > 0, f"新主比旧主少 {bits} 个去重位，要求大于 0"
    if mode == "BROKER_CONFIRM":
        yield zero_check(d, "lost-users.csv", summary["lostUsers"], "主轮及补登确认后缺席")
        yield "invariant", summary["allUsersConfirmed"], f"已确认 {w['usersToldSuccess']} 人，入库 {r['dbRows']} 人，要求各 {users} 人"
        if switch:
            yield zero_check(d, "switch-lost-users.csv", summary["switchToldSuccessButNotInDb"], "换款式确认后缺席")
            yield zero_check(d, "sku-mismatch.csv", summary["skuMismatch"], "款式回显错误")
        yield "validity", "登记进入核对模式" in (d / "verify-mode.log").read_text(), "日志应包含进入核对模式的记录"


def zero_check(d, filename, count, label):
    rows = data_rows(d / filename)
    return "invariant", count == rows == 0, f"{label} {count} 人，清单 {rows} 行，要求均为 0"


def mode_checks(d, s):
    yield from http_checks(s)
    r = s["reconcile"]
    ok = r["dbRowsEqualsUsers"] and r["toldSuccessButNotInDb"] == 0
    yield "invariant", ok, f"确认后缺席 {r['toldSuccessButNotInDb']} 人，要求 0；名单 {r['dbRows']} 人，要求 {s['users']} 人"
    if (d / "db-cost.json").is_file():
        cost = read(d, "db-cost.json")
        cost["appCpuMillisPerRequest"] = s["cpu"]["appCpuMillis"] / cost["requests"]
        (d / "db-cost.json").write_text(json.dumps(cost, indent=2) + "\n")
    else:
        yield "validity", False, "未取得完整数据库成本"


def main():
    p = argparse.ArgumentParser()
    p.add_argument("block", choices=("drill", "modes"))
    p.add_argument("directory", type=pathlib.Path)
    p.add_argument("mode")
    p.add_argument("--sku-switch", action="store_true")
    p.add_argument("--load-exit", type=int, default=0)
    a = p.parse_args()
    d = a.directory
    checks = [("validity", a.load_exit == 0, f"负载进程退出码 {a.load_exit}")]
    try:
        s = read(d, "summary.json")
        checks.extend([("validity", s["ackMode"] == a.mode, "实际模式与计划相符"),
                       ("validity", s["afterClose"]["ready"] and s["main"]["requests"] == s["users"], "已 ready 且主轮请求数相符")])
        checks.extend(drill_checks(d, s, a.mode, a.sku_switch) if a.block == "drill" else mode_checks(d, s))
    except (OSError, KeyError, TypeError, ValueError, StopIteration, ZeroDivisionError) as exc:
        checks.append(("validity", False, "证据缺失或无法读取：" + str(exc).replace(str(d) + "/", "")))
    result = "".join(("通过   " if ok else "没通过 ") + reason + "\n" for _, ok, reason in checks)
    (d / "checks.txt").write_text(result)
    failures = {"invariant": [], "validity": []}
    for category, ok, reason in checks:
        if not ok:
            failures[category].append(reason)
    failed = any(failures.values())
    if failed:
        marker = d / "FAILED.tmp"
        marker.write_text(json.dumps(failures, ensure_ascii=False, indent=2) + "\n")
        marker.replace(d / "FAILED")
    print(result, end="")
    return int(failed)


if __name__ == "__main__":
    sys.exit(main())
