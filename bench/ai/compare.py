"""Compare completed evaluations that share an item population."""

import argparse
import json
from pathlib import Path


def load(folder):
    score = json.loads((folder / "score.json").read_text())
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
        before.get(k) != after.get(k) for k in ("set", "split", "stub", "timeouts")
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
    for k, v in after.items():
        if type(v) in (int, float) and type(before.get(k)) in (int, float):
            lines.append(f"- {k}　{v - before[k]:+.5g}")
    lines.extend(["", "## 结论变化", ""])
    for key in a:
        for field in ("full", "ruleOnly", "verdict", "outcome", "decision", "answer"):
            left, right = a[key].get(field), b[key].get(field)
            if left != right:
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
