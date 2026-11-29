"""Bind frequent narrative measurements to named fields and units. Unrecognized
wording stays in the manual review queue, even when its digits occur elsewhere.
"""

import re

from evidence import MODES, RESULTS, ROOT, delta, read


def rules(tables):
    patterns = []
    number = r"(\d[\d,]*(?:\.\d+)?)"

    def add(pattern, values, ref):
        patterns.append((re.compile(pattern.replace("#", number)), values, ref))

    streams = [tables["drill", "redis-stream", i][0] for i in (1, 2, 3)]
    misses = [r[-1] for r in streams]
    refs = "redis-stream-drill-run{1,2,3}/summary.json reconcile.toldSuccessButNotInDb"
    add(r"(?:分别有 |三次是 |：对照组 )#、#、#(?= 人收| 人提|）)", misses, refs)
    add(
        r"对照组(?:（Redis Stream）)?(?:每次|的)\s*#[–—]#\s*人",
        [min(misses), max(misses)],
        refs,
    )
    add(
        r"新主上少了 # 个去重位，收到",
        [streams[1][2]],
        tables["drill", "redis-stream", 2][1],
    )
    drills = [read(m + "-drill-run" + str(i)) for m in MODES for i in (1, 2, 3)]

    def bounds(values):
        return [min(values), max(values)]

    add(
        r"隔离发生在主轮第 #[–—]#ms",
        bounds([d["failover"]["isolatedAtMsSinceMainStart"] for d in drills]),
        "*-drill-run{1,2,3}/failover.json isolatedAtMsSinceMainStart",
    )
    elapsed = []
    for d in drills:
        steps = d["failover"]["steps"]
        elapsed.append(
            round(
                steps[-1]["startMsSinceMainStart"]
                + steps[-1]["tookMs"]
                - steps[0]["startMsSinceMainStart"],
                1,
            )
        )
    add(
        r"全程 #[–—]#ms",
        bounds(elapsed),
        "*-drill-run{1,2,3}/failover.json steps[last].end - steps[first].start",
    )
    add(
        r"隔离前 #[–—]#ms",
        bounds(
            [
                abs(v)
                for d in drills
                for v in (
                    d["reconcile"].get("lostResponseEndMsRelativeToIsolation") or {}
                ).values()
                if v is not None
            ]
        ),
        refs.replace("toldSuccessButNotInDb", "lostResponseEndMsRelativeToIsolation"),
    )
    loads = [read(m + "-" + c) for m in MODES for c in ("low-c50", "c200", "c500")]
    loadref = "{broker-confirm,redis-stream}-{low-c50,c200,c500}/summary.json "
    add(
        r"(?:三档分别是 |broker 确认方案是 )#、#、#",
        [round(d["main"]["qps"]) for d in loads[:3]],
        loadref + "main.qps (broker-confirm)",
    )
    add(
        r"对照组是 #、#、#",
        [round(d["main"]["qps"]) for d in loads[3:]],
        loadref + "main.qps (redis-stream)",
    )
    add(
        r"CPU 平均都在 #%\s*(?:到|–)\s*#%",
        bounds([round(d["cpu"]["hostCpuLoadAvg"] * 100) for d in loads]),
        loadref + "cpu.hostCpuLoadAvg",
    )
    add(
        r"截止后 #\s*(?:到|–)\s*# 秒",
        bounds(
            [
                round(d["afterClose"]["readyRedisMsAfterClosesAt"] / 1000, 1)
                for d in loads
            ]
        ),
        loadref + "afterClose.readyRedisMsAfterClosesAt",
    )
    add(
        r"最后一个响应(?:只有 | )#[–—]#ms",
        bounds(
            [d["afterClose"]["dbFinalReachedLocalMsAfterLastResponse"] for d in loads]
        ),
        loadref + "afterClose.dbFinalReachedLocalMsAfterLastResponse",
    )
    add(
        r"共 # 万次登记",
        [sum(d["main"]["requests"] for d in loads) / 10000],
        loadref + "sum(main.requests) / 10000",
    )
    diffs = [
        delta(read("broker-confirm-" + s)["main"], read("redis-stream-" + s)["main"])
        for s in ("c200", "drill-run1", "drill-run2", "drill-run3")
    ]
    ref = "{broker-confirm,redis-stream}-{c200,drill-run1,drill-run2,drill-run3}/summary.json main.qps,main.latencyMs.p99"
    add(r"吞吐(?:比对照组)?低 #%\s*(?:到|–)\s*#%", bounds([d[0] for d in diffs]), ref)
    add(r"P99 多 #\s*(?:到|–)\s*#\s*(?:ms|毫秒)", bounds([d[1] for d in diffs]), ref)
    for i, c in enumerate((50, 200, 500)):
        diff = delta(loads[i]["main"], loads[3 + i]["main"])
        add(
            f"并发 {c} 时吞吐低 #%[、，]P99 多 #ms",
            diff,
            loadref + f"paired concurrency={c}",
        )
    sku = ["broker-confirm-drill-skuswitch-after" + str(i) for i in (1, 2, 3)]
    add(
        r"分别有 #、#、# 人拿到 202",
        [read(n)["main"]["http202"] for n in sku],
        "broker-confirm-drill-skuswitch-after{1,2,3}/summary.json main.http202",
    )
    delays = [
        round(
            read(n, "windows.json")["allToldSuccessAtMs"] / 1000
            - read(n)["main"]["seconds"],
            1,
        )
        for n in sku
    ]
    ref = "broker-confirm-drill-skuswitch-after{1,2,3}/windows.json allToldSuccessAtMs / 1000 - summary.json main.seconds"
    add(r"主轮结束后 #、#、# 秒", delays, ref)
    add(r"主轮结束晚了 # 到 # 秒", bounds(delays), ref)
    add(
        r"丢了位的 # 人换款式",
        [
            read("broker-confirm-drill-skuswitch-before1")["failover"][
                "lostOnFailover"
            ]["bitsOnOldMasterNotOnNewMaster"]
        ],
        "broker-confirm-drill-skuswitch-before1/summary.json failover.lostOnFailover",
    )
    add(
        r"(?:是 |从 )# QPS(?:，另一次只有 | 跑到 )# QPS",
        [
            round(read(n)["main"]["qps"])
            for n in ("broker-confirm-ab-before-c200", "broker-confirm-ab2-before-c200")
        ],
        "broker-confirm-{ab,ab2}-before-c200/summary.json main.qps",
    )
    for key, pattern in [
        ("queue-capacity", r"(?:最多排队 |个线程都在忙，)# 个"),
        ("threads", r"(?:默认 |交给一个 |交给 )# 个线程"),
        ("batch-size", r"(?:每批|一批|批)最多 # 条"),
        ("settle-after-close", r"(?:过 |就是 |再过 )# 秒(?:的)?静置期"),
    ]:
        cfg = (ROOT / "src/main/resources/application.yml").read_text()
        add(
            pattern,
            [int(re.search(r"^\s*" + key + r": (\d+)", cfg, re.M)[1])],
            "src/main/resources/application.yml " + key,
        )
    add(
        r"除以 # 是 # 字节，约 #MB",
        [8, 10_000_000 / 8, round(10_000_000 / 8 / 1024**2, 1)],
        "notes: bitmap 10^7 bits, binary MB",
    )
    for mode, desc in [
        ("redis-stream", "对照组新主上少了"),
        ("broker-confirm", "新主上(?:同样|也)少了"),
    ]:
        counts = [tables["drill", mode, i][0][2] for i in (1, 2, 3)]
        add(
            desc + r" #\s*(?:–|到)\s*# 个去重位",
            bounds(counts),
            mode
            + "-drill-run{1,2,3}/summary.json failover.lostOnFailover.bitsOnOldMasterNotOnNewMaster",
        )
    add(
        r"(?:切主那一刻是 |没投递的是 )# 条",
        [streams[1][3]],
        tables["drill", "redis-stream", 2][1],
    )
    add(
        r"(?:新主上同样少了 )# 个去重位，丢的人是 #",
        [
            tables["drill", "broker-confirm", 2][0][2],
            tables["drill", "broker-confirm", 2][0][-1],
        ],
        tables["drill", "broker-confirm", 2][1],
    )
    loadsref = loadref + "users,concurrency,afterClose,reconcile"
    add(
        r"(?:每轮|里|最终都|都)正好(?:是)? # 行",
        [loads[0]["reconcile"]["dbRows"]],
        loadsref,
    )
    add(r"(?:压测的 |压测 )# 轮", [len(loads)], loadsref)
    add(r"(?:并发从 )# 加到 #", bounds([d["concurrency"] for d in loads]), loadsref)
    drillref = "*-drill-run{1,2,3}/summary.json users,concurrency,failover,reconcile"
    add(
        r"(?:主轮第 |第 )# 秒切主",
        [drills[0]["failover"]["failoverAtSecond"]],
        drillref,
    )
    add(r"各做 # 次", [len(streams)], drillref)
    add(r"(?:各 |两种模式各做 )# 次", [len(streams)], drillref)
    add(
        r"(?:并发 |并发数 )#(?=[、，） ](?:复制|主轮|的四组|四组|给 Redis|，|确认主从))",
        [drills[0]["concurrency"]],
        drillref,
    )
    add(
        r"(?<!预热 )# 万(?:个不同用户|人登记|人、并发|人，并发|行，和)",
        [loads[0]["users"] / 10000],
        loadsref,
    )
    add(
        r"(?:确认方案 |优化后 |本方案 |这个做法 )# 次都是 #",
        [
            len(streams),
            max(tables["drill", "broker-confirm", i][0][-1] for i in (1, 2, 3)),
        ],
        drillref,
    )
    add(r"(?:分别有 )#、#、# 人拿到「登记成功」", misses, refs)
    add(
        r"低 #%[、，]多 #ms",
        [*diffs[0]],
        "{broker-confirm,redis-stream}-c200/summary.json main",
    )
    add(
        r"低 #%、#%、#%，多 #、#、#ms",
        [x[0] for x in diffs[1:]] + [x[1] for x in diffs[1:]],
        "*-drill-run{1,2,3}/summary.json paired main",
    )
    before = "broker-confirm-drill-skuswitch-before1"
    add(
        r"(?:修复前 |模式之前，|模式之前 )# (?:人|个丢了位)",
        [read(before)["reconcile"]["toldSkuDiffersFromDb"]],
        before + "/summary.json reconcile.toldSkuDiffersFromDb",
    )
    run1 = "broker-confirm-drill-skuswitch-run1"
    d = read(run1)
    add(
        r"换款式在隔离后 #ms 开始，# 个换款式的人全部是 #",
        [
            d["failover"]["skuSwitch"]["startMsSinceMasterIsolated"],
            d["failover"]["skuSwitch"]["byStatus"]["409:REGISTRATION_SKU_LOCKED"],
            409,
        ],
        run1 + "/summary.json failover.skuSwitch",
    )
    leak = (RESULTS / "leak-check/result.txt").read_text()
    for pattern, src in [
        (r"复制链路加 #ms 延迟", r"复制延迟 (\d+)ms"),
        (r"标记以后 #ms 内 kill", r"标记后 (\d+)ms 内 kill"),
        (r"标记以后 #ms 内禁用", r"标记后 (\d+)ms 内禁用"),
        (r"# 秒后从节点上", r"(\d+) 秒后从节点上"),
    ]:
        add(pattern, [int(re.search(src, leak)[1])], "leak-check/result.txt")
    cfg = (ROOT / "src/main/resources/application.yml").read_text()
    for key, pattern in [
        (
            "confirm-timeout",
            r"(?:确认超时 |截止加 |登记截止 \+ |那一刻起算 )# 秒(?=[，：」）]|内)",
        ),
        ("confirm-timeout", r"# 秒内没等到确认"),
        ("batch-max-wait", r"(?:凑一批最多等 |凑一批最多 |一个消费批次（最多 )# 秒"),
        ("db-retry-backoff", r"#ms 起(?:每次)?翻倍"),
        ("db-retry-max-backoff", r"(?:最长|最多) # 秒一次"),
        ("threads", r"(?:线程池的 |池的 )# 个线程"),
    ]:
        value = int(re.search(r"^\s*" + key + r": (\d+)", cfg, re.M)[1])
        add(pattern, [value], "src/main/resources/application.yml " + key)
    design = (ROOT / "docs/design.md").read_text()
    ds = "docs/design.md (recorded observation; no raw bench file)"
    b = re.search(r"同样 (\d+) 万人的 BitMap 是 ([\d,]+) 字节", design)
    add(r"BitMap (?:实测是|是) # 字节", [int(b[2].replace(",", ""))], ds)
    add(r"实测是 # 字节", [int(b[2].replace(",", ""))], ds)
    for label, pattern in [
        ("默认", r"默认配置下(?:统计|实测) #\s*(?:–|到)\s*# 秒"),
        ("collect_statistics_interval", r"下是 #–# 秒"),
    ]:
        line = next(
            x
            for x in design.splitlines()
            if x.startswith("|") and label in x and "–" in x and "秒" in x
        )
        limits = [float(x) for x in re.search(r"([\d.]+)–([\d.]+) 秒", line).groups()]
        add(pattern, limits, ds)
    return patterns


def inspect(text, patterns):
    for regex, values, ref in patterns:
        for m in regex.finditer(text):
            for j, (value, want) in enumerate(zip(m.groups(), values), 1):
                yield (
                    m.start(j),
                    dict(
                        ok=float(value.replace(",", "")) == want,
                        expected=want,
                        source=ref,
                    ),
                )
