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


def drill_checks(d, s, mode, switch):
    w = read(d, "windows.json")
    f = read(d, "failover.json")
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

    checks = [(0 <= isolated < s["mainDurationMs"], f"隔离发生在主轮内（{isolated} ms）"),
              (w["beforeIsolation"]["requests"] + w["afterIsolation"]["requests"] == main["requests"]
               and summary["main202BeforeIsolation"] + summary["main202AfterIsolation"] == main["http202"],
               "隔离前后响应数与主轮对齐")]
    if mode in ("BROKER_CONFIRM", "REDIS_STREAM"):
        checks.append((bits > 0, f"新主比旧主少 {bits} 个去重位，要求大于 0"))
    if mode == "BROKER_CONFIRM":
        checks.extend([(summary["lostUsers"] == 0 and data_rows(d / "lost-users.csv") == 0, "主轮及补登零丢人"),
                       (summary["allUsersConfirmed"], "补登后所有用户均已收到成功并入库"),
                       ("登记进入核对模式" in (d / "verify-mode.log").read_text(), "已进入核对模式")])
        if switch:
            checks.extend([(summary["switchToldSuccessButNotInDb"] == 0 and data_rows(d / "switch-lost-users.csv") == 0,
                            "换款式收到成功但不在名单的人数为 0"),
                           (summary["skuMismatch"] == 0 and data_rows(d / "sku-mismatch.csv") == 0,
                            "换款式演练没有回显款式不符的用户")])
    return checks


def mode_checks(d, s):
    r = s["reconcile"]
    checks = [(r["dbRowsEqualsUsers"] and r["toldSuccessButNotInDb"] == 0, "主轮及补登零丢人且名单人数相符")]
    if (d / "db-cost.json").is_file():
        cost = read(d, "db-cost.json")
        cost["appCpuMillisPerRequest"] = s["cpu"]["appCpuMillis"] / cost["requests"]
        (d / "db-cost.json").write_text(json.dumps(cost, indent=2) + "\n")
    else:
        checks.append((False, "未取得完整数据库成本"))
    return checks


def main():
    p = argparse.ArgumentParser()
    p.add_argument("block", choices=("drill", "modes"))
    p.add_argument("directory", type=pathlib.Path)
    p.add_argument("mode")
    p.add_argument("--sku-switch", action="store_true")
    p.add_argument("--load-exit", type=int, default=0)
    a = p.parse_args()
    d = a.directory
    checks = [(a.load_exit == 0, f"负载进程退出码 {a.load_exit}")]
    try:
        s = read(d, "summary.json")
        checks.extend([(s["ackMode"] == a.mode, "实际模式与计划相符"),
                       (s["afterClose"]["ready"] and s["main"]["requests"] == s["users"], "已 ready 且主轮请求数相符")])
        checks.extend(drill_checks(d, s, a.mode, a.sku_switch) if a.block == "drill" else mode_checks(d, s))
    except (OSError, KeyError, TypeError, ValueError, StopIteration, ZeroDivisionError) as exc:
        checks.append((False, "证据缺失或无法读取：" + str(exc).replace(str(d) + "/", "")))
    result = "".join(("通过   " if ok else "没通过 ") + reason + "\n" for ok, reason in checks)
    (d / "checks.txt").write_text(result)
    print(result, end="")
    failures = [reason for ok, reason in checks if not ok]
    if failures:
        (d / "FAILED").write_text("\n".join(failures) + "\n")
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
