import unittest
from fcfs_audit import check_requests


class AuditEvidenceTest(unittest.TestCase):
    def setUp(self):
        def attempt(user, start, end, status, result="", no=""):
            return dict(user=user, start=start, end=end, status=status, result=result,
                        orderNo=no, visible=status == 200, queryStatus=200, queryAttempts=1,
                        queryStart=end, observed=end + .5)
        self.data = [attempt(1, 6, 7, 200, "PURCHASED", "a"), attempt(2, 9, 12, 0),
                     attempt(2, 16, 17, 200, "PURCHASED", "b"), attempt(3, 18, 19, 409, "SOLD_OUT")]
        self.owners = {"a": 1, "b": 2}

    def checks(self):
        return check_requests(self.data, self.owners, 10, 15, 3)[0]

    def test_complete_trace(self):
        self.assertTrue(all(self.checks().values()))

    def test_failure_outside_outage(self):
        self.data[1].update(start=8, end=9)
        self.assertFalse(self.checks()["disconnected"])
        self.assertFalse(self.checks()["retried"])

    def test_success_must_follow_disconnect(self):
        self.data[1].update(end=17.5)
        self.assertFalse(self.checks()["retried"])

    def test_last_response_succeeded(self):
        self.data[0].update(end=20)
        self.assertFalse(self.checks()["soldOut"])

    def test_missing_or_late_visibility(self):
        for field in ("visible", "observed", "queryStatus", "queryAttempts", "queryStart"):
            with self.subTest(field=field):
                v = self.data[0].pop(field)
                self.assertFalse(self.checks()["visible"])
                self.data[0][field] = v
        self.data[0]["observed"] = self.data[0]["end"] + 30.01
        self.assertFalse(self.checks()["visible"])

    def test_order_belongs_to_different_buyer(self):
        self.owners["b"] = 1
        self.assertFalse(self.checks()["allPurchasedExist"])
