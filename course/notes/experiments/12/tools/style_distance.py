"""Frozen paragraph bootstrap; see style-protocol.md. Outputs aggregate numbers only."""

import argparse
from bisect import bisect_left
from math import floor
from pathlib import Path
from random import Random
import re
import subprocess
from statistics import mean

from common import ROOT, paragraphs, save

H_DIR = Path.home() / ".orca/bots/dianping/reports/feishu-style"
CHAPTER = "course/chapters/12-registration.md"
SNAPSHOTS = {"V1": "cde1b8f", "V2": "70b76c1"}
REPEATS = 4000
SEED = 120611
CONNECTORS = ("因为", "所以", "可是", "这时")
BREAKS = (15, 30, 60, 100)
BINS = ("len_1_15", "len_16_30", "len_31_60", "len_61_100", "len_101_plus")
F = re.compile(r"不是[^。]{0,30}[，,][^。]{0,6}是|而是|才是|与其")
CITE = re.compile(r"（\s*`[^`\n]+`\s*的[^）\n]+）")
END = re.compile(r"[。！？!?]+|\.(?=\s|$)")
BOLD = re.compile(r"\*\*(.+?)\*\*|__(.+?)__")


def count_chars(text):
    return sum(ch.isalnum() for ch in text)


def samples(source):
    rows = []
    for p in paragraphs(source):
        kind = p["kind"]
        if kind not in ("prose", "item", "row"):
            continue
        raw = p["text"]
        if raw.startswith("<") or re.fullmatch(r"\*[^*].*\*", raw):
            continue
        # Structural shares include lists and tables. Sentence, emphasis and
        # lexical measurements use only prose so fragments cannot shorten them.
        if kind != "prose":
            rows.append((int(kind == "item"), int(kind == "row")) + (0,) * 16)
            continue
        plain = re.sub(r"^>\s*", "", raw).replace("**", "").replace("__", "")
        sentences = [s for s in END.split(plain) if count_chars(s)]
        if not sentences:
            continue
        lengths = [count_chars(s) for s in sentences]
        bins = [0] * len(BINS)
        for length in lengths:
            bins[bisect_left(BREAKS, length)] += 1
        bold = sum(count_chars(a or b) for a, b in BOLD.findall(raw))
        rows.append(
            (
                0,
                0,
                1,
                len(sentences),
                sum(lengths),
                bold,
                sum(bool(F.search(s)) for s in sentences),
                len(CITE.findall(raw)),
                int(lengths[-1] <= 8),
                *bins,
                *(sum(word in s for s in sentences) for word in CONNECTORS),
            )
        )
    if not rows or not any(row[2] for row in rows):
        raise ValueError("no prose in corpus")
    return rows


def vector(rows):
    items, tables, prose, sentences, chars, bold, contrast, cites, short, *rates = map(
        sum, zip(*rows)
    )
    if not prose:
        raise ValueError("bootstrap draw contains no prose")
    return dict(
        list_share=items / len(rows),
        table_share=tables / len(rows),
        prose_share=prose / len(rows),
        mean_length=chars / sentences,
        bold_share=bold / chars,
        contrast_rate=contrast / sentences,
        cites_per_1000=1000 * cites / chars,
        short_end_rate=short / prose,
        **{k: v / sentences for k, v in zip((*BINS, *CONNECTORS), rates)},
    )


def author(a, b):
    return {k: (a[k] + b[k]) / 2 for k in a}


def distances(a, b):
    def gap(key):
        return abs(a[key] - b[key])

    def bounded(key, scale):
        x, y = a[key], b[key]
        return abs(x / (x + scale) - y / (y + scale))

    parts = dict(
        contrast=gap("contrast_rate"),
        length=(bounded("mean_length", 40) + sum(map(gap, BINS)) / 2) / 2,
        emphasis=gap("bold_share"),
        structure=sum(map(gap, ("list_share", "table_share", "prose_share"))) / 2,
        citations=bounded("cites_per_1000", 1),
        connectors=mean(map(gap, CONNECTORS)),
        ending=gap("short_end_rate"),
    )
    return mean(parts.values()), parts


def interval(values):
    ordered = sorted(values)

    def quantile(q):
        pos = q * (len(ordered) - 1)
        i = floor(pos)
        return ordered[i] + (ordered[i + 1] - ordered[i]) * (pos - i)

    return [quantile(0.025), quantile(0.975)]


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument(
        "--v3", type=Path, help="Optional candidate; baseline never searches for it"
    )
    ap.add_argument("--out", type=Path, required=True)
    args = ap.parse_args()
    corpora = {
        key: samples((H_DIR / name).read_text())
        for key, name in (("H1", "c01_cache.md"), ("H2", "c02_shard.md"))
    }
    for key, rev in SNAPSHOTS.items():
        corpora[key] = samples(
            subprocess.check_output(
                ["git", "show", f"{rev}:{CHAPTER}"], cwd=ROOT, text=True
            )
        )
    if args.v3:
        corpora["V3"] = samples(args.v3.read_text())

    def with_author(vectors):
        return dict(vectors, H=author(vectors["H1"], vectors["H2"]))

    vectors = with_author({k: vector(rows) for k, rows in corpora.items()})
    pairs = [("H", "V1"), ("H", "V2"), ("V1", "V2"), ("H1", "H2")]
    if args.v3:
        pairs.extend((k, "V3") for k in ("H", "V1", "V2"))
    points = {f"{a}-{b}": distances(vectors[a], vectors[b]) for a, b in pairs}
    draws = {k: [] for k in points}
    deltas = []
    rng = {k: Random(f"{SEED}/{k}") for k in corpora}
    for _ in range(REPEATS):
        v = with_author(
            {
                k: vector(rng[k].choices(rows, k=len(rows)))
                for k, rows in corpora.items()
            }
        )
        for a, b in pairs:
            draws[f"{a}-{b}"].append(distances(v[a], v[b])[0])
        deltas.append(draws["H-V1"][-1] - draws["H-V2"][-1])
    ci = interval(deltas)
    save(
        args.out,
        dict(
            block_counts={k: len(v) for k, v in corpora.items()},
            features=vectors,
            distances={
                k: dict(estimate=d, ci95=interval(draws[k]), components=parts)
                for k, (d, parts) in points.items()
            },
            positive_control=dict(
                delta=points["H-V1"][0] - points["H-V2"][0], ci95=ci, passed=ci[0] > 0
            ),
            bootstrap_replicates=REPEATS,
            seed=SEED,
        ),
    )


if __name__ == "__main__":
    main()
