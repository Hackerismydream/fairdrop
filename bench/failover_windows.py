#!/usr/bin/env python3
"""切主演练的主轮按「隔离」那一刻切成前后两段，算各段的 QPS、延迟和状态分布；再算最后一个人第一次拿到 200 是主轮开始后多久。

    python3 -I bench/failover_windows.py bench/results/<演练结果目录>  > bench/results/<演练结果目录>/windows.json

drill.sh 每次演练完自动跑一遍。输入是同一目录下的 requests.csv（太大，不进 git）和 failover.json，
输出的 windows.json 进 git，summarize.py 的「丢位后换款式」表从这里取数。

- 只算主轮（round 0），不算换款式那一轮（switchPass）；按请求「结束」的时刻归到隔离前或隔离后。
- 隔离后那一段从隔离算到主轮最后一个响应。
- allToldSuccessAtMs：每个人第一次拿到 200 的时刻（距主轮开始），取最大的那个；补登轮也算在里面。
  主轮里拿到 202 的人要等过重发冷却再提交一次，这个数就是「所有人都被告知成功」花了多久。
"""
import csv
import json
import pathlib
import sys


def pct(sorted_values, q):
    return round(sorted_values[min(len(sorted_values) - 1, int(q * len(sorted_values)))], 1)


def window(rows, start, end):
    sel = [r for r in rows if start <= r["end"] < end]
    lat = sorted(r["latency"] for r in sel)
    status = {}
    for r in sel:
        status[r["status"]] = status.get(r["status"], 0) + 1
    seconds = (end - start) / 1000
    return {
        "fromMs": round(start, 1), "toMs": round(end, 1), "requests": len(sel), "seconds": round(seconds, 2),
        "qps": round(len(sel) / seconds) if seconds > 0 else None,
        "latencyMs": {"p50": pct(lat, 0.5), "p99": pct(lat, 0.99)} if lat else None,
        "byStatus": dict(sorted(status.items(), key=lambda kv: -kv[1])),
    }


def main(path):
    d = pathlib.Path(path)
    isolated = json.loads((d / "failover.json").read_text())["isolatedAtMsSinceMainStart"]
    main_rows, first_ok = [], {}
    with (d / "requests.csv").open() as f:
        for r in csv.DictReader(f):
            end = float(r["startMs"]) + float(r["latencyMs"])
            if r["http"] == "200" and r["switchPass"] != "true":
                first_ok[r["userId"]] = min(end, first_ok.get(r["userId"], end))
            if r["round"] != "0" or r["switchPass"] == "true":
                continue
            main_rows.append({"end": end, "latency": float(r["latencyMs"]),
                              "status": f"{r['http']}:{r['status'] or r['code'] or r['error']}"})
    last = max(r["end"] for r in main_rows)
    out = {
        "isolatedAtMsSinceMainStart": isolated,
        "beforeIsolation": window(main_rows, 0, isolated),
        "afterIsolation": window(main_rows, isolated, last + 0.001),
        "usersToldSuccess": len(first_ok),
        "allToldSuccessAtMs": round(max(first_ok.values()), 1) if first_ok else None,
    }
    print(json.dumps(out, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main(sys.argv[1])
