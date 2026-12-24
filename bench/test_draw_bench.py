"""从本地公示及计时日志验证哪些跑次可以进入用时范围。"""
import contextlib
import datetime as dt
import io
import json
import shutil
import subprocess
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parent))
import draw_bench as bench


class DrawBenchTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.out = Path(tmp.name)
        self.log = self.out / "app.log"
        self.lines = ["freeze drop=7 automatic=true nanos=1000000", "results drop=7 rankNanos=2000000 writeNanos=3000000",
                      "freeze drop=8 automatic=false nanos=10000", "results drop=8 rankNanos=200 writeNanos=300"]
        self.log.write_text("\n".join(self.lines))
        bench.write(self.out / "freeze-race.json", {"dropId": 8})
        bench.write(self.out / "checks.json", dict(dropId=7, freezeMarginMillis=120000, replayVerified=True,
                                                  commitBeforeRound=True, tamperDetected=True))

    def document(self, committed_at="1970-01-01T00:01:40.999+00:00", late=False):
        # R=3 在 epoch 后第 106 秒产生，最晚承诺时间为第 101 秒。
        config = dict(closesAt="1970-01-01T00:01:30+00:00", commitLeadMillis=5000,
                      beacon=dict(round=3, chain=dict(genesis=100, period=3)))
        doc = dict(configSnapshot=json.dumps(config), configHash="fixture", seededAt="1970-01-01T00:02:00+00:00",
                   publishedAt="1970-01-01T00:02:01.234+00:00",
                   commitment=dict(dropId=7, configHash="fixture", originalRound=3, beaconRound=4 if late else 3,
                                   lateCommit=late, committedAt=committed_at))
        bench.write(self.out / "draw.json", doc)
        return doc

    def finish(self, expected_exit):
        with patch.object(bench, "sql", return_value=["PUBLISHED", "1234000"]), \
                contextlib.redirect_stderr(io.StringIO()), contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(bench.main(["finish", self.out, self.log]), expected_exit)
        result = json.loads((self.out / "summary.json").read_bytes())
        if expected_exit:
            self.assertTrue(json.loads((self.out / "FAILED").read_bytes())["validity"])
            for key in ("seededToPublishedSeconds", "rankMillis", "writeMillis", "freezeMillis"):
                self.assertNotIn(key, result)
        return result

    def test_original_round_with_positive_slack_publishes_time(self):
        self.document()
        result = self.finish(0)
        self.assertTrue(result["hitOriginalRound"])
        self.assertEqual(result["originalRoundSlackMillis"], 1)
        self.assertEqual(result["freezeMarginMillis"], 120000)
        self.assertEqual(result["seededToPublishedSeconds"], 1.234)

    def test_late_commit_and_zero_slack_publish_only_diagnostics(self):
        for committed_at, late, slack in (("1970-01-01T00:01:41.001+00:00", True, -1),
                                          ("1970-01-01T00:01:41.000+00:00", False, 0)):
            with self.subTest(slack=slack):
                self.document(committed_at, late)
                result = self.finish(1)
                self.assertIs(result["hitOriginalRound"], not late)
                self.assertEqual(result["originalRoundSlackMillis"], slack)

    def test_missing_timing_cannot_publish_a_duration(self):
        self.document()
        self.log.write_text("\n".join(self.lines[1:]))
        self.finish(1)
        self.assertIn("缺少", (self.out / "checks.txt").read_text())

    def test_foreign_draw_timing_invalidates_run(self):
        self.document()
        for line in (self.lines[0], self.lines[1], "roster-read drop=7 nanos=2000",
                     "roster-written drop=7 nanos=3000"):
            with self.subTest(line=line):
                self.log.write_text("\n".join([*self.lines, line.replace("drop=7", "drop=70")]))
                self.finish(1)
                self.assertIn("70", (self.out / "checks.txt").read_text())

    def test_tampering_reports_the_verifiers_specific_failure_for_each_file(self):
        sample = Path(__file__).resolve().parents[1] / "src/test/resources/draw/late-v1"
        for name in bench.FILES:
            shutil.copyfile(sample / name, self.out / name)
        self.assertEqual(bench.replay(self.out, 42).returncode, 0)
        bench.check_tampering(self.out, 42)
        evidence = json.loads((self.out / "tamper.json").read_bytes())
        self.assertEqual(set(evidence), {"results.csv", "entries.csv", "draw.json", "log.ndjson"})
        self.assertTrue(all(check["exitCode"] == 1 for check in evidence.values()))
        # 同样的退出码如果来自其他故障，不能算作检出本项篡改。
        with patch.object(bench, "replay", return_value=subprocess.CompletedProcess([], 1, "无法读取文件")):
            with self.assertRaisesRegex(bench.InvariantError, "results.csv 篡改未按预期检出"):
                bench.check_tampering(self.out, 42)

    def test_commitment_and_log_must_be_public_before_actual_round(self):
        doc = self.document("1970-01-01T00:01:41.001+00:00", True)
        log = b'{"seq":1,"dropId":7}\n'
        before = dt.datetime.fromtimestamp(108, dt.timezone.utc)
        proof = bench.observe_commitment(doc, doc, log, before, 7)
        self.assertEqual(proof["roundAt"], "1970-01-01T00:01:49+00:00")
        with self.assertRaises(bench.InvariantError):
            bench.observe_commitment(doc, doc, log, before + dt.timedelta(seconds=1), 7)
        with self.assertRaises(bench.InvariantError):
            bench.observe_commitment(doc, doc, b'{"seq":1,"dropId":8}\n', before, 7)


if __name__ == "__main__":
    unittest.main()
