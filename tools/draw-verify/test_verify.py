import hashlib
import hmac
import json
import shutil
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
        sample = Path(__file__).resolve().parents[2] / "src/test/resources/draw/late-v1"
        with tempfile.TemporaryDirectory() as temp:
            directory = shutil.copytree(sample, Path(temp) / "publication")
            doc = json.loads((directory / "draw.json").read_bytes())
            commitment = doc["commitment"]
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

    def test_scalper_lead_exclusion_is_part_of_commitment(self):
        sample = Path(__file__).resolve().parents[2] / "src/test/resources/draw/late-v1"
        with tempfile.TemporaryDirectory() as temp:
            directory = shutil.copytree(sample, Path(temp) / "publication")
            exclusions = b"c187cb70bb110f98,SCALPER_LEAD\n"
            (directory / "exclusions.csv").write_bytes(exclusions)
            publication = directory / "draw.json"
            doc = json.loads(publication.read_bytes())
            doc["commitment"].update(exclusionHash=hashlib.sha256(exclusions).hexdigest(), excludedCount=1)
            publication.write_text(json.dumps(doc), encoding="utf-8")
            proc = subprocess.run([sys.executable, Path(__file__).with_name("verify_draw.py"), directory],
                                  capture_output=True, text=True)
            self.assertEqual(proc.returncode, 0, proc.stderr)

    def test_round_boundaries(self):
        chain = {"genesis": 100, "period": 3}
        self.assertEqual([1, 1, 2, 2, 3], [round_after(t, chain) for t in (0, 100000, 100001, 103000, 103001)])


if __name__ == "__main__":
    unittest.main()
