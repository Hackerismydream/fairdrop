"""Compare scored outputs without loading prompts, transcripts, or model clients."""

import argparse
import json
from pathlib import Path


def read_run(folder, conclusion):
    score = json.loads((folder / "score.json").read_text())
    items = {}
    for line in (folder / "results.jsonl").read_text().splitlines():
        row = json.loads(line)
        item = row["itemId"]
        if item in items:
            raise ValueError("重复的 itemId " + item)
        items[item] = {"skipped": True} if row.get("skipped") else row[conclusion]
    return score, items


def metrics(data, prefix=""):
    values = {}
    for name, value in data.items():
        key = prefix + name
        if isinstance(value, dict):
            values.update(metrics(value, key + "."))
        elif isinstance(value, (int, float)) and not isinstance(value, bool):
            values[key] = value
        elif isinstance(value, list):
            values[key + ".count"] = len(value)
    return values


def cell(value):
    return json.dumps(value, ensure_ascii=False, sort_keys=True).replace("|", "\\|")


def compare(old, new, field="conclusion"):
    before, old_items = read_run(old, field)
    after, new_items = read_run(new, field)
    if (before["set"], before["split"]) != (after["set"], after["split"]):
        raise ValueError("评测套或分组不同")
    left, right = metrics(before), metrics(after)
    lines = [
        "# 评测结果比较",
        "",
        f"{before['runId']} → {after['runId']}",
        "",
        "| 指标 | 旧值 | 新值 | 差值 |",
        "|---|---:|---:|---:|",
    ]
    for key in sorted(left.keys() | right.keys()):
        delta = right[key] - left[key] if key in left and key in right else None
        lines.append(
            f"| {key} | {cell(left.get(key))} | {cell(right.get(key))} | {cell(delta)} |"
        )
    lines.extend(["", "## 结论变化", ""])
    changes = sorted(
        k
        for k in old_items.keys() | new_items.keys()
        if k not in old_items or k not in new_items or old_items[k] != new_items[k]
    )
    if changes:
        lines.extend(["| 条目 | 旧结论 | 新结论 |", "|---|---|---|"])
        for key in changes:
            lines.append(
                f"| {cell(key)} | {cell(old_items.get(key))} | {cell(new_items.get(key))} |"
            )
    else:
        lines.append("没有条目改变结论。")
    (new / "compare.md").write_text("\n".join(lines) + "\n")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("old", type=Path)
    parser.add_argument("new", type=Path)
    parser.add_argument("--conclusion-field", default="conclusion")
    args = parser.parse_args()
    compare(args.old, args.new, args.conclusion_field)
