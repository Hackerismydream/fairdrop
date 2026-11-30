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
    with tempfile.NamedTemporaryFile(
        dir=target.parent, mode="w", encoding="utf-8", delete=False
    ) as out:
        for _, item in sorted(reviews.values()):
            out.write(json.dumps(item, ensure_ascii=False) + "\n")
    os.replace(out.name, target)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("export", type=Path)
    args = parser.parse_args()
    merge(args.export, ROOT / "human.jsonl")
