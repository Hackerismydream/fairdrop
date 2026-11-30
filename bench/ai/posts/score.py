"""Summarize paired post decisions. All rates exclude the same skipped items."""

from collections import Counter, defaultdict
import json
import math
from pathlib import Path
import sys


def rates(rows):
    result = {}
    for label, population in (("SCALPER", "scalper"), ("NORMAL", "normal")):
        group = [r for r in rows if r["label"] == label]
        result[population + "Items"] = len(group)
        for side in ("ruleOnly", "full"):
            suffix = side[0].upper() + side[1:]
            counts = Counter(r[side]["outcome"] for r in group)
            ratio = lambda n: n / len(group) if group else None
            result[("recall" if label == "SCALPER" else "falsePositive") + suffix] = (
                ratio(counts["REVIEW"] + counts["BLOCK"])
            )
            result[
                ("recallStrict" if label == "SCALPER" else "falseBlock") + suffix
            ] = ratio(counts["BLOCK"])
            result[population + "ReviewRate" + suffix] = ratio(counts["REVIEW"])
    return result


def score(records, meta):
    valid = [r for r in records if not r["skipped"]]
    score = dict(meta, **rates(valid))
    first = Counter(r["firstSendStatus"] for r in records if r["firstSendStatus"])
    skipped = [r for r in records if r["skipped"]]
    costs = sum(r["costMicroYuan"] for r in records) / 1e6
    latencies = sorted(r["latencyMs"] for r in valid if r["latencyMs"] is not None)
    n = len(records)
    reused = sum(r["reusedCalls"] for r in records)
    score.update(
        items=n,
        skipped=[r["itemId"] for r in skipped],
        reusedCalls=reused,
        valid=not skipped and reused == 0,
        firstSendStatus=dict(first),
        firstSendTimeoutRate=first["TIMEOUT"] / n,
        skippedRate=len(skipped) / n,
        skippedByStatus=dict(Counter(r["gatewayStatus"] for r in skipped)),
        notSentMaxCalls=sum(r["firstSendStatus"] is None for r in skipped),
        modelParseFailed=sum(r["gatewayStatus"] == "PARSE_FAILED" for r in records),
        meanCostYuan=costs / n,
        costPer1000Yuan=1000 * costs / n,
    )
    for q in (50, 95):
        score[f"latencyP{q}Ms"] = (
            latencies[math.ceil(len(latencies) * q / 100) - 1] if latencies else None
        )
    for a, b in (("full", "ruleOnly"), ("ruleOnly", "full")):
        key = "caughtBy" + a[0].upper() + a[1:] + "MissedBy" + b[0].upper() + b[1:]
        score[key] = sum(
            r["label"] == "SCALPER"
            and r[a]["outcome"] != "PASS"
            and r[b]["outcome"] == "PASS"
            for r in valid
        )
    for field in ("byTag", "byTemplate"):
        groups = defaultdict(list)
        for r in valid:
            for item in r["tags"] if field == "byTag" else [r["source"]]:
                groups[item].append(r)
        score[field] = {
            name: dict(items=len(group), **rates(group))
            for name, group in groups.items()
        }
    phone = {"items": 0, "restored": 0, "extra": 0}
    for r in valid:
        expected = {c["value"] for c in r["expectedContacts"] if c["type"] == "PHONE"}
        actual = {c["value"] for c in r["contacts"] if c["type"] == "PHONE"}
        phone["items"] += bool(expected)
        phone["restored"] += bool(expected) and expected <= actual
        phone["extra"] += bool(actual - expected)
    score["phoneRestore"] = phone
    return score


def save(folder, records, meta):
    result = score(records, meta)
    (folder / "score.json").write_text(
        json.dumps(result, ensure_ascii=False, indent=2) + "\n"
    )
    lines = [
        "# 帖子审核评测",
        "",
        "转人审在召回和误伤里都算。黄牛帖被拦下或转人审算识别出来，正常帖被拦下或转人审算误伤。a 是同一条审核链不调模型、走关键词降级。",
        "评测超时 10 秒、总期限 20 秒，生产是 3 秒、5 秒。",
        "",
    ]
    if meta["timeouts"]["profile"] == "prod":
        lines.append(
            "照生产超时运行。valid=false（照生产超时，预期）。"
            if not result["valid"]
            else "照生产超时运行。"
        )
    for k, v in result.items():
        if k not in ("byTag", "byTemplate"):
            lines.append(f"- {k}　{json.dumps(v, ensure_ascii=False)}")
    (folder / "report.md").write_text("\n".join(lines) + "\n")
    return result


if __name__ == "__main__":
    folder = Path(sys.argv[1])
    save(
        folder,
        [json.loads(l) for l in (folder / "results.jsonl").read_text().splitlines()],
        json.loads((folder / "metadata.json").read_text()),
    )
