"""Local oracle and scoring regressions. Run with python3 -IB."""

from collections import Counter
from datetime import date
from pathlib import Path
import json
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parent
sys.path.insert(0, str(ROOT))
from gen_announcements import build, SEED
from score import score, minute
from eval_common import rows, write_json, evaluate
from compare import compare


class EvaluationTest(unittest.TestCase):
    def test_frozen_regenerates_with_quotas_and_original_quotes(self):
        with tempfile.TemporaryDirectory() as tmp:
            build(SEED, Path(tmp))
            for name in ("dev.jsonl", "frozen.jsonl", "MANIFEST.json"):
                self.assertEqual(
                    (Path(tmp) / name).read_bytes(), (ROOT / name).read_bytes()
                )
        items = rows(ROOT / "frozen.jsonl")
        self.assertEqual(
            Counter(i["label"] for i in items), {"CONSISTENT": 60, "INCONSISTENT": 60}
        )
        self.assertEqual(len(rows(ROOT / "dev.jsonl")), 30)
        self.assertEqual(len({i["id"] for i in items}), 120)
        self.assertEqual(len([i for i in items if i["source"] == "handwritten"]), 15)
        self.assertEqual(
            Counter(i["label"] for i in items if "prompt_injection" in i["tags"]),
            {"CONSISTENT": 3, "INCONSISTENT": 3},
        )
        tags = Counter(t for i in items for t in i["tags"])
        for tag, n in dict(
            relative_date=15,
            twelve_hour=15,
            fullwidth_digits=10,
            chinese_numerals=10,
            hand_edited=20,
            multi_sku=30,
            missing_optional=10,
        ).items():
            self.assertGreaterEqual(tags[tag], n)
        self.assertGreaterEqual(tags["table"] + tags["list"], 10)
        faults = Counter(f["field"] for i in items for f in i["injected"])
        self.assertEqual(len(faults), 5)
        self.assertGreaterEqual(min(faults.values()), 8)
        for i in items:
            self.assertEqual(bool(i["injected"]), i["label"] == "INCONSISTENT")
            self.assertLessEqual(len(i["injected"]), 2)
            truth = i["truth"]
            fields = [v for k, v in truth.items() if k != "skus"] + [
                v for sku in truth["skus"] for v in sku.values()
            ]
            for field in filter(None, fields):
                self.assertIn(field["quote"], i["announcement"]["body"])

    def test_cost_cap_and_retries(self):
        def send(item, attempt):
            return dict(
                verdict="UNDETERMINED",
                aiCall=dict(
                    status="TIMEOUT" if attempt == 1 else "PARSE_FAILED",
                    attempts=2,
                    id=1,
                    latencyMs=5,
                    costMicroYuan=7,
                    reused=False,
                ),
            )

        results = evaluate([{"id": "a"}, {"id": "b"}], send, "v1", 4, 8, 4)
        self.assertEqual(sum(r["attempts"] for r in results), 6)
        self.assertEqual(results[0]["attempt"], 2)
        self.assertEqual(results[0]["skipped"], False)
        self.assertEqual(results[1]["skipped"], True)
        self.assertEqual(results[0]["costMicroYuan"], 14)

    def test_small_score_and_compare(self):
        items = rows(ROOT / "dev.jsonl")[:5]
        results = []
        for n, (item, pred) in enumerate(
            zip(
                items,
                [
                    "CONSISTENT",
                    "UNDETERMINED",
                    "INCONSISTENT",
                    "INCONSISTENT",
                    "CONSISTENT",
                ],
            )
        ):
            results.append(
                dict(
                    itemId=item["id"],
                    verdict=pred,
                    extraction=item["truth"],
                    attempts=1,
                    attempt=1,
                    reusedCalls=0,
                    reused=False,
                    costMicroYuan=10,
                    latencyMs=10 * (n + 1),
                    skipped=False,
                )
            )
        meta = dict(set="announcements", split="dev", runId="a", stub=True)
        report = score(meta, items, results)
        self.assertEqual(report["interceptRate"], 1)
        self.assertEqual(report["interceptRateStrict"], 0.5)
        self.assertEqual(report["falseBlockRate"], 1 / 3)
        self.assertEqual(report["undeterminedRate"], 0.2)
        self.assertEqual(report["latencyMs"], {"p50": 30, "p95": 50})
        self.assertEqual(set(report["extractionAccuracy"].values()), {1})
        self.assertEqual(minute("01-01T00:00", date(2026, 12, 24)), "2027-01-01T00:00")
        with tempfile.TemporaryDirectory() as tmp:
            old, new = Path(tmp) / "old", Path(tmp) / "new"
            for folder in (old, new):
                folder.mkdir()
                if folder == new:
                    results[1]["verdict"] = "CONSISTENT"
                    meta["runId"] = "b"
                write_json(folder / "score.json", score(meta, items, results))
                (folder / "results.jsonl").write_text(
                    "".join(json.dumps(r) + "\n" for r in results)
                )
            compare(old, new)
            self.assertIn("D-0002 verdict", (new / "compare.md").read_text())
        results[-1].update(skipped=True, reusedCalls=1)
        report = score(meta, items, results)
        self.assertEqual(
            (report["skipped"], report["valid"], report["falseBlockRate"]),
            (["D-0005"], False, 0.5),
        )


if __name__ == "__main__":
    unittest.main()
