"""Recompute normal B rounds from the immutable cloud receipts, offline."""
import csv
import hashlib
import json
import math
import pathlib
import re
from collections import Counter
from datetime import datetime
from statistics import median

base = pathlib.Path(__file__).resolve().parent / "receipts"


def read_csv(directory, name):
    with (directory / name).open() as handle:
        yield from csv.DictReader(handle)


def summarize(directory):
    def load(name):
        return json.loads((directory / name).read_text())

    steps = load("failover.json")["steps"]
    promotion, = [s for s in steps if "REPLICAOF NO ONE" in s["step"]]
    begin = promotion["startMsSinceMainStart"]
    end = round(begin + promotion["tookMs"], 1)
    assert promotion["result"] == "OK"
    rows = []
    confirmed = set()
    for row in read_csv(directory, "requests.csv"):
        user = row["userId"]
        http = int(row["http"])
        if http == 200:
            confirmed.add(user)
        if row["round"] == "0" and row["switchPass"] == "false":
            start, latency = float(row["startMs"]), float(row["latencyMs"])
            rows.append((round(start + latency, 3), start, latency, http, user))
    rows.sort()
    actual = {row["userId"] for row in read_csv(directory, "final-db.csv")}
    assert len(rows) == len({r[4] for r in rows}) == 100000
    assert {r[3] for r in rows} == {200, 202}

    groups = {}
    for index, label in ((0, "responseEnd"), (1, "requestStart")):
        groups[label] = [
            dict(Counter(r[3] for r in rows if predicate(r[index])))
            for predicate in (lambda t: t < begin, lambda t: begin <= t <= end, lambda t: t > end)
        ]
    verify = (directory / "verify-mode.log").read_text().splitlines()
    enter_line, = [line for line in verify if "登记进入核对模式" in line]
    leave_line, = [line for line in verify if "登记退出核对模式" in line]
    enter, leave = (datetime.fromisoformat(line.split()[0]) for line in (enter_line, leave_line))
    first_202 = next(r[0] for r in rows if r[3] == 202)
    last_202 = next(r[0] for r in reversed(rows) if r[3] == 202)
    samples = list(read_csv(directory, "monitor.csv"))
    valid = [r for r in samples if not r["error"] and r["mainReady"] and r["mainUnacked"]]
    quiet = [int(r["tMs"]) for r in valid if 40000 <= int(r["tMs"]) <= 90000 and int(r["mainReady"]) == int(r["mainUnacked"]) == 0]
    latencies = sorted(r[2] for r in rows)
    binned = {}
    for lo, hi in ((0,end),(end,60000),(60000,80000),(80000,120000),(120000,240000)):
        binned[f"{lo}-{hi}"] = dict(Counter(r[3] for r in rows if lo < r[0] <= hi))
    clock_file = directory.parent / "control" / (directory.name+".clock")
    clocks = [json.loads(line)["boundMs"] for line in clock_file.read_text().splitlines() if line.strip()]
    assert clocks
    return {
        "promotionCommandMs": [begin,end],
        "statusCountsBeforeDuringAfterPromotion": groups,
        "verifyMode": {"enter": enter.isoformat(), "leave": leave.isoformat(),
                       "seconds": (leave-enter).total_seconds(),
                       "rebuiltRows": int(re.search(r"重建了 (\d+) 人",leave_line)[1])},
        "responseEndMs": {"first202":first_202, "last202":last_202,
                          "lastMain":rows[-1][0], "http200AfterLast202":sum(r[0]>last_202 and r[3]==200 for r in rows)},
        "latencyMs": {"p50": median(latencies), "p99": latencies[math.ceil(.99*len(rows))-1]},
        "responseEndStatusByPeriodMs": binned,
        "mainQueueEmptySamples40to90sMs":quiet,
        "signedValidity":load("DONE"), "clockBoundMsMax":max(clocks,default=None),
        "clockSamples":len(clocks), "uniqueMain":len(rows),"got200AnyRound":len(confirmed),
        "missing":len(confirmed-actual),"finalPeople":len(actual),
        "inputHashes": {n:hashlib.sha256((directory/n).read_bytes()).hexdigest()
                        for n in ["requests.csv","final-db.csv","failover.json","verify-mode.log","monitor.csv","DONE"]}
    }


if __name__ == "__main__":
    print(json.dumps([summarize(base / f"drill-r{i}-a1" / f"BROKER_CONFIRM-drill-r{i}-a1")
                      for i in (1,2,3)],indent=2,ensure_ascii=False))
