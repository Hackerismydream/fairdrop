"""Merge the latest human verdict for each post into the local tuning set."""

import argparse
import json
import os
from pathlib import Path
import tempfile

ROOT = Path(__file__).resolve().parent


def merge(export, target):
    reviews = {}
    for p in [target, export]:
        if p == target and not p.exists():
            continue
        for line in p.read_text().splitlines():
            item = json.loads(line)
            if (
                item["split"] != "human"
                or not item["source"].startswith("human:")
                or item["label"] not in ("NORMAL", "SCALPER")
            ):
                raise ValueError("只接受人工导出的判定")
            key = item["id"]
            rev = int(item["source"].split(":")[1])
            if key not in reviews or reviews[key][0] < rev:
                reviews[key] = (rev, item)
    staged = tempfile.NamedTemporaryFile(
        dir=target.parent, prefix=".human-import-", suffix=".tmp",
        mode="w", encoding="utf-8", delete=False,
    )
    try:
        with staged:
            for _, item in sorted(reviews.values()):
                staged.write(json.dumps(item, ensure_ascii=False) + "\n")
        os.replace(staged.name, target)
    finally:
        Path(staged.name).unlink(missing_ok=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("export", type=Path)
    args = parser.parse_args()
    merge(args.export, ROOT / "human.jsonl")
