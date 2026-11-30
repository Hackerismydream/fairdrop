#!/usr/bin/env python3
"""把 bench/results 下各次压测的 summary.json 汇总成 Markdown 表格（README 和压测报告里的表都从这里来）。

    python3 -I bench/summarize.py
"""
import argparse
import csv
import datetime as dt
import fnmatch
import itertools
import json
import math
import pathlib
import re
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
from http_invariants import http_checks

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


def count_503(batch):
    return sum(n for key, n in batch["byStatus"].items() if key.partition(":")[0] == "503")


def load_table(names):
    print("| 结果目录 | 模式 | 并发 | 请求数 | 用时 s | QPS | P50 ms | P95 ms | P99 ms | 最大 ms | 其他错误率（除 503） | 503（主轮） | 补登后仍 503 | 202 |")
    print("|---|---|---|---|---|---|---|---|---|---|---|---|---|---|")
    for n in names:
        d = load(n)
        if not d:
            continue
        m, l = d["main"], d["main"]["latencyMs"]
        if "http503" in m:
            main503, rate503, error_rate = m["http503"], m["rate503"], m["errorRateExcl503"]
        else:
            main503 = count_503(m)
            errors = sum(count for key, count in m["byStatus"].items()
                         if not key.startswith("2") and key.partition(":")[0] != "503")
            rate503 = main503 / m["requests"]
            error_rate = errors / m["requests"]
        still503 = d.get("still503AfterRetries")
        if still503 is None:
            still503 = count_503((d["retryRounds"] or [m])[-1])
        print(f"| {n} | {d['ackMode']} | {d['concurrency']} | {m['requests']} | {m['seconds']} | {m['qps']:.0f} | "
              f"{l['p50']} | {l['p95']} | {l['p99']} | {l['max']} | {error_rate * 100:.2f}% | "
              f"{main503}（{rate503 * 100:.2f}%） | {still503} | {m['http202']} |")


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


def build_commit(name):
    """drill.sh 写的 build.txt：这次演练用的提交（前 7 位），src/main 有未提交的改动时标出来。"""
    p = RESULTS / name / "build.txt"
    if not p.exists():
        return "—"
    lines = p.read_text().splitlines()
    commit = lines[0].split()[1][:7]
    dirty = lines[1].split("：")[1].split()[0]
    return commit if dirty == "0" else f"{commit}（src/main 有 {dirty} 个未提交的文件）"


def short_status(by_status):
    return "、".join(f"{k} {v}" for k, v in sorted(by_status.items(), key=lambda kv: -kv[1]))


def sku_switch_table(names):
    """--sku-switch 的演练：切主后丢了去重位的人马上换一个款式提交。"""
    print("| 结果目录 | 代码 | 新主上少的去重位 | 换款式的人 | 换款式那一轮的响应 | 主轮响应 | 主轮 QPS：隔离前 / 隔离后 | "
          "隔离后 P99 | 所有人都拿到 200（距主轮开始） | 告诉了成功 | 库里行数 | **回了 200、款式和库里不一样** |")
    print("|---|---|---|---|---|---|---|---|---|---|---|---|")
    # 修复前、修复的第一版、修复后，最后是对照组
    order = {"before": 0, "run": 1, "after": 2}
    names = sorted(names, key=lambda n: (n.startswith("redis-stream"),
                                         next((v for k, v in order.items() if f"skuswitch-{k}" in n), 9), n))
    for n in names:
        d = load(n)
        if not d or "skuSwitch" not in d["failover"]:
            continue
        f, r, s = d["failover"], d["reconcile"], d["failover"]["skuSwitch"]
        wp = RESULTS / n / "windows.json"
        w = json.loads(wp.read_text()) if wp.exists() else None
        qps = f"{w['beforeIsolation']['qps']} / {w['afterIsolation']['qps']}" if w else "—"
        p99 = f"{w['afterIsolation']['latencyMs']['p99']} ms" if w else "—"
        all_ok = f"{w['allToldSuccessAtMs'] / 1000:.1f} 秒" if w else "—"
        print(f"| {n} | {build_commit(n)} | {f['lostOnFailover']['bitsOnOldMasterNotOnNewMaster']} | "
              f"{s['lostBitUsers']} | {short_status(s['byStatus'])} | {short_status(d['main']['byStatus'])} | "
              f"{qps} | {p99} | {all_ok} | {r['usersToldSuccess']} | {r['dbRows']} | **{r['toldSkuDiffersFromDb']}** |")


def main():
    # 后两个是同步写库 SYNC_DB（bench/run-load-suite.sh SYNC_DB 的默认目录名），还没跑过时目录不在，表里没有这两行
    loads = ["broker-confirm-c200", "broker-confirm-c500", "redis-stream-c200", "redis-stream-c500",
             "sync-db-c200", "sync-db-c500"]
    extra = sorted(p.name for p in RESULTS.iterdir() if p.is_dir() and not p.name.startswith("local-") and p.name.endswith(("-c50",)))
    print("### 登记压测（主轮）\n")
    load_table(loads + extra)
    print("\n### 截止后\n")
    drain_table(loads + extra)
    print("\n### CPU\n")
    cpu_table(loads + extra)
    drills = sorted(p.name for p in RESULTS.iterdir()
                    if p.is_dir() and not p.name.startswith("local-") and "-drill-" in p.name
                    and not p.name.endswith(("-warmup", ".partial")))
    print("\n### 切主演练\n")
    drill_table(drills)
    print("\n### 切主演练：丢位后换款式\n")
    sku_switch_table(drills)
    # 不切主时修复前后背靠背的 A/B，按跑的顺序：第一对先修复前，第二对先修复后
    ab = [n for n in ["broker-confirm-ab-before-c200", "broker-confirm-ab-after-c200",
                      "broker-confirm-ab2-after-c200", "broker-confirm-ab2-before-c200"] if load(n)]
    if ab:
        print("\n### 不切主：修复前后背靠背（代码看各目录的 build.txt）\n")
        load_table(ab)
        print()
        cpu_table(ab)
    print("\n### 预热和冒烟（不计入结果）\n")
    load_table(sorted(p.name for p in RESULTS.iterdir() if p.is_dir() and not p.name.startswith("local-") and p.name.endswith(("-warmup", "-smoke"))))


def aggregate(values, op):
    if op == "all-true":
        if not all(v is True for v in values):
            raise ValueError("all-true 未成立")
        return "全部为 true"
    if any(type(v) not in (int, float) or not math.isfinite(v) for v in values):
        raise ValueError("缺少有效的数值")
    if op == "range":
        return f"{min(values):g}–{max(values):g}"
    if op == "sum":
        return f"{sum(values):g}"
    if op == "all-zero":
        if any(values):
            raise ValueError("all-zero 未成立")
        return "全部为 0"
    raise ValueError(f"未知聚合方式 {op}")


def prior_attempts(root):
    """同一逻辑轮次可以有多个现场；保留现场目录名和原来的块名/运行名。"""
    attempts = []
    for pattern in ("*/.failed/*/*", "*/.rejected/*/*", "*/*.partial"):
        for path in sorted(root.glob(pattern)):
            if path.is_dir():
                block = path.relative_to(root).parts[0]
                name = path.name.removesuffix(".partial")
                attempts.append((f"{block}/{name}", path))
    return attempts


def archived_failures(marker):
    text = marker.read_text().strip()
    if text.startswith("{"):
        failures = json.loads(text)
        for kind in ("invariant", "validity"):
            reasons = failures[kind]
            if not isinstance(reasons, list) or any(not isinstance(r, str) or not r.strip() for r in reasons):
                raise ValueError(f"FAILED 的 {kind} 字段应为原因列表")
        return failures["invariant"], ["有效性或环境：" + r for r in failures["validity"]]
    # 旧 FAILED 逐行写原因。保留旧检查器的对账结论，其余原文列出，原始对账值仍独立核查。
    invariant = ("主轮及补登", "已确认 ", "补登后所有用户", "换款式", "款式回显错误", "确认后缺席")
    reasons = text.splitlines()
    return ([r for r in reasons if r.startswith(invariant)],
            ["旧版记录：" + r for r in reasons if not r.startswith(invariant)])


# LoadGen 的三份清单早于 summary.json 落盘。只有完整表头才能将一份清单记为零行。
LOSS_CSV_HEADERS = {
    "lost-users.csv": "userId,round,status,acceptedAt,startMsSinceMainStart,endMsSinceMainStart,endMsSinceMasterIsolated",
    "switch-lost-users.csv": "userId",
    "sku-mismatch.csv": "userId,round,switchPass,requestedSku,toldSku,status,dbSku,endMsSinceMainStart,endMsSinceMasterIsolated",
}


def loss_list_rows(path, header):
    with path.open(encoding="utf-8", newline="") as source:
        rows = csv.reader(source, strict=True)
        columns = header.split(",")
        if next(rows, None) != columns:
            raise ValueError("表头不完整或不匹配")
        count = 0
        for row in rows:
            if len(row) != len(columns) or not row[0].isdecimal():
                raise ValueError(f"第 {rows.line_num} 行数据不完整，此前有 {count} 条完整数据行")
            count += 1
        return count


def interrupted_loss_lists(directory):
    for filename, header in LOSS_CSV_HEADERS.items():
        path = directory / filename
        if path.exists():
            try:
                count = loss_list_rows(path, header)
                yield path, f"{count} 条数据行", count > 0
            except (OSError, ValueError, csv.Error) as exc:
                reason = exc.strerror if isinstance(exc, OSError) else str(exc)
                yield path, f"无法核对清单（{reason}）", True


def archive_evidence(root, registry, lines, errors):
    """按切主和对账的实际进度列现场，只把有对账值的尝试交给指标核对。"""
    waivers = {}
    waiver_file = root / "waivers.json"
    if waiver_file.exists():
        try:
            data = json.loads(waiver_file.read_text())
            if not isinstance(data, dict) or any(not isinstance(r, str) or not r.strip() for r in data.values()):
                raise ValueError("每个现场相对路径须对应非空原因")
            waivers = data
        except (OSError, ValueError) as exc:
            errors.append(f"waivers.json 读取失败（{exc}）")
    evidence_files = {"drill": {"drill-summary.json"}}
    for groups in registry.values():
        for group in groups:
            if any(op in ("all-true", "all-zero") for _, op in group["metrics"].values()):
                source = pathlib.PurePosixPath(group["glob"])
                evidence_files.setdefault(source.parts[0], set()).add(source.name)
    evidence, blockers = [], []
    archives = prior_attempts(root)
    if archives:
        lines.extend(["## 失败、中断与被替换的运行", ""])
    for name, path in archives:
        rel = str(path.relative_to(root))
        notes = []
        if path.name.endswith(".partial"):
            errors.append(f"{rel} 尚未发布")
        marker = path / "FAILED"
        if marker.is_file():
            notes.append(f"[FAILED]({rel}/FAILED)")
            try:
                invariants, other_notes = archived_failures(marker)
                notes.extend(other_notes)
                notes.extend("不变量：" + r for r in invariants)
                errors.extend(f"{rel}/FAILED：{r}" for r in invariants)
                if invariants:
                    blockers.append((name, marker, "对账不变量未通过"))
            except (OSError, ValueError, KeyError, TypeError) as exc:
                errors.append(f"{rel}/FAILED 读取失败（{exc}）")
                blockers.append((name, marker, "无法判定 FAILED 的原因"))

        raw = (path / "summary.json").is_file()
        block = name.split("/", 1)[0]
        raw_failures = []
        if block in ("drill", "modes"):
            raw_failures = [reason for _, ok, reason in http_checks(path, drill=block == "drill", archive=True)
                            if not ok]
        if raw_failures:
            sources = [path / f for f in ("timeline.csv", "requests.csv", "failover.json", "summary.json")
                       if (path / f).is_file()]
            links = "、".join(f"[{p.name}]({p.relative_to(root)})" for p in sources)
            notes.append(f"{links}：{'；'.join(raw_failures)}")
            for reason in raw_failures:
                errors.append(f"{rel}：{reason}")
                blockers.append((name, path, reason))
        lists = list(interrupted_loss_lists(path)) if not raw and block in ("drill", "modes") else []
        list_blocks_waiver = False
        for source, note, blocked in lists:
            link = source.relative_to(root)
            notes.append(f"[{source.name}]({link}) {note}")
            if blocked:
                list_blocks_waiver = True
                errors.append(f"{link} {note}")
                blockers.append((name, source, note))
        is_drill = block == "drill"
        switched = is_drill and (path / "failover.json").is_file()
        if switched and not raw:
            reason = waivers.pop(rel, None) if not path.name.endswith(".partial") else None
            if reason and not list_blocks_waiver and not raw_failures:
                notes.append(f"已开始隔离，尚无对账汇总，[豁免记录](waivers.json) {reason}")
            else:
                notes.append("已开始隔离，尚无对账汇总")
                if reason:
                    notes.append(f"原始证据阻止豁免，[未采纳的豁免记录](waivers.json) {reason}")
                errors.append(f"{rel} 已开始隔离，尚无对账汇总（缺少 summary.json）")
                blockers.append((name, path / "failover.json", "已开始隔离，尚无对账汇总"))
        # 已有派生汇总或 DONE 的旧现场也保留，不能用原始文件缺失掩盖已记录的丢失。
        if raw or (path / "DONE").is_file() or any((path / f).is_file() for f in evidence_files.get(block, ())):
            evidence.append((name, path))
        elif not switched:
            if raw_failures:
                notes.append("已写 HTTP 证据，尚无对账汇总")
            elif lists:
                notes.append("已写对账清单，尚无对账汇总")
            else:
                notes.append("切主前中断，不作证据" if is_drill else "对账前中断，不作证据")
        lines.append(f"- [{rel}/]({rel}/)" + (" " + "。".join(notes) if notes else ""))
    if archives:
        lines.append("")
    errors.extend(f"waivers.json 中的 {rel} 不对应切主后缺少对账的归档现场" for rel in waivers)
    return evidence, blockers


# LoadGen 先写原始对账，随后演练才生成 drill-summary。两步之间中断也要核对同一批用户。
RAW_DRILL_INVARIANTS = {
    "lostUsers": ("reconcile.toldSuccessButNotInDb",),
    "switchToldSuccessButNotInDb": ("reconcile.switchToldSuccessButNotInDb",),
    "skuMismatch": ("reconcile.toldSkuDiffersFromDb",),
    "allUsersConfirmed": ("users", "reconcile.usersToldSuccess", "reconcile.dbRows"),
}


def read_metric(path, fields, *, archived_gateway=False):
    data = json.loads(path.read_text())
    values = []
    for field in fields:
        value = data
        for part in field.split("."):
            value = value[part]
        values.append(value)
    if len(values) == 1:
        # 旧演练把未观测到开路写成 null。仅归档且已明确无开路起点时，可知区间内请求数为零。
        if (archived_gateway and fields == ("requestsWhileOpen",) and values[0] is None
                and data.get("valid") is False and "firstOpenRequestCount" in data
                and data["firstOpenRequestCount"] is None):
            return 0
        return values[0]
    if any(type(v) is not int or v < 0 for v in values) or values[0] < 1:
        raise ValueError("用户数和名单数必须为有效计数")
    return all(v == values[0] for v in values[1:])


def formal_posts_error(root, names, complete_runs, window):
    rounds = {f"ai/posts-frozen-{n}" for n in range(1, 4)}
    if set(names) != rounds or not rounds <= complete_runs or not window.get("end") or window.get("smoke"):
        return "正式帖子指标需要已完成窗口的三个 frozen 轮次"
    run_ids = set()
    identities = []
    try:
        for name in names:
            folder = root / name
            done = json.loads((folder / "DONE").read_text())
            score = json.loads((folder / "score.json").read_text())
            meta = json.loads((folder / "metadata.json").read_text())
            if (done["block"] != "ai" or done["clockExceeded"] is not False
                    or score["set"] != "posts" or score["split"] != "frozen"
                    or score["valid"] is not True or score["stub"] is not False
                    or score["lockedBeforeFrozen"] is not True or score["items"] != 350
                    or score["reusedCalls"] != 0 or score["skipped"] != []
                    or score["timeouts"] != dict(profile="eval", attemptTimeoutMs=10000, deadlineMs=20000)
                    or not re.fullmatch(r"[0-9a-f]{64}", score["datasetSha256"])
                    or not re.fullmatch(r"[A-Za-z0-9_-]{1,48}", score["runId"])):
                return f"{name} 的回执未达到正式 frozen 条件"
            for key in ("set", "split", "stub", "timeouts", "runId", "lockedBeforeFrozen",
                        "datasetSha256", "commit", "jarSha256", "model", "rulesSha256",
                        "promptSha256", "schemaSha256", "maxCalls", "concurrency"):
                if meta[key] != score[key]:
                    return f"{name} 的元数据与分数不一致"
            if any(meta[key] != window[key] for key in ("commit", "jarSha256")):
                return f"{name} 与窗口构建不一致"
            identities.append({k: v for k, v in meta.items() if k != "runId"})
            run_ids.add(meta["runId"])
    except (OSError, KeyError, TypeError, ValueError) as exc:
        return f"正式帖子评测回执不完整（{exc}）"
    if len(run_ids) != 3 or not all(identity == identities[0] for identity in identities):
        return "正式帖子评测需要三个不同 runId 和相同的数据、构建及参评条件"


def window_index(root):
    registry = json.loads((RESULTS.parent / "resume-metrics.yaml").read_text())
    manifest = root / "window.json"
    window = json.loads(manifest.read_text()) if manifest.exists() else {}
    planned = set(window.get("planned", []))
    known = set(planned)
    errors = []
    exceeded = []
    for receipt in sorted(root.glob("*/*/DONE")):
        name = str(receipt.parent.relative_to(root))
        if not manifest.exists():
            known.add(name)
        try:
            if json.loads(receipt.read_text()).get("clockExceeded"):
                exceeded.append(f"[{name}]({name}/DONE)")
        except (OSError, ValueError, AttributeError) as e:
            errors.append(f"{name}/DONE 读取失败（{e}）")
    lines = [f"# {root.name} 指标索引", ""]
    if root.name.startswith("local-"):
        lines.extend(["冒烟，不上简历。", ""])
    if exceeded:
        lines.extend(["时钟超限，不作数。涉及运行：" + "、".join(exceeded), ""])
    archives, blockers = archive_evidence(root, registry, lines, errors)
    lines.extend(["| 条目 | 运行组 | 指标 | 聚合 | 结果 | 原始文件与字段 |", "|---|---|---|---|---|---|"])
    complete_runs = set()
    scheduled = set()
    receipts = sorted(root.glob("*/.group-*.json"))
    for receipt in receipts:
        group = json.loads(receipt.read_text())
        runs = {f"{r['block']}/{r['name']}" for r in group["spec"]["runs"]}
        scheduled.update(runs)
        if group["complete"]:
            complete_runs.update(runs)
        else:
            errors.append(f"{receipt.parent.name}/{receipt.name} 的配对尚未完成")
    paired_blocks = {p.parent.name for p in receipts}
    if receipts and not manifest.exists():
        known = scheduled | {name for name in known if name.split("/")[0] not in paired_blocks}
    for name in sorted(planned - complete_runs):
        errors.append(f"{name} 缺少已完成的配对回执")
    if manifest.exists() and "end" not in window:
        errors.append("窗口尚未完成")
    for item, groups in registry.items():
        for group in groups:
            dims = group.get("dimensions", {})
            for vals in itertools.product(*dims.values()):
                glob = pathlib.PurePosixPath(group["glob"].format(**dict(zip(dims, vals))))
                names = sorted(n for n in known if fnmatch.fnmatchcase(n, str(glob.parent)))
                posts_error = None
                if group.get("formalPostsRounds") and not root.name.startswith("local-"):
                    posts_error = formal_posts_error(root, names, complete_runs, window)
                for metric, (field, op) in group["metrics"].items():
                    values, sources, problems = [], [], []
                    if posts_error:
                        problems.append(posts_error)
                    if not names:
                        problems.append(f"缺少 {glob}")
                    attempts = [(root / name, True) for name in names]
                    if op in ("all-zero", "all-true") and field not in group.get("validity", []):
                        attempts.extend((p, False) for name, p in archives if fnmatch.fnmatchcase(name, str(glob.parent)))
                        for name, marker, reason in blockers:
                            if fnmatch.fnmatchcase(name, str(glob.parent)):
                                rel = marker.relative_to(root)
                                sources.append(f"[{rel}]({rel})")
                                problems.append(f"{rel} {reason}")
                    for attempt, published in attempts:
                        path, fields = attempt / glob.name, (field,)
                        if (not published and glob.name == "drill-summary.json" and field in RAW_DRILL_INVARIANTS
                                and (attempt / "summary.json").is_file()):
                            path, fields = attempt / "summary.json", RAW_DRILL_INVARIANTS[field]
                        rel = path.relative_to(root)
                        source = " == ".join(fields)
                        sources.append(f"[{rel}]({rel}) `{source}`")
                        try:
                            needs_receipt = manifest.exists() or attempt.parent.name in paired_blocks
                            if published and needs_receipt and str(attempt.relative_to(root)) not in complete_runs:
                                raise ValueError("缺少已完成的配对回执")
                            if published and not (attempt / "DONE").is_file():
                                raise ValueError("缺少 DONE")
                            if op == "range" and group.get("rangeRequiresAllTrue"):
                                for gate, aggregate_op in group["metrics"].values():
                                    if aggregate_op == "all-true" and read_metric(path, (gate,)) is not True:
                                        raise ValueError(f"用时前提 {gate} 未通过")
                            value = read_metric(path, fields, archived_gateway=(
                                not published and glob.parts[0] == "ai" and glob.name == "drill-summary.json"))
                        except (OSError, KeyError, TypeError, ValueError) as e:
                            problems.append(f"{rel} {source} 读取失败（{e}）")
                            continue
                        if not published:
                            try:
                                aggregate([value], op)
                            except ValueError as e:
                                problems.append(f"{rel} {source} {e}，观测值 {value}")
                        values.append(value)
                    result = "失败"
                    if not problems:
                        try:
                            result = aggregate(values, op)
                        except ValueError as e:
                            problems.append(f"{glob} {field} {e}，观测值 {values}")
                    errors.extend(problems)
                    lines.append(f"| {item} | `{glob.parent}` | {metric} | {op} | {result} | {'、'.join(sources)} |")
    if errors:
        lines.extend(["", "## 未通过", "", *[f"- {e}" for e in dict.fromkeys(errors)]])
    (root / "INDEX.md").write_text("\n".join(lines) + "\n")
    for reason in dict.fromkeys(errors):
        print(reason, file=sys.stderr)
    return int(bool(errors))


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--window")
    args = parser.parse_args()
    if args.window is None:
        main()
    elif re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._-]*", args.window) and (RESULTS / args.window).is_dir():
        sys.exit(window_index(RESULTS / args.window))
    else:
        parser.error("窗口不存在或名字无效")
