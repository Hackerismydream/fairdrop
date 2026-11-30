#!/usr/bin/env python3
"""从公示文件复算 FairDrop v1；目录模式只读本地文件。"""

import argparse
import hashlib
import hmac
import json
import re
import sys
from datetime import datetime, timedelta, timezone
from pathlib import Path
from urllib.error import URLError
from urllib.request import urlopen


def require(condition, message):
    if not condition:
        raise ValueError(message)


def sha(data):
    return hashlib.sha256(data).hexdigest()


def canonical(value):
    return json.dumps(value, ensure_ascii=False, separators=(",", ":"), sort_keys=True).encode()


def millis(text):
    dt = datetime.fromisoformat(text)
    require(dt.utcoffset() == timedelta(hours=8), f"时区不符 {text}")
    epoch = datetime(1970, 1, 1, tzinfo=timezone.utc)
    return (dt - epoch) // timedelta(milliseconds=1)


def round_after(ms, chain):
    period = chain["period"] * 1000
    require(period > 0, "轮次周期无效")
    return 1 + max(0, -((chain["genesis"] * 1000 - ms) // period))


def rows(data, cols, name):
    if data:
        require(data.endswith(b"\n") and b"\r" not in data, f"{name} 换行不符")
    for i, line in enumerate(data.decode().splitlines(), 1):
        fields = line.split(",")
        require(len(fields) == cols, f"{name} 第 {i} 行列数不符")
        yield fields


def rank(drop_id, seed, entries, quotas):
    by_bucket = {}
    key = bytes.fromhex(seed)
    for ref, bucket, seats in entries:
        require(bucket in quotas and seats == "1", f"名单 {ref} 的桶或 seats 无效")
        score = hmac.new(key, f"{drop_id}:{ref}".encode(), "sha256").hexdigest()
        by_bucket.setdefault(bucket, []).append((score, ref))
    for bucket in sorted(by_bucket):
        for pos, (score, ref) in enumerate(sorted(by_bucket[bucket]), 1):
            yield [bucket, str(pos), ref, score, "true" if pos <= quotas[bucket] else "false"]


def verify_log(lines, skin, c):
    prev = "0" * 64
    target = sha(canonical(c))
    found = False
    for seq, line in enumerate(lines, 1):
        require(line["seq"] == seq and line["skin"] == skin and line["prevHash"] == prev,
                f"日志第 {seq} 行断链")
        content = "\n".join(map(str, (prev, skin, seq, line["dropId"], line["roundNo"],
                                      line["drawJsonSha256"], line["createdAt"])))
        prev = sha(content.encode())
        require(prev == line["entryHash"], f"日志第 {seq} 行哈希不符")
        if (line["dropId"], line["roundNo"]) == (c["dropId"], c["roundNo"]):
            require(not found and line["drawJsonSha256"] == target and line["createdAt"] == c["committedAt"],
                    f"日志第 {seq} 行与本场承诺不符")
            found = True
    require(found, "日志没有本场承诺")


def verify(doc, files, log=None, drop_id=None):
    require(doc["status"] == "PUBLISHED", "结果尚未公布")
    c = doc["commitment"]
    require(c["algorithmVersion"] == "v1", "未知算法版本")
    raw = doc["configSnapshot"].encode()
    cfg = json.loads(raw)
    require(cfg["schemaVersion"] == 1, "快照版本不符")
    require(sha(raw) == doc["configHash"] == c["configHash"], "配置哈希不符")
    require(cfg["dropId"] == c["dropId"] and (drop_id is None or drop_id == c["dropId"]), "发售编号不符")
    chain = cfg["beacon"]["chain"]
    original = round_after(millis(cfg["drawAt"]), chain)
    require(original == cfg["beacon"]["round"] == c["originalRound"], "发布轮次不符")
    rtime = (chain["genesis"] + (original - 1) * chain["period"]) * 1000
    lead = cfg["commitLeadMillis"]
    require(lead > 0 and rtime - lead == millis(doc["freezeAt"]), "承诺提前量不符")
    committed = millis(c["committedAt"])
    require(millis(cfg["closesAt"]) <= millis(c["frozenAt"]) <= committed, "冻结或承诺时间不符")
    actual = max(original, round_after(committed + lead, chain))
    require(c["beaconRound"] == actual and c["lateCommit"] is (actual > original), "实际轮次或迟到标志不符")
    require(millis(doc["seededAt"]) >= (chain["genesis"] + (actual-1)*chain["period"])*1000,
            "取得种子早于该轮产生时间")
    require(millis(doc["seededAt"]) <= millis(doc["drawnAt"]) <= millis(doc["publishedAt"]), "公布时间顺序不符")
    seed = doc["seed"]
    require(seed == doc["randomness"] and re.fullmatch("[0-9a-f]{64}", seed), "种子与随机数不符")

    entries_data, exclusions_data, results_data = files
    require(sha(entries_data) == c["listHash"], "entries.csv 哈希不符")
    require(sha(exclusions_data) == c["exclusionHash"], "exclusions.csv 哈希不符")
    entries = list(rows(entries_data, 3, "entries.csv"))
    exclusions = list(rows(exclusions_data, 2, "exclusions.csv"))
    require(len(entries) == c["entryCount"] and len(exclusions) == c["excludedCount"], "承诺人数不符")
    refs = set()
    for roster in (entries, exclusions):
        previous = ""
        for ref, *_ in roster:
            require(re.fullmatch("[0-9a-f]{16}", ref) and ref > previous and ref not in refs,
                    f"匿名编号无效、重复或乱序 {ref}")
            refs.add(ref)
            previous = ref
    require(all(reason in {"MULTI_ACCOUNT", "RATE_ABUSE", "MANUAL", "SCALPER_LEAD"} for _, reason in exclusions), "剔除原因无效")

    quotas = {f"sku:{s['id']}": s["quota"] for s in cfg["skus"]}
    counts = dict.fromkeys(quotas, 0)
    results = iter(rows(results_data, 5, "results.csv"))
    for i, expected in enumerate(rank(c["dropId"], seed, entries, quotas), 1):
        got = next(results, None)
        require(got == expected, f"results.csv 第 {i} 行不符，前 {i-1} 行一致；期望 {expected}，读到 {got}")
        counts[expected[0]] += expected[4] == "true"
    require(next(results, None) is None, f"results.csv 在 {len(entries)} 行之后多出记录")
    require(counts == doc["winnersByBucket"], "各桶中签人数不符")
    if log is not None:
        verify_log(log, cfg["skin"], c)
    return len(entries)


def fetch(url):
    with urlopen(url, timeout=30) as response:
        return response.read()


def online_log(base):
    after = 0
    while True:
        page = fetch(f"{base}/api/draws/log?after={after}").splitlines()
        if not page:
            return
        for raw in page:
            record = json.loads(raw)
            require(record["seq"] > after, "日志游标未推进")
            after = record["seq"]
            yield record


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("directory", type=Path, nargs="?")
    source.add_argument("--base-url")
    parser.add_argument("--drop", type=int)
    parser.add_argument("--log", action="store_true", help="同时验证日志链；目录模式读取 log.ndjson")
    args = parser.parse_args()
    names = ("entries.csv", "exclusions.csv", "results.csv")
    if args.base_url and not args.drop:
        parser.error("--base-url 需要 --drop")
    try:
        if args.directory:
            doc = json.loads((args.directory / "draw.json").read_bytes())
            files = [(args.directory / name).read_bytes() for name in names]
            log = (map(json.loads, (args.directory / "log.ndjson").read_bytes().splitlines())
                   if args.log else None)
        else:
            base = args.base_url.rstrip("/")
            url = f"{base}/api/drops/{args.drop}/draw"
            doc = json.loads(fetch(url))
            files = [fetch(f"{url}/{name}") for name in names]
            log = online_log(base) if args.log else None
        count = verify(doc, files, log, args.drop)
        if not args.log:
            print("没有核对公示日志，名单是否在取种子前承诺尚未核验。")
        print(f"{count} 行一致" + ("，承诺迟到，已核对顺延轮次" if doc["commitment"]["lateCommit"] else ""))
    except (ValueError, TypeError, KeyError, OSError, URLError) as e:
        print(f"复算失败：{e}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
