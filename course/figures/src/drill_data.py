"""第 12 章切主演练回放组件的数据，从 bench/results 下的结果文件生成，不手抄数字。

用法（在仓库根目录）：
    python3 course/figures/src/drill_data.py

读两类结果：
- broker-confirm-drill-run1..3、redis-stream-drill-run1..3 的 summary.json（其中的 failover 一段和同目录的
  failover.json 是同一份，另外多了复制延迟的统计）；
- leak-check/result.txt：只 kill 主节点、只断开复制，两种做法下延迟里的复制数据还送不送得到从节点。
把组件用到的字段写进 course/widgets/12-failover-drill.html 里 /* drill-data:start */ 和 /* drill-data:end */ 之间。
写之前和 bench/REPORT.md 第 4 节逐个核对：4.3 节的表逐格比，4.1、4.2、4.4 节正文里的数比范围，对不上就报错。
不写日期、不写机器上的路径。
"""
import json
import pathlib
import re

ROOT = pathlib.Path(__file__).resolve().parents[3]
RESULTS = ROOT / "bench" / "results"
REPORT = ROOT / "bench" / "REPORT.md"
WIDGET = ROOT / "course" / "widgets" / "12-failover-drill.html"
START, END = "/* drill-data:start */", "/* drill-data:end */"

MODES = (("broker-confirm", "bc", "BROKER_CONFIRM"), ("redis-stream", "rs", "REDIS_STREAM"))
# failover.json 里切主的 7 步，按顺序。组件里用自己的短名字，这里核对顺序没变
STEPS = (
    "禁用 redis-app（应用连不上主节点）",
    "禁用 redis-replication（复制链路断开）",
    "直连旧主拍快照",
    "docker kill fairdrop-redis-master-1",
    "从节点 REPLICAOF NO ONE",
    "新主拍快照",
    "redis-app 改指向 redis-replica:6379 并启用",
)


def report_section(title_prefix):
    text = REPORT.read_text(encoding="utf-8")
    a = text.index("\n### " + title_prefix)
    b = text.index("\n##", a + 1)
    return text[a:b]


def report_table():
    """REPORT 4.3 节的表：(模式, 第几次) -> 各列。预演那一行不要。"""
    rows = {}
    for line in report_section("4.3").splitlines():
        cells = [c.strip().replace("**", "") for c in line.strip().strip("|").split("|")]
        if len(cells) != 12 or cells[0] not in ("BROKER_CONFIRM", "REDIS_STREAM") or not cells[1].isdigit():
            continue
        und, pend = (int(x) for x in cells[6].split("/"))
        rows[(cells[0], int(cells[1]))] = {
            "isolatedAt": int(cells[2]), "lagP50": int(cells[3].removesuffix("ms")), "lostBits": int(cells[5]),
            "streamUndelivered": und, "streamPending": pend, "told": int(cells[7]), "dbRows": int(cells[8]),
            "lost": int(cells[9]), "readyMs": int(cells[10].removesuffix("ms")), "qps": int(cells[11]),
        }
    assert len(rows) == 6, rows.keys()
    return rows


def one(mode, i, table, upper):
    d_ = RESULTS / f"{mode}-drill-run{i}"
    s = json.loads((d_ / "summary.json").read_text(encoding="utf-8"))
    f, r = s["failover"], s["reconcile"]
    # 组件里写的来源是 summary.json 和 failover.json：两份的 failover 一段要一致（summary 多一项复制延迟统计）
    fo = json.loads((d_ / "failover.json").read_text(encoding="utf-8"))
    assert {k: v for k, v in f.items() if k != "replicationLagBeforeFailoverMs"} == fo, (mode, i)
    assert s["users"] == 100000 and s["concurrency"] == 200, (mode, i)
    steps = f["steps"]
    assert tuple(x["step"] for x in steps) == STEPS, (mode, i)
    d = {
        "lagP50": f["replicationLagBeforeFailoverMs"]["p50"],
        "isolatedAt": f["isolatedAtMsSinceMainStart"],
        "oldBits": f["oldMasterAtIsolation"]["bitcount"],
        "newBits": f["newMasterAfterPromotion"]["bitcount"],
        "lostBits": f["lostOnFailover"]["bitsOnOldMasterNotOnNewMaster"],
        "streamUndelivered": f["oldMasterAtIsolation"]["streamGroup.lag"],
        "streamPending": f["oldMasterAtIsolation"]["streamGroup.pending"],
        "steps": [[x["startMsSinceMainStart"], x["tookMs"]] for x in steps],
        "switchMs": round(steps[-1]["startMsSinceMainStart"] + steps[-1]["tookMs"] - steps[0]["startMsSinceMainStart"], 1),
        "told": r["usersToldSuccess"], "dbRows": r["dbRows"], "lost": r["toldSuccessButNotInDb"],
        "lostAt": r.get("lostResponseEndMsRelativeToIsolation"),
        "readyMs": s["afterClose"]["readyRedisMsAfterClosesAt"],
    }
    # REPORT 4.3 节的表逐格核对
    want = table[(upper, i)]
    for k in ("isolatedAt", "lagP50", "lostBits", "streamUndelivered", "streamPending", "told", "dbRows", "lost", "readyMs"):
        assert d[k] == want[k], (mode, i, k, d[k], want[k])
    assert round(s["main"]["qps"]) == want["qps"], (mode, i, s["main"]["qps"], want["qps"])
    # 组件里自己算的几个关系
    assert d["oldBits"] - d["newBits"] == d["lostBits"], (mode, i)
    assert d["told"] - d["lost"] == d["dbRows"] and r["inDbButNeverToldSuccess"] == 0, (mode, i)
    assert s["main"]["http202"] == 0 and s["main"]["errors"] == 0, (mode, i)
    return d


def leak():
    """leak-check/result.txt 的两行，和 REPORT 4.1 节的正文核对。"""
    text = (RESULTS / "leak-check" / "result.txt").read_text(encoding="utf-8")
    latency = int(re.search(r"复制延迟 (\d+)ms", text).group(1))
    a = re.search(r"^A\. 写标记后 (\d+)ms 内 kill 主节点，(\d+) 秒后从节点上 bench:leak = '([^']*)'，(送到了|没送到)", text, re.M)
    b = re.search(r"^B\. 写标记后 (\d+)ms 内禁用 redis-replication，(\d+) 秒后从节点上 bench:leak = '([^']*)'，(送到了|没送到)", text, re.M)
    assert a and b, text
    # A 写的标记以 leak-a- 开头，B 写的以 leak-b- 开头；B 那一行读到的是 A 留下的旧标记，所以算没送到
    assert a.group(3).startswith("leak-a-") and a.group(4) == "送到了"
    assert not b.group(3).startswith("leak-b-") and b.group(4) == "没送到"
    d = {"latencyMs": latency, "killWithinMs": int(a.group(1)), "cutWithinMs": int(b.group(1)), "waitS": int(a.group(2))}
    assert int(b.group(2)) == d["waitS"]
    sec = report_section("4.1")
    assert f"复制链路加 {latency}ms 延迟" in sec, sec
    assert f"写一个标记后 {d['killWithinMs']}ms 内 kill 主节点，{d['waitS']} 秒后从节点上**有**这个标记" in sec, sec
    assert f"写标记后 {d['cutWithinMs']}ms 内禁用复制代理，{d['waitS']} 秒后从节点上**没有**这个标记" in sec, sec
    return d


def main():
    table = report_table()
    runs = {}
    for i in (1, 2, 3):
        runs[i] = {key: one(mode, i, table, upper) for mode, key, upper in MODES}
        # 对照组丢的人数正好等于切主那一刻旧主 Stream 里还没投递的条数（REPORT 4.4）
        assert runs[i]["rs"]["lost"] == runs[i]["rs"]["streamUndelivered"], i
        assert runs[i]["bc"]["lost"] == 0 and runs[i]["bc"]["lostAt"] is None, i
    every = [runs[i][k] for i in runs for k in runs[i]]
    sec42 = report_section("4.2")
    iso = [x["isolatedAt"] for x in every]
    assert f"隔离发生在主轮第 {min(iso)}–{max(iso)}ms" in sec42, iso
    kill_at = [x["steps"][3][0] for x in every]
    kill_took = [x["steps"][3][1] for x in every]
    assert f"`docker kill` 在第 {round(min(kill_at))}–{round(max(kill_at))}ms 发出，用时 {min(kill_took)}–{max(kill_took)}ms" in sec42
    sw = [x["switchMs"] for x in every]
    assert f"全程 {min(sw)}–{max(sw)}ms" in sec42, sw
    lost_at = [runs[i]["rs"]["lostAt"] for i in runs]
    near, far = -max(x["max"] for x in lost_at), -min(x["min"] for x in lost_at)
    assert f"丢的人都是在隔离前 {near}–{far}ms 内拿到 200 的" in report_section("4.4"), lost_at

    data = json.dumps({"runs": runs, "leak": leak()}, ensure_ascii=False, separators=(",", ":"))
    html = WIDGET.read_text(encoding="utf-8")
    a, b = html.index(START) + len(START), html.index(END)
    WIDGET.write_text(html[:a] + "\nconst DATA = " + data + ";\n" + html[b:], encoding="utf-8")
    print("wrote", WIDGET.relative_to(ROOT), "隔离", min(iso), "-", max(iso), "全程", min(sw), "-", max(sw),
          "丢的人拿到 200 在隔离前", near, "-", far, "ms")


if __name__ == "__main__":
    main()
