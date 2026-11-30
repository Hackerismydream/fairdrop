import hashlib
import hmac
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

    def test_round_boundaries(self):
        chain = {"genesis": 100, "period": 3}
        self.assertEqual([1, 1, 2, 2, 3], [round_after(t, chain) for t in (0, 100000, 100001, 103000, 103001)])


if __name__ == "__main__":
    unittest.main()
