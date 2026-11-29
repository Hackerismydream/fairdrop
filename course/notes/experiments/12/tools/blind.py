"""Three independently seeded balanced samples; fixed control samples across versions."""

import argparse
import random
import re
import subprocess
from collections import Counter
from concurrent.futures import ThreadPoolExecutor

from common import CHAPTER, ROOT, Path, paragraphs, save
from model import PARAMS, PRIVATE, SYSTEM, call

PROMPT = (
    "逐段独立判断技术文章的写作者像人还是 AI。只看措辞、句法、节奏，忽略技术话题。"
    '不假设两类各占多少。返回 {"votes":{"匿名编号":"AI 或 H"}}，每段必选其一。'
)
HOME = Path.home() / ".orca/bots/dianping/reports/feishu-style"


def corpus(source):
    return [
        (p["id"], re.sub(r"[*`]", "", p["text"]))
        for p in paragraphs(source)
        if p["kind"] == "prose"
        and 40 <= len(p["text"]) <= 230
        and not p["text"].startswith((">", "*", "<"))
        and "src/" not in p["text"]
        and not re.search(r"(面经|飞书|V[123]稿)", p["text"])
    ]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--chapter", type=Path, default=CHAPTER)
    ap.add_argument("--label", default="V2", choices=["V2", "V3"])
    ap.add_argument("--out", type=Path, required=True)
    a = ap.parse_args()
    pools = {
        f"H{i}": corpus((HOME / name).read_text())
        for i, name in enumerate(("c01_cache.md", "c02_shard.md"), 1)
    }
    pools["V1"] = corpus(
        subprocess.check_output(
            ["git", "show", "cde1b8f:course/chapters/12-registration.md"],
            cwd=ROOT,
            text=True,
        )
    )
    pools[a.label] = corpus(a.chapter.read_text())

    def trial(i):
        rows = []
        for k, pool in pools.items():
            rng = random.Random(f"12/{i}/{k}")
            for pid, t in rng.sample(pool, 4 if k.startswith("H") else 8):
                rows.append((k, pid, t))
        random.Random(733 + i).shuffle(rows)
        key = {f"x{j:02}": r for j, r in enumerate(rows, 1)}
        result, model = call(f"blind-{i}", PROMPT, {j: r[2] for j, r in key.items()})
        votes = result["votes"]
        if votes.keys() != key.keys() or not set(votes.values()) <= {"AI", "H"}:
            raise ValueError("incomplete blind votes")
        labels = [dict(id=r[1], source=r[0], vote=votes[j]) for j, r in key.items()]
        hits = Counter(
            "H" if r["source"].startswith("H") else r["source"]
            for r in labels
            if r["vote"] == "AI"
        )
        return dict(
            round=i,
            model=model,
            labels=labels,
            ai_fraction={k: hits[k] / 8 for k in ("H", "V1", a.label)},
        )

    with ThreadPoolExecutor(max_workers=3) as pool:
        runs = list(pool.map(trial, range(1, 4)))
    ranges = {
        k: [min(xs), max(xs)]
        for k in ("H", "V1", a.label)
        for xs in [[r["ai_fraction"][k] for r in runs]]
    }
    save(
        a.out,
        dict(
            system=SYSTEM,
            prompt=PROMPT,
            params=PARAMS,
            runs=runs,
            ranges=ranges,
            separates=ranges["V1"][0] > ranges["H"][1],
        ),
    )
    print(a.out, ranges, "private", PRIVATE)


if __name__ == "__main__":
    main()
