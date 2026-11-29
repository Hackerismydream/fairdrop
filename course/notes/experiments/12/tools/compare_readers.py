"""Recompute four-condition ranges and protocol decisions from published ballots."""

import json
from fractions import Fraction
from pathlib import Path

CONDITIONS = ("C0", "C1", "C1p", "C2")
PAIRS = (("C0", "C1"), ("C1", "C1p"), ("C1p", "C2"), ("C1", "C2"))
FOCUS = "Q1-4 Q1-7 Q6-1 Q6-2 Q9-3 Q9-4 Q9-6 Q9-7 Q9-8".split()


def evaluate(bank, ballots):
    runs = {
        c: sorted((r for r in ballots if r["condition"] == c), key=lambda r: r["trial"])
        for c in CONDITIONS
    }
    for rows in runs.values():
        assert [r["trial"] for r in rows] == [1, 2, 3]
    points = sorted(
        runs["C0"][0]["final"], key=lambda k: tuple(map(int, k[1:].split("-")))
    )
    by_q = {}
    for point in points:
        by_q.setdefault(point.split("-")[0], []).append(point)
    prior = {k for k in points if all(r["final"][k] for r in runs["C0"])}
    full = {
        q
        for q, ks in by_q.items()
        if any(all(r["final"][k] for k in ks) for r in runs["C0"])
    }
    baseline = [k for k in points if k not in prior and k.split("-")[0] not in full]
    excluded = {"Q2"} if bank == "public" else set()
    keep = [k for k in baseline if k.split("-")[0] not in excluded]
    targets = (
        {
            **{
                "G" + str(i): by_q["Q" + str(2 * i - 1)] + by_q["Q" + str(2 * i)]
                for i in range(1, 6)
            },
            "Q11": by_q["Q11"],
            "Q6": by_q["Q6"],
        }
        if bank == "public"
        else by_q
    )
    targets["ALL"] = points
    agreement = {}
    for name, conditions in (
        ("baseline", CONDITIONS[:2]),
        ("followup", CONDITIONS[2:]),
    ):
        rows = [r for c in conditions for r in runs[c]]
        total = len(points) * len(rows)
        differences = 0
        for r in rows:
            assert set(points) == set(r["first"]) == set(r["second"]) == set(r["final"])
            disputes = {k for k in points if r["first"][k] != r["second"][k]}
            assert disputes == set(r["third"])
            assert all(
                r["final"][k] == r["third"].get(k, r["first"][k]) for k in points
            )
            differences += len(disputes)
        agreement[name] = [total - differences, total]

    def metric(target, denom, pairs):
        ids = [k for k in target if k in denom]
        counts = {
            c: [sum(r["final"][k] for k in ids) for r in runs[c]] for c in CONDITIONS
        }
        decisions = {}
        for a, b in pairs:
            required = (
                ["baseline"]
                if b == "C1"
                else (["followup"] if a == "C1p" else list(agreement))
            )
            if any(Fraction(*agreement[s]) < Fraction(4, 5) for s in required):
                verdict = "测不出"
            elif len(ids) < 4:
                verdict = "只报数"
            else:
                delta = Fraction(sum(counts[b]) - sum(counts[a]), 3 * len(ids))
                if min(counts[b]) > max(counts[a]) and delta >= Fraction(1, 10):
                    verdict = "提高"
                elif max(counts[b]) < min(counts[a]) and delta <= Fraction(-1, 10):
                    verdict = "下降"
                else:
                    verdict = "无可见差别"
            decisions[a + "→" + b] = verdict
        return dict(n=len(ids), counts=counts, decisions=decisions)

    return dict(
        agreement=agreement,
        prior=[k for k in points if k in prior],
        full=sorted(full),
        excluded_scenarios=sorted(excluded),
        remaining=keep,
        original_baseline={
            g: metric(t, baseline, PAIRS[:1]) for g, t in targets.items()
        },
        common={g: metric(t, keep, PAIRS[1:]) for g, t in targets.items()},
        focus={
            k: dict(
                comparable=k in keep,
                hits={c: sum(r["final"][k] for r in runs[c]) for c in CONDITIONS},
            )
            for k in FOCUS
            if k in points
        },
    )


if __name__ == "__main__":
    results = Path(__file__).resolve().parents[1] / "results"
    data = json.loads((results / "formal-ballots.json").read_text())
    print(
        json.dumps(
            {
                b: evaluate(b, [r for r in data if r["bank"] == b])
                for b in ("public", "sealed")
            },
            ensure_ascii=False,
            indent=2,
        )
    )
