"""Resolve actual experiment fields, not every numeric leaf in the results tree."""

import csv
import json
import re
from collections import defaultdict

from common import ROOT

RESULTS = ROOT / "bench/results"
NOTES = "course/notes/numbers/12-registration.md"
REPORT = "bench/REPORT.md"
NUM = re.compile(r"-?\d+(?:,\d{3})*(?:\.\d+)*")
MODES = ("broker-confirm", "redis-stream")


def nums(s):
    return [m[0].replace(",", "") for m in NUM.finditer(s)]


def read(name, file="summary.json"):
    return json.loads((RESULTS / name / file).read_text())


def delta(a, b):
    return [
        round(100 * (1 - a["qps"] / b["qps"]), 1),
        round(a["latencyMs"]["p99"] - b["latencyMs"]["p99"], 1),
    ]


def dataset():
    tables = {}
    facts = defaultdict(list)

    def fact(v, ref):
        k = f"{v:g}" if isinstance(v, float) else str(v)
        facts[k].append(ref)

    for mode in MODES:
        for c in (50, 200, 500):
            name = mode + "-" + ("low-" if c == 50 else "") + "c" + str(c)
            d = read(name)
            m = d["main"]
            l = m["latencyMs"]
            tables["load", mode, c] = (
                [
                    c,
                    m["seconds"],
                    round(m["qps"]),
                    l["p50"],
                    l["p95"],
                    l["p99"],
                    m["errorRate"] * 100,
                    m["http202"],
                ],
                name + "/summary.json main,concurrency",
            )
            r = name + "/summary.json"
            fact(
                round(d["cpu"]["hostCpuLoadAvg"] * 100), r + " cpu.hostCpuLoadAvg × 100"
            )
            ac = d["afterClose"]
            fact(
                round(ac["readyRedisMsAfterClosesAt"] / 1000, 1),
                r + " afterClose.readyRedisMsAfterClosesAt ÷ 1000",
            )
            fact(
                ac["dbFinalReachedLocalMsAfterLastResponse"],
                r + " afterClose.dbFinalReachedLocalMsAfterLastResponse",
            )
            with (RESULTS / name / "monitor.csv").open() as f:
                peak = max(
                    int(x["ok200"]) - int(x["dbRegistrations"])
                    for x in csv.DictReader(f)
                    if not x["error"] and x["dbRegistrations"]
                )
            fact(peak, name + "/monitor.csv max(ok200-dbRegistrations)")
            fact(d["users"], r + " users")
        for i in (1, 2, 3):
            name = f"{mode}-drill-run{i}"
            d = read(name)
            f = d["failover"]
            old = f["oldMasterAtIsolation"]
            r = d["reconcile"]
            tables["drill", mode, i] = (
                [
                    i,
                    f["replicationLagBeforeFailoverMs"]["p50"],
                    f["lostOnFailover"]["bitsOnOldMasterNotOnNewMaster"],
                    old["streamGroup.lag"],
                    old["streamGroup.pending"],
                    r["usersToldSuccess"],
                    r["dbRows"],
                    r["toldSuccessButNotInDb"],
                ],
                name + "/summary.json failover,reconcile",
            )
            fo = read(name, "failover.json")
            steps = fo["steps"]
            fact(
                fo["isolatedAtMsSinceMainStart"],
                name + "/failover.json isolatedAtMsSinceMainStart",
            )
            fact(
                round(
                    steps[-1]["startMsSinceMainStart"]
                    + steps[-1]["tookMs"]
                    - steps[0]["startMsSinceMainStart"],
                    1,
                ),
                name + "/failover.json steps[last].end - steps[first].start",
            )
            for v in (r.get("lostResponseEndMsRelativeToIsolation") or {}).values():
                if v is not None:
                    fact(
                        abs(v),
                        name
                        + "/summary.json reconcile.lostResponseEndMsRelativeToIsolation",
                    )
    for suffix in ("low-c50", "c200", "c500", "drill-run1", "drill-run2", "drill-run3"):
        a, b = [read(mode + "-" + suffix)["main"] for mode in MODES]
        ref = "{broker-confirm,redis-stream}-" + suffix + "/summary.json main"
        diff = delta(a, b)
        if suffix.startswith("drill"):
            i = int(suffix[-1])
            tables["pairs", "", i] = (
                [
                    i,
                    round(a["qps"]),
                    a["latencyMs"]["p99"],
                    round(b["qps"]),
                    b["latencyMs"]["p99"],
                    *diff,
                ],
                ref,
            )
        for v in diff:
            fact(v, ref + " paired delta")
    for name in [
        "broker-confirm-drill-skuswitch-" + s
        for s in ("before1", "run1", "after1", "after2", "after3")
    ] + ["redis-stream-drill-skuswitch-run1"]:
        d = read(name)
        for key, v in [
            ("main.http202", d["main"]["http202"]),
            ("reconcile.toldSkuDiffersFromDb", d["reconcile"]["toldSkuDiffersFromDb"]),
            (
                "failover.lostOnFailover.bitsOnOldMasterNotOnNewMaster",
                d["failover"]["lostOnFailover"]["bitsOnOldMasterNotOnNewMaster"],
            ),
            (
                "failover.skuSwitch.startMsSinceMasterIsolated",
                d["failover"]["skuSwitch"]["startMsSinceMasterIsolated"],
            ),
        ]:
            fact(v, name + "/summary.json " + key)
        w = read(name, "windows.json")
        fact(
            round(w["allToldSuccessAtMs"] / 1000 - d["main"]["seconds"], 1),
            name + "/windows.json allToldSuccessAtMs minus main.seconds",
        )
    for label, names in {
        "加核对模式之前": ["broker-confirm-drill-skuswitch-before1"],
        "加核对模式之后": [
            "broker-confirm-drill-skuswitch-after" + str(i) for i in (1, 2, 3)
        ],
        "对照组，不改": ["redis-stream-drill-skuswitch-run1"],
    }.items():
        group = [read(n) for n in names]
        lost = [d["failover"]["skuSwitch"]["lostBitUsers"] for d in group]
        wrong = [d["reconcile"]["toldSkuDiffersFromDb"] for d in group]
        statuses = [d["failover"]["skuSwitch"]["byStatus"] for d in group]
        if len(group) == 1:
            code, count = next(iter(statuses[0].items()))
            responses = [count, int(code.split(":")[0])]
        else:
            conflicts = [
                (i, sum(v for k, v in status.items() if k.startswith("409:")))
                for i, status in enumerate(statuses, 1)
            ]
            positive = [(i, count) for i, count in conflicts if count]
            common = max(statuses[0], key=statuses[0].get)
            if len({count for i, count in positive}) != 1:
                raise ValueError("recheck pooled SKU conflict counts")
            responses = [
                int(common.split(":")[0]),
                *[i for i, count in positive],
                positive[0][1],
                409,
            ]
        tables["sku", label, 0] = (
            [len(group), *lost, *responses, *wrong],
            ",".join(names)
            + "/summary.json failover.skuSwitch,reconcile.toldSkuDiffersFromDb",
        )
    for name in ("broker-confirm-ab-before-c200", "broker-confirm-ab2-before-c200"):
        fact(round(read(name)["main"]["qps"]), name + "/summary.json main.qps")
    for values, ref in tables.values():
        for v in values:
            fact(v, ref)
    for i, line in enumerate(
        (RESULTS / "leak-check/result.txt").read_text().splitlines(), 1
    ):
        for v in nums(line):
            fact(v, "leak-check/result.txt:" + str(i))
    return tables, facts


def table_check(header, line, tables):
    cells = [x.strip() for x in line.strip("|").split("|")]
    if header.startswith("| 代码 | 次数 | 新主上少的去重位"):
        key = ("sku", cells[0], 0)
        if key not in tables:
            return dict(ok=False, issue="unrecognized SKU condition", actual=cells)
        expected, ref = tables[key]
        vals = nums("|".join(cells[1:]))
        return dict(
            ok=list(map(float, vals)) == expected,
            expected=expected,
            actual=vals,
            source=ref,
        )
    if header.startswith("| 模式 | 并发 | 用时"):
        kind = "load"
    elif header.startswith("| 模式 | 第几次 | 复制延迟"):
        kind = "drill"
    elif header.startswith("| 第几次 | BROKER_CONFIRM QPS"):
        kind = "pairs"
    else:
        return
    if kind == "pairs":
        mode = ""
        vals = nums(line)
    else:
        mode = cells[0].split("（")[0].lower().replace("_", "-")
        vals = nums("|".join(cells[1:]))
    key = (kind, mode, int(vals[0])) if vals and vals[0].isdigit() else None
    if key not in tables:
        return dict(ok=False, issue="unrecognized row identity", actual=cells)
    expected, ref = tables[key]
    return dict(
        ok=list(map(float, vals)) == expected,
        expected=expected,
        actual=vals,
        source=ref,
    )


def compare_report(tables):
    """Independently project the report's wider tables onto the chapter columns."""
    checked = []
    section = ""
    for n, text in enumerate((ROOT / REPORT).read_text().splitlines(), 1):
        if text.startswith("#"):
            section = text
        cells = [x.strip() for x in text.strip("|").split("|")]
        if not text.startswith("|") or len(cells) < 3:
            continue
        mode = cells[0].lower().replace("_", "-")
        if mode in MODES and cells[1].isdigit():
            i = int(cells[1])
            if "3.2 主轮结果" in section:
                vals, ref = tables["load", mode, i]
                indexes = [1, 2, 3, 4, 5, 6, 8, 9]
            elif "4.3 结果" in section:
                vals, ref = tables["drill", mode, i]
                indexes = [1, 3, 5, 6, 7, 8, 9]
            elif "3.3 截止后" in section:
                name = mode + "-" + ("low-c50" if i == 50 else "c" + str(i))
                d = read(name)
                a = d["afterClose"]
                with (RESULTS / name / "monitor.csv").open() as f:
                    peak = max(
                        int(x["ok200"]) - int(x["dbRegistrations"])
                        for x in csv.DictReader(f)
                        if not x["error"] and x["dbRegistrations"]
                    )
                vals = [
                    peak,
                    a["dbRegistrationsAtFirstPoll"],
                    a["dbFinalReachedLocalMsAfterLastResponse"],
                    a["readyRedisMsAfterClosesAt"],
                    d["reconcile"]["dbRows"],
                ]
                indexes = [2, 4, 5, 6, 7]
                ref = name + "/summary.json afterClose,reconcile and monitor.csv"
            else:
                continue
        elif (
            mode.startswith(tuple(m + "-drill-skuswitch-" for m in MODES))
            and len(cells) == 12
        ):
            d = read(mode)
            vals = [
                d["failover"]["lostOnFailover"]["bitsOnOldMasterNotOnNewMaster"],
                d["failover"]["skuSwitch"]["lostBitUsers"],
                d["reconcile"]["toldSkuDiffersFromDb"],
            ]
            ref = mode + "/summary.json failover.skuSwitch,reconcile"
            indexes = [2, 3, 11]
        else:
            continue
        observed = [float(v) for i in indexes for v in nums(cells[i])]
        checked.append(
            dict(
                line=n,
                expected=vals,
                observed=observed,
                ok=observed == vals,
                source=ref,
            )
        )
    return checked
