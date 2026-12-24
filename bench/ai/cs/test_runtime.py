import datetime as dt
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from runtime import seed_time, verify_order_window


class SeedTimestamps(unittest.TestCase):
    def test_recorded_windows_read_back_from_the_order_api(self):
        for created, padded in [
            ("2026-12-01T08:26:08.75", "2026-12-01T08:26:08.750"),
            ("2026-12-01T08:26:30.35", "2026-12-01T08:26:30.350000"),
        ]:
            with self.subTest(created=created):
                self.assertEqual(seed_time(created), seed_time(padded))
                window = {"createdAt": created, "expireAt": created.replace("12-01", "12-02")}
                public_expiry = padded.replace("12-01", "12-02") + "+08:00"
                verify_order_window(window, {"expireAt": public_expiry})

    def test_local_database_times_and_offset_times_represent_the_same_instant(self):
        for fraction, micros in [
            ("", 0), (".0", 0), (".1", 100000), (".001", 1000),
            (".1234", 123400), (".12345", 123450), (".123456", 123456),
        ]:
            with self.subTest(fraction=fraction):
                local = seed_time("2026-12-01T08:26:30" + fraction)
                self.assertEqual(local.microsecond, micros)
                self.assertEqual(local.utcoffset(), dt.timedelta(hours=8))
                self.assertEqual(local, seed_time("2026-12-01T00:26:30" + fraction + "Z"))
                self.assertEqual(local, seed_time("2026-11-30T19:26:30" + fraction + "-05:00"))

    def test_window_and_personal_order_must_agree_exactly(self):
        window = {"createdAt": "2026-12-01T08:26:08.75", "expireAt": "2026-12-02T08:26:08.750"}
        verify_order_window(window, {"expireAt": "2026-12-02T00:26:08.750Z"})
        with self.assertRaisesRegex(RuntimeError, "1440"):
            verify_order_window(dict(window, expireAt="2026-12-02T08:26:08.750001"),
                                {"expireAt": "2026-12-02T08:26:08.750001+08:00"})
        for wrong in ("2026-12-02T08:26:08.751+08:00", "2026-12-02T08:26:08.750Z"):
            with self.subTest(expiry=wrong), self.assertRaisesRegex(RuntimeError, "订单截止"):
                verify_order_window(window, {"expireAt": wrong})


if __name__ == "__main__":
    unittest.main()
