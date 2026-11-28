#!/usr/bin/env python3
"""把 bench/results 下各次压测的 summary.json 汇总成 Markdown 表格（README 和压测报告里的表都从这里来）。

    python3 -I bench/summarize.py
"""
import csv
import datetime as dt
import json
import pathlib

RESULTS = pathlib.Path(__file__).resolve().parent / "results"


def load(name):
    p = RESULTS / name / "summary.json"
    return json.loads(p.read_text()) if p.exists() else None


def container_cpu(name, summary):
    """主轮期间各容器的平均 CPU（docker stats，100% = 1 个核）。按 startedAt 和主轮时长截取采样。"""
    p = RESULTS / name / "docker-stats.csv"
    if not p.exists():
        return {}
    start = dt.datetime.fromisoformat(summary["startedAt"]).timestamp() * 1000 + 1000
    end = start + summary["main"]["seconds"] * 1000 - 1000
    acc = {}
    with p.open() as f:
        for row in csv.DictReader(f):
            t = int(row["epochMs"])
            if start <= t <= end:
                acc.setdefault(row["container"], []).append(float(row["cpuPercent"].rstrip("%")))
    return {k.replace("fairdrop-", "").replace("-1", ""): round(sum(v) / len(v)) for k, v in acc.items() if v}


def load_table(names):
    print("| 结果目录 | 模式 | 并发 | 请求数 | 用时 s | QPS | P50 ms | P95 ms | P99 ms | 最大 ms | 错误率 | 202 |")
    print("|---|---|---|---|---|---|---|---|---|---|---|---|")
    for n in names:
        d = load(n)
        if not d:
            continue
        m, l = d["main"], d["main"]["latencyMs"]
        print(f"| {n} | {d['ackMode']} | {d['concurrency']} | {m['requests']} | {m['seconds']} | {m['qps']:.0f} | "
              f"{l['p50']} | {l['p95']} | {l['p99']} | {l['max']} | {m['errorRate'] * 100:.2f}% | {m['http202']} |")


def backlog(name):
    """主轮期间每秒采样一次：收到 200 的人数减库里行数的最大值；对照组另给 XLEN 的最大值。"""
    p = RESULTS / name / "monitor.csv"
    gap, xlen = None, None
    with p.open() as f:
        for row in csv.DictReader(f):
            if row["error"] or not row["dbRegistrations"]:
                continue
            g = int(row["ok200"]) - int(row["dbRegistrations"])
            gap = g if gap is None else max(gap, g)
            x = int(row["streamLength"])
            xlen = x if xlen is None else max(xlen, x)
    return gap, xlen


def drain_table(names):
    print("| 结果目录 | 主轮期间「已回 200 − 库里行数」峰值 | 主轮期间 XLEN 峰值 | 调截止接口后第一次轮询时库里行数 | "
          "最后一个响应到这次轮询 | ready（距截止，Redis 时钟） | 最终行数 | 正好 10 万 |")
    print("|---|---|---|---|---|---|---|---|")
    for n in names:
        d = load(n)
        if not d:
            continue
        a, r = d["afterClose"], d["reconcile"]
        gap, xlen = backlog(n)
        print(f"| {n} | {gap} | {xlen if d['ackMode'] == 'REDIS_STREAM' else '—'} | {a['dbRegistrationsAtFirstPoll']} | "
              f"{a['dbFinalReachedLocalMsAfterLastResponse']} ms | {a['readyRedisMsAfterClosesAt']} ms | {r['dbRows']} | "
              f"{'是' if r['dbRows'] == r['usersToldSuccess'] == 100000 else '否'} |")


def cpu_table(names):
    print("| 结果目录 | 宿主机 CPU 平均 | 应用 JVM 平均核数 | LoadGen 平均核数 | 容器 CPU（docker stats，100% = 1 核） |")
    print("|---|---|---|---|---|")
    for n in names:
        d = load(n)
        if not d:
            continue
        c = d["cpu"]
        cc = container_cpu(n, d)
        cs = "、".join(f"{k} {v}%" for k, v in sorted(cc.items(), key=lambda kv: -kv[1]))
        print(f"| {n} | {c.get('hostCpuLoadAvg', 0) * 100:.0f}% | {c.get('appAvgCores', '')} | "
              f"{c['loadGenAvgCores']} | {cs} |")


def drill_table(names):
    print("| 结果目录 | 模式 | 切主时刻（主轮第几毫秒） | 复制延迟实测 P50 | 心跳差 | 新主上少的去重位 | 旧主 Stream 未投递 / 待确认 | "
          "告诉了成功 | 库里行数 | 告诉了成功却不在库里 | ready（距截止） |")
    print("|---|---|---|---|---|---|---|---|---|---|---|")
    for n in names:
        d = load(n)
        if not d:
            continue
        f, r, a = d["failover"], d["reconcile"], d["afterClose"]
        old = f["oldMasterAtIsolation"]
        lag = f.get("replicationLagBeforeFailoverMs", {})
        lost = f["lostOnFailover"]
        print(f"| {n} | {d['ackMode']} | {f['isolatedAtMsSinceMainStart']} | {lag.get('p50')} ms | "
              f"{lost['heartbeatGapMs']} ms | {lost['bitsOnOldMasterNotOnNewMaster']} | "
              f"{old.get('streamGroup.lag')} / {old.get('streamGroup.pending')} | {r['usersToldSuccess']} | "
              f"{r['dbRows']} | **{r['toldSuccessButNotInDb']}** | {a['readyRedisMsAfterClosesAt']} ms |")


def main():
    loads = ["broker-confirm-c200", "broker-confirm-c500", "redis-stream-c200", "redis-stream-c500"]
    extra = sorted(p.name for p in RESULTS.iterdir() if p.is_dir() and p.name.endswith(("-c50",)))
    print("### 登记压测（主轮）\n")
    load_table(loads + extra)
    print("\n### 截止后\n")
    drain_table(loads + extra)
    print("\n### CPU\n")
    cpu_table(loads + extra)
    drills = sorted(p.name for p in RESULTS.iterdir()
                    if p.is_dir() and "-drill-" in p.name and not p.name.endswith("-warmup"))
    print("\n### 切主演练\n")
    drill_table(drills)
    print("\n### 预热和冒烟（不计入结果）\n")
    load_table(sorted(p.name for p in RESULTS.iterdir() if p.is_dir() and p.name.endswith(("-warmup", "-smoke"))))


if __name__ == "__main__":
    main()
