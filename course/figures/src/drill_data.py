"""第 12 章切主演练回放组件的数据，从 bench/results 下六次演练的 summary.json 生成，不手抄数字。

用法（在仓库根目录）：
    python3 course/figures/src/drill_data.py

读 broker-confirm-drill-run1..3、redis-stream-drill-run1..3 的 summary.json（其中的 failover 一段和同目录的
failover.json 是同一份，另外多了复制延迟的统计），把用到的字段写进 course/widgets/12-failover-drill.html 里
/* drill-data:start */ 和 /* drill-data:end */ 之间。写之前和第 12 章 4.2 节表格里的数逐个核对，对不上就报错。
不写日期、不写机器上的路径。
"""
import json
import pathlib

ROOT = pathlib.Path(__file__).resolve().parents[3]
RESULTS = ROOT / "bench" / "results"
WIDGET = ROOT / "course" / "widgets" / "12-failover-drill.html"
START, END = "/* drill-data:start */", "/* drill-data:end */"

# 第 12 章 4.2 节的表：复制延迟实测 P50、新主上少的去重位、旧主 Stream 未投递 / 待确认、库里行数、收到 200 却不在名单里
CHAPTER = {
    ("broker-confirm", 1): (1034, 1548, 0, 0, 100000, 0),
    ("broker-confirm", 2): (1028, 1281, 0, 0, 100000, 0),
    ("broker-confirm", 3): (1013, 1657, 0, 0, 100000, 0),
    ("redis-stream", 1): (1033, 1619, 20, 128, 99980, 20),
    ("redis-stream", 2): (1036, 2001, 113, 218, 99887, 113),
    ("redis-stream", 3): (1010, 1933, 23, 384, 99977, 23),
}
# 4.5 节：主轮的 QPS / P99
QPS_P99 = {
    ("broker-confirm", 1): (1654, 410.1), ("broker-confirm", 2): (1616, 423.2), ("broker-confirm", 3): (1569, 449.0),
    ("redis-stream", 1): (1893, 367.8), ("redis-stream", 2): (1919, 376.2), ("redis-stream", 3): (1863, 398.4),
}


def one(mode, i):
    s = json.loads((RESULTS / f"{mode}-drill-run{i}" / "summary.json").read_text(encoding="utf-8"))
    f, r, m = s["failover"], s["reconcile"], s["main"]
    # 组件里写的来源是 summary.json 和 failover.json：两份的 failover 一段要一致（summary 多一项复制延迟统计）
    fo = json.loads((RESULTS / f"{mode}-drill-run{i}" / "failover.json").read_text(encoding="utf-8"))
    assert {k: v for k, v in f.items() if k != "replicationLagBeforeFailoverMs"} == fo, (mode, i)
    assert s["users"] == 100000 and s["concurrency"] == 200, (mode, i)
    steps = f["steps"]
    d = {
        "qps": m["qps"], "p99": m["latencyMs"]["p99"], "http200": m["http200"], "http202": m["http202"], "errors": m["errors"],
        "lagP50": f["replicationLagBeforeFailoverMs"]["p50"],
        "isolatedAt": f["isolatedAtMsSinceMainStart"],
        "oldBits": f["oldMasterAtIsolation"]["bitcount"], "newBits": f["newMasterAfterPromotion"]["bitcount"],
        "lostBits": f["lostOnFailover"]["bitsOnOldMasterNotOnNewMaster"],
        "streamUndelivered": f["oldMasterAtIsolation"]["streamGroup.lag"],
        "streamPending": f["oldMasterAtIsolation"]["streamGroup.pending"],
        "steps": [[x["startMsSinceMainStart"], x["tookMs"]] for x in steps],
        "switchMs": round(steps[-1]["startMsSinceMainStart"] + steps[-1]["tookMs"] - steps[0]["startMsSinceMainStart"], 1),
        "told": r["usersToldSuccess"], "dbRows": r["dbRows"], "lost": r["toldSuccessButNotInDb"],
        "lostAt": r.get("lostResponseEndMsRelativeToIsolation"),
        "readyMs": s["afterClose"]["readyRedisMsAfterClosesAt"],
    }
    want = CHAPTER[(mode, i)]
    got = (d["lagP50"], d["lostBits"], d["streamUndelivered"], d["streamPending"], d["dbRows"], d["lost"])
    assert got == want, (mode, i, got, want)
    assert (round(d["qps"]), d["p99"]) == QPS_P99[(mode, i)], (mode, i, d["qps"], d["p99"])
    assert d["told"] == 100000 and d["http202"] == 0 and d["errors"] == 0, (mode, i)
    return d, [x["step"] for x in steps]


def main():
    runs, labels = {}, None
    for i in (1, 2, 3):
        runs[i] = {}
        for mode, key in (("broker-confirm", "bc"), ("redis-stream", "rs")):
            d, names = one(mode, i)
            labels = labels or names
            assert names == labels, (mode, i, names)
            runs[i][key] = d
        # 对照组丢的人数正好等于切主那一刻旧主 Stream 里还没投递的条数（4.2 节）
        assert runs[i]["rs"]["lost"] == runs[i]["rs"]["streamUndelivered"], i
    iso = [runs[i][k]["isolatedAt"] for i in runs for k in runs[i]]
    sw = [runs[i][k]["switchMs"] for i in runs for k in runs[i]]
    assert (min(iso), max(iso)) == (20016, 20059), iso  # 4.2 节：隔离发生在主轮第 20016–20059ms
    assert (min(sw), max(sw)) == (235.1, 326.4), sw  # 4.2 节：全程 235.1–326.4ms
    lost_at = [runs[i]["rs"]["lostAt"] for i in runs]
    assert min(x["min"] for x in lost_at) == -60 and max(x["max"] for x in lost_at) == -8, lost_at  # 隔离前 8–60ms

    data = json.dumps({"steps": labels, "runs": runs}, ensure_ascii=False, separators=(",", ":"))
    html = WIDGET.read_text(encoding="utf-8")
    a, b = html.index(START) + len(START), html.index(END)
    WIDGET.write_text(html[:a] + "\nconst DATA = " + data + ";\n" + html[b:], encoding="utf-8")
    print("wrote", WIDGET.relative_to(ROOT), "隔离", min(iso), "-", max(iso), "全程", min(sw), "-", max(sw))


if __name__ == "__main__":
    main()
