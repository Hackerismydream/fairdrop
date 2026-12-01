"""Compare completed evaluations that share an item population."""

import argparse
import json
from pathlib import Path


# Common result metadata can change when the same prediction is made by another call.
CALL_FIELDS = {
    "itemId",
    "attempt",
    "callId",
    "gatewayStatus",
    "attempts",
    "latencyMs",
    "costMicroYuan",
    "reused",
    "reusedCalls",
    "promptVersion",
    "firstSendStatus",
    "skipped",
    "label",
    "tags",
    "source",
    "expectedContacts",
}


def numeric_metrics(values, prefix=""):
    for name, value in values.items():
        path = f"{prefix}.{name}" if prefix else name
        if isinstance(value, dict):
            yield from numeric_metrics(value, path)
        elif type(value) in (int, float):
            yield path, value


def load(folder):
    score = json.loads((folder / "score.json").read_text())
    if not score.get("datasetSha256"):
        raise ValueError("对比缺少标注来源 datasetSha256")
    if (
        not score["valid"]
        or score["split"] == "human"
        or score.get("timeouts", {}).get("profile") == "prod"
    ):
        raise ValueError("对比需要评测超时下有效的开发集或冻结集结果")
    rows = {
        r["itemId"]: r
        for r in map(json.loads, (folder / "results.jsonl").read_text().splitlines())
    }
    return score, rows


def compare(old, new):
    before, a = load(old)
    after, b = load(new)
    if a.keys() != b.keys() or any(
        a[key].get(field) != b[key].get(field)
        for key in a.keys() & b.keys() for field in ("label", "tags", "source", "expectedContacts")
    ) or any(
        before.get(k) != after.get(k) for k in ("set", "split", "stub", "timeouts", "datasetSha256")
    ):
        raise ValueError("评测集或运行条件不一致")
    lines = [
        "# 评测对比",
        "",
        f"{before['runId']} → {after['runId']}",
        "",
        "## 指标差值",
        "",
    ]
    baseline = dict(numeric_metrics(before))
    for key, value in numeric_metrics(after):
        if key in baseline and ("." not in key or value != baseline[key]):
            lines.append(f"- {key}　{value - baseline[key]:+.5g}")
    lines.extend(["", "## 结论变化", ""])
    for key in a:
        for field in sorted((a[key].keys() | b[key].keys()) - CALL_FIELDS):
            left, right = a[key].get(field), b[key].get(field)
            if left != right:
                if field == "contacts":
                    lines.append(f"- {key} 提取到的联系方式发生变化")
                    continue
                lines.append(
                    f"- {key} {field}　{json.dumps(left, ensure_ascii=False)} → {json.dumps(right, ensure_ascii=False)}"
                )
    (new / "compare.md").write_text("\n".join(lines) + "\n")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("old", type=Path)
    parser.add_argument("new", type=Path)
    args = parser.parse_args()
    compare(args.old, args.new)
