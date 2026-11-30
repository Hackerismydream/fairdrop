"""Score verdicts and extracted values against the archived announcement set."""

import argparse
from collections import defaultdict
from datetime import date, timedelta
from decimal import Decimal
import hashlib
import json
from pathlib import Path
import sys
import unicodedata

ROOT = Path(__file__).resolve().parent
sys.path.insert(0, str(ROOT.parent))
from eval_common import common_score, rows, write_json


def minute(text, today):
    if len(text) != 11:
        return text
    start, end = today - timedelta(days=30), today + timedelta(days=335)
    matches = []
    for year in range(start.year, end.year + 1):
        try:
            d = date.fromisoformat(f"{year}-{text[:5]}")
        except ValueError:
            continue
        if start <= d <= end:
            matches.append(f"{d}{text[5:]}")
    return matches[0] if len(matches) == 1 else text


def slots(extraction, today):
    fields = {}
    for field in (
        "registrationOpensAt",
        "registrationClosesAt",
        "drawAt",
        "paymentWindowMinutes",
        "perUserLimit",
    ):
        value = (extraction.get(field) or {}).get("value")
        fields[(field, "")] = (
            minute(value, today) if field.endswith("At") and value else value
        )
    seen = defaultdict(int)
    for sku in extraction.get("skus") or []:
        name = (sku.get("name") or {}).get("value") or ""
        key = "".join(
            c
            for c in unicodedata.normalize("NFKC", name).lower()
            if not c.isspace() and c not in "·•-_—~|()[]【】「」『』\"'“”‘’:,.。!?"
        )
        seen[key] += 1
        index = (key, seen[key])
        fields[("skuName", index)] = key
        fields[("skuQuantity", index)] = (sku.get("quantity") or {}).get("value")
        price = (sku.get("priceYuan") or {}).get("value")
        fields[("skuPrice", index)] = Decimal(price) if price is not None else None
    return fields


def score(meta, items, results):
    if {r["itemId"] for r in results} != {i["id"] for i in items} or len(items) != len(
        results
    ):
        raise ValueError("评测结果与条目不对应")
    report = common_score(meta, results)
    truth = {i["id"]: i for i in items}
    counts = defaultdict(list)
    accuracy = defaultdict(list)
    injected = defaultdict(list)
    for r in results:
        if r["skipped"]:
            continue
        item = truth[r["itemId"]]
        blocked = r["verdict"] != "CONSISTENT"
        bad = item["label"] == "INCONSISTENT"
        counts["bad" if bad else "good"].append(blocked)
        if bad:
            counts["strict"].append(r["verdict"] == "INCONSISTENT")
        counts["unknown"].append(r["verdict"] == "UNDETERMINED")
        for field in {f["field"] for f in item["injected"]}:
            injected[field].append(blocked)
        today = date.fromisoformat(item["today"])
        expected = slots(item["truth"], today)
        actual = slots(r["extraction"], today) if r.get("extraction") else {}
        for key in expected.keys() | actual.keys():
            accuracy[key[0]].append(
                key in expected and key in actual and expected[key] == actual[key]
            )

    def rate(values):
        return sum(values) / len(values) if values else None

    report.update(
        measuredWithModel=report["valid"] and not meta["stub"],
        consistent=len(counts["good"]),
        inconsistent=len(counts["bad"]),
        interceptRate=rate(counts["bad"]),
        interceptRateStrict=rate(counts["strict"]),
        falseBlockRate=rate(counts["good"]),
        undeterminedRate=rate(counts["unknown"]),
        byInjection={k: rate(v) for k, v in injected.items()},
        extractionAccuracy={k: rate(v) for k, v in accuracy.items()},
    )
    return report


def verified_items(root, split, expected_sha):
    if split not in ("dev", "frozen") or not expected_sha:
        raise ValueError("缺少标注来源 split 或 datasetSha256")
    raw = (root / (split + ".jsonl")).read_bytes()
    if hashlib.sha256(raw).hexdigest() != expected_sha:
        raise ValueError("实际标注文件与记录的 datasetSha256 不符")
    return [json.loads(line) for line in raw.splitlines()]


def rescore(folder, root=ROOT):
    meta = json.loads((folder / "metadata.json").read_text())
    if meta.get("set") != "announcements":
        raise ValueError("缺少公告评测来源")
    items = verified_items(root, meta.get("split"), meta.get("datasetSha256"))
    report = score(meta, items, rows(folder / "results.jsonl"))
    write_json(folder / "score.json", report)
    return report


if __name__ == "__main__":
    p = argparse.ArgumentParser()
    p.add_argument("folder", type=Path)
    try:
        report = rescore(p.parse_args().folder)
    except (OSError, KeyError, ValueError) as error:
        sys.exit(f"重算失败，成绩已保留：{error}")
    sys.exit(0 if report["valid"] else 1)
