"""Compare evaluation metrics and scored decisions without publishing call details."""

import argparse
import json
from pathlib import Path


# The repository declares the comparable public fields for each result format.
COMPARISONS = json.loads(Path(__file__).with_name("comparison-fields.json").read_text())


def metrics(values, prefix=""):
    for name, value in values.items():
        path = f"{prefix}.{name}" if prefix else name
        if isinstance(value, dict):
            yield from metrics(value, path)
        elif type(value) in (int, float):
            yield path, value
        elif isinstance(value, list):
            yield path + ".count", len(value)


def load(folder):
    score = json.loads((folder / "score.json").read_text())
    if not score.get("datasetSha256"):
        raise ValueError("对比缺少标注来源 datasetSha256")
    splits = COMPARISONS.get(score["set"], {}).get("splits", ("dev", "frozen"))
    if (
        not score["valid"]
        or score["split"] not in splits
        or score.get("timeouts", {}).get("profile") == "prod"
    ):
        raise ValueError("对比需要评测超时下有效的开发集或冻结集结果")
    rows = {}
    for line in (folder / "results.jsonl").read_text().splitlines():
        row = json.loads(line)
        key = row["itemId"]
        if key in rows:
            raise ValueError("重复的 itemId")
        rows[key] = row
    return score, rows


def cell(value):
    return json.dumps(value, ensure_ascii=False, sort_keys=True).replace("|", "\\|")


def public_fields(value, keys):
    if isinstance(value, list):
        return [public_fields(v, keys) for v in value]
    if isinstance(value, dict):
        return {k: public_fields(v, keys) for k, v in value.items() if k in keys}
    return value


def compare(old, new, field="conclusion"):
    if field != "conclusion":
        raise ValueError("对比只接受打分结论")
    before, a = load(old)
    after, b = load(new)
    identity = (
        "set", "split", "stub", "timeouts", "datasetSha256",
        "rulesVersion", "rulesSha256", "seedSha256", "stubTimeoutRate",
    )
    if a.keys() != b.keys() or any(before.get(k) != after.get(k) for k in identity):
        raise ValueError("评测集或运行条件不一致")
    spec = COMPARISONS.get(before["set"])
    if spec is None:
        raise ValueError("未知评测套")
    labels = spec["labels"]
    decisions = spec["decisions"]
    redacted = spec.get("redacted", {})
    projections = spec.get("publicKeys", {})
    if any(a[key].get(k) != b[key].get(k) for key in a for k in labels):
        raise ValueError("条目标注不一致")

    lines = [
        "# 评测对比", "", f"{before['runId']} → {after['runId']}", "",
        "| 指标 | 旧值 | 新值 | 差值 |", "|---|---:|---:|---:|",
    ]
    left, right = dict(metrics(before)), dict(metrics(after))
    for key in sorted(left.keys() | right.keys()):
        delta = right[key] - left[key] if key in left and key in right else None
        lines.append(f"| {key} | {cell(left.get(key))} | {cell(right.get(key))} | {cell(delta)} |")
    lines.extend(["", "## 结论变化", ""])
    changes = []
    for key in sorted(a):
        for name in decisions:
            previous, current = a[key].get(name), b[key].get(name)
            if previous != current:
                if name in redacted:
                    changes.append(f"- {key} {redacted[name]}发生变化")
                    continue
                if name in projections:
                    previous = public_fields(previous, projections[name])
                    current = public_fields(current, projections[name])
                    if previous == current:
                        changes.append(f"- {key} {name} 的来源记录发生变化")
                        continue
                changes.append(f"- {key} {name}　{cell(previous)} → {cell(current)}")
    lines.extend(changes or ["没有条目改变结论。"])
    (new / "compare.md").write_text("\n".join(lines) + "\n")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("old", type=Path)
    parser.add_argument("new", type=Path)
    parser.add_argument("--conclusion-field", choices=["conclusion"], default="conclusion")
    args = parser.parse_args()
    compare(args.old, args.new, args.conclusion_field)
