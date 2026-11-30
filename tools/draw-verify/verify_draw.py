#!/usr/bin/env python3
"""从公示文件复算 FairDrop v1；目录模式只读本地文件。"""

import argparse
import hashlib
import hmac
import json
import re
import sys
from datetime import datetime, timedelta, timezone
from http.client import HTTPException
from pathlib import Path
from urllib.error import HTTPError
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


def verify_log(lines, skin, drop_id, archive):
    prev = "0" * 64
    local = {}
    for seq, line in enumerate(lines, 1):
        require(line["seq"] == seq and line["skin"] == skin and line["prevHash"] == prev,
                f"日志第 {seq} 行断链")
        content = "\n".join(map(str, (prev, skin, seq, line["dropId"], line["roundNo"],
                                      line["drawJsonSha256"], line["createdAt"])))
        prev = sha(content.encode())
        require(prev == line["entryHash"], f"日志第 {seq} 行哈希不符")
        old = next(archive, None)
        if old is not None:
            require(old["seq"] == seq and old["entryHash"] == prev, f"日志第 {seq} 行和存档不一致")
        if line["dropId"] == drop_id:
            number = line["roundNo"]
            require(number not in local, "本场日志行重复")
            local[number] = line
    require(next(archive, None) is None, "当前日志比存档短")
    return local


def check_line(lines, number, raw, at, name):
    require(number in lines, f"日志没有本场{name}")
    line = lines[number]
    require(line["drawJsonSha256"] == sha(raw) and line["createdAt"] == at, f"{name}日志哈希或时间不符")
    return line["seq"]


def announcement(doc, cfg, lines):
    section = doc.get("announcement")
    if section is None:
        require(lines is None or 0 not in lines, "日志里有公告锚定行，公示文件没有公告")
        return False
    raw = section["anchor"]
    a = json.loads(raw)
    require(a["type"] == "announcement" and a["anchorVersion"] == 1 and a["dropId"] == cfg["dropId"],
            "公告锚定对象不符")
    require(a["configHash"] == doc["configHash"], "公告配置哈希不符")
    require("\n" not in section["title"] and "\r" not in section["title"], "公告标题不能有换行")
    require(sha((section["title"] + "\n" + section["body"]).encode()) == a["bodySha256"], "公告正文和锚定的哈希不符")
    override = a["overrideSha256"]
    require((override is None) == ("overrideRecord" not in section), "放行记录缺失或多出")
    if override is None:
        require(a["verdict"] == "CONSISTENT", "公告未通过且无放行记录")
    else:
        require(a["verdict"] in ("UNDETERMINED", "INCONSISTENT"), "放行和公告结论不符")
        require(sha(section["overrideRecord"].encode()) == override, "放行记录和锚定的哈希不符")
        record = json.loads(section["overrideRecord"])
        require(record["checkId"] == a["checkId"], "放行记录校验编号不符")
        print("本场公告未通过模型校验，由人工确认。原因是" + record["reason"])
    if lines is not None:
        seq = check_line(lines, 0, raw.encode(), a["publishedAt"], "公告锚定行")
        require(1 not in lines or seq < lines[1]["seq"], "公告锚定行晚于承诺行")
    else:
        print("没有核对公示日志，公告是否在发布时锚定没有查")
    return True


def verify_cancelled(doc, c, produced, lines):
    require(not {"randomness", "seed", "signature", "seededAt", "drawnAt", "publishedAt", "winnersByBucket"}
            .intersection(doc), "已取消的抽签不该有随机数和结果")
    raw = doc["cancellation"]["record"]
    record = json.loads(raw)
    require(record["type"] == "cancel" and record["cancelVersion"] == 1
            and record["dropId"] == c["dropId"] and record["beaconRound"] == c["beaconRound"]
            and record["commitmentSha256"] == sha(canonical(c)), "取消记录与承诺不符")
    at = millis(record["cancelledAt"])
    require(at >= millis(c["committedAt"]), "取消记录早于承诺")
    require(at < produced, "取消记录未早于随机数产生")
    if lines is not None:
        seq = check_line(lines, -1, raw.encode(), record["cancelledAt"], "取消行")
        require(seq > lines[c["roundNo"]]["seq"], "取消行早于承诺行")
    else:
        print("没有核对公示日志，取消记录有没有写进日志没有查")
    print(f"取消记录上的时间比第 {c['beaconRound']} 轮随机数产生时间早 {(produced-at)/1000:g} 秒。记录的原因是{record['reason']}")


def verify(doc, files, log=None, drop_id=None, archive=()):
    status = doc["status"]
    raw = doc["configSnapshot"].encode()
    cfg = json.loads(raw)
    require(cfg["schemaVersion"] in (1, 2), "快照版本不符")
    if cfg["schemaVersion"] == 2:
        require(all(type(s.get("priceCents")) is int and 0 <= s["priceCents"] <= 10_000_000
                    for s in cfg["skus"]), "快照价格无效")
    require(sha(raw) == doc["configHash"], "配置哈希不符")
    require(drop_id is None or drop_id == cfg["dropId"], "发售编号不符")
    lines = None if log is None else verify_log(log, cfg["skin"], cfg["dropId"], iter(archive))
    if status != "CANCELLED":
        require(lines is None or -1 not in lines, "日志里有取消行，公示文件不是已取消")
    checked_announcement = announcement(doc, cfg, lines)
    if status not in ("PUBLISHED", "CANCELLED"):
        require(checked_announcement, "结果尚未公布")
        print("抽签结果还没公布，只核对了公告")
        return
    c = doc["commitment"]
    require(c["algorithmVersion"] == "v1", "未知算法版本")
    require(doc["configHash"] == c["configHash"], "配置哈希不符")
    require(cfg["dropId"] == c["dropId"], "发售编号不符")
    if lines is not None:
        check_line(lines, c["roundNo"], canonical(c), c["committedAt"], "承诺")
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
    entries_data, exclusions_data = files[:2]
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

    if status == "CANCELLED":
        verify_cancelled(doc, c, (chain["genesis"] + (actual - 1) * chain["period"]) * 1000, lines)
        return

    require(millis(doc["seededAt"]) >= (chain["genesis"] + (actual-1)*chain["period"])*1000,
            "取得种子早于该轮产生时间")
    require(millis(doc["seededAt"]) <= millis(doc["drawnAt"]) <= millis(doc["publishedAt"]), "公布时间顺序不符")
    seed = doc["seed"]
    require(seed == doc["randomness"] and re.fullmatch("[0-9a-f]{64}", seed), "种子与随机数不符")

    quotas = {f"sku:{s['id']}": s["quota"] for s in cfg["skus"]}
    counts = dict.fromkeys(quotas, 0)
    results = iter(rows(files[2], 5, "results.csv"))
    for i, expected in enumerate(rank(c["dropId"], seed, entries, quotas), 1):
        got = next(results, None)
        require(got == expected, f"results.csv 第 {i} 行不符，前 {i-1} 行一致；期望 {expected}，读到 {got}")
        counts[expected[0]] += expected[4] == "true"
    require(next(results, None) is None, f"results.csv 在 {len(entries)} 行之后多出记录")
    require(counts == doc["winnersByBucket"], "各桶中签人数不符")
    return len(entries)


def fetch(url, timeout=30):
    with urlopen(url, timeout=timeout) as response:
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


DRAND_URLS = ["https://api.drand.sh", "https://api2.drand.sh", "https://api3.drand.sh", "https://drand.cloudflare.com"]


class DrandUnavailable(Exception):
    pass


def check_drand(doc, urls):
    chain = json.loads(doc["configSnapshot"])["beacon"]["chain"]
    require(chain["source"] == "drand", "这场用的是本地固定信标，没有 drand 轮次可以核对")
    require("randomness" in doc, "尚无已公布的随机数可以核对")
    round_no = doc["commitment"]["beaconRound"]
    for url in urls:
        prefix = url.rstrip("/") + "/" + chain["chainHash"]
        try:
            info = json.loads(fetch(prefix + "/info", 10))
            require((info["hash"], info["genesis_time"], info["period"])
                    == (chain["chainHash"], chain["genesis"], chain["period"]), "drand 链参数不符")
            result = json.loads(fetch(f"{prefix}/public/{round_no}", 10))
        except (OSError, HTTPException):
            continue
        require(result["round"] == round_no and result["randomness"] == doc["randomness"]
                and result["signature"] == doc["signature"] and re.fullmatch("(?:[0-9a-fA-F]{2})+", result["signature"])
                and sha(bytes.fromhex(result["signature"])) == doc["randomness"], "drand 轮次、随机数或签名不符")
        print(f"drand 第 {round_no} 轮一致（{url}）")
        return
    raise DrandUnavailable("所有 drand 中继都取不到")


def remote_document(base, url, drop):
    try:
        return json.loads(fetch(url))
    except HTTPError as e:
        if e.code == 404:
            page = fetch(f"{base}/api/draws/log?dropId={drop}").splitlines()
            lines = map(json.loads, page)
            require(not any(line["dropId"] == drop and line["roundNo"] == 1 for line in lines),
                    "公示日志里有这场的承诺，公示文件却取不到")
        raise


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("directory", type=Path, nargs="?")
    source.add_argument("--base-url")
    parser.add_argument("--drop", type=int)
    parser.add_argument("--log", action="store_true", help="同时验证日志链；目录模式读取 log.ndjson")
    parser.add_argument("--log-archive", type=Path, help="与先前存下的完整日志前缀比对")
    parser.add_argument("--check-drand", action="store_true")
    parser.add_argument("--drand-url", action="append", help="drand 中继地址，可重复指定")
    args = parser.parse_args()
    if args.base_url and not args.drop:
        parser.error("--base-url 需要 --drop")
    if args.log_archive and not args.log:
        parser.error("--log-archive 需要 --log")
    try:
        if args.directory:
            def read(name):
                return (args.directory / name).read_bytes()
            doc = json.loads(read("draw.json"))
            log = map(json.loads, read("log.ndjson").splitlines()) if args.log else None
        else:
            base = args.base_url.rstrip("/")
            url = f"{base}/api/drops/{args.drop}/draw"
            doc = remote_document(base, url, args.drop)
            def read(name):
                return fetch(f"{url}/{name}")
            log = online_log(base) if args.log else None
        files = []
        if doc["status"] in ("PUBLISHED", "CANCELLED"):
            files = [read("entries.csv"), read("exclusions.csv")]
        if doc["status"] == "PUBLISHED":
            files.append(read("results.csv"))
        archive = map(json.loads, args.log_archive.read_bytes().splitlines()) if args.log_archive else ()
        count = verify(doc, files, log, args.drop, archive)
        if count is not None:
            if not args.log:
                print("没有核对公示日志，名单是否在取种子前承诺尚未核验。")
            print(f"{count} 行一致" + ("，承诺迟到，已核对顺延轮次" if doc["commitment"]["lateCommit"] else ""))
        if args.check_drand:
            check_drand(doc, args.drand_url or DRAND_URLS)
    except DrandUnavailable as e:
        print(e, file=sys.stderr)
        return 2
    except (ValueError, TypeError, KeyError, OSError, HTTPException) as e:
        print(f"复算失败：{e}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
