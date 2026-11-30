import hashlib
import hmac
import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from verify_draw import rank, round_after


class V1Test(unittest.TestCase):
    def test_shared_java_vector(self):
        entries = []
        for user in range(11, 15):
            ref = hmac.new(b"vector-pepper", f"42:{user}".encode(), hashlib.sha256).hexdigest()[:16]
            entries.append((ref, "sku:1" if user < 14 else "sku:2", "1"))
        expected = Path(__file__).resolve().parents[2] / "src/test/resources/draw/v1-results.csv"
        result = rank(42, "0123456789abcdef" * 4, entries, {"sku:1": 1, "sku:2": 1})
        self.assertEqual(expected.read_text(), "".join(",".join(row) + "\n" for row in result))

    def test_late_publication_and_invalid_rounds(self):
        # 原轮次 3 在 01:46 产生。01:43 承诺加 5 秒提前量，第一轮可用的是 01:49 的第 4 轮。
        raw = ('{"beacon":{"chain":{"chainHash":"fixture","genesis":100,"period":3,'
               '"source":"fixed"},"round":3},"closesAt":"1970-01-01T08:01:42.001+08:00",'
               '"commitLeadMillis":5000,"drawAt":"1970-01-01T08:01:43.001+08:00","dropId":42,'
               '"opensAt":"1970-01-01T08:01:41.001+08:00","paymentWindowMinutes":30,'
               '"schemaVersion":1,"skin":"trendy-toy","skus":[{"id":1,"name":"甲","quota":1},'
               '{"id":2,"name":"乙","quota":2}]}')
        config_hash = "43e7daeddb46a0b0c4412dd7382d55764c613b576e7aeb6fb59ab67a1c590384"
        entry = b"a187cb70bb110f98,sku:1,1\n"
        results = ("sku:1,1,a187cb70bb110f98,"
                   "1015c0b6cd2db71d2814454d13b39701e88348a73d3edb8aac59cdd11ab28270,true\n")
        committed = "1970-01-01T08:01:43.000+08:00"
        seeded = "1970-01-01T08:01:49.000+08:00"
        commitment = {"algorithmVersion": "v1", "configHash": config_hash, "dropId": 42, "roundNo": 1,
                      "originalRound": 3, "frozenAt": committed, "committedAt": committed,
                      "listHash": hashlib.sha256(entry).hexdigest(), "exclusionHash": hashlib.sha256(b"").hexdigest(),
                      "entryCount": 1, "excludedCount": 0}
        doc = {"status": "PUBLISHED", "commitment": commitment, "configHash": config_hash, "configSnapshot": raw,
               "freezeAt": "1970-01-01T08:01:41.000+08:00", "seededAt": seeded,
               "drawnAt": seeded, "publishedAt": seeded, "randomness": "0123456789abcdef" * 4,
               "seed": "0123456789abcdef" * 4, "winnersByBucket": {"sku:1": 1, "sku:2": 0}}
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp)
            (directory / "entries.csv").write_bytes(entry)
            exclusions = b"c187cb70bb110f98,SCALPER_LEAD\n"
            commitment.update(exclusionHash=hashlib.sha256(exclusions).hexdigest(), excludedCount=1)
            (directory / "exclusions.csv").write_bytes(exclusions)
            (directory / "results.csv").write_text(results, encoding="utf-8")
            for late, actual, exit_code in [(True, 4, 0), (False, 4, 1), (False, 3, 1), (True, 5, 1)]:
                with self.subTest(late=late, actual=actual):
                    commitment.update(lateCommit=late, beaconRound=actual)
                    (directory / "draw.json").write_text(json.dumps(doc), encoding="utf-8")
                    proc = subprocess.run([sys.executable, Path(__file__).with_name("verify_draw.py"), directory],
                                          capture_output=True, text=True)
                    self.assertEqual(proc.returncode, exit_code, proc.stderr)
                    if exit_code == 0:
                        self.assertIn("1 行一致，承诺迟到，已核对顺延轮次", proc.stdout)
                        self.assertIn("没有核对公示日志", proc.stdout)
                    else:
                        self.assertIn("实际轮次或迟到标志不符", proc.stderr)

    def test_round_boundaries(self):
        chain = {"genesis": 100, "period": 3}
        self.assertEqual([1, 1, 2, 2, 3], [round_after(t, chain) for t in (0, 100000, 100001, 103000, 103001)])


if __name__ == "__main__":
    unittest.main()
