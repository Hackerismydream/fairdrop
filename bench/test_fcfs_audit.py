import unittest
from fcfs_audit import check_reads, check_requests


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


class ReadEvidenceTest(unittest.TestCase):
    def setUp(self):
        self.purchase = dict(user=8, orderNo="FD8", end=2, status=200, visible=True,
                             queryAttempts=2, queryStatus=200, queryStart=3, observed=4)
        self.trace = [dict(user="8", requestedOrderNo="FD8", attempt="1", phase="REQUIRED",
                           startMs="2000", endMs="2010", status="503", pendingOrderNos="", pageOrderNos=""),
                      dict(user="8", requestedOrderNo="FD8", attempt="2", phase="REQUIRED",
                           startMs="3000", endMs="4000", status="200", pendingOrderNos="FD8", pageOrderNos="")]

    def evidence(self):
        return check_reads([self.purchase], self.trace)

    def test_actual_same_user_pending_after_transport_retry(self):
        report = self.evidence()
        self.assertTrue(report["valid"])
        self.assertEqual((report["visibleAfterTransportRetry"], report["visibleOnFirstRead"]), (1, 0))

    def test_owner_content_and_complete_sequence_are_required(self):
        for field, value in (("pendingOrderNos", "FD9"), ("user", "9"), ("attempt", "4"),
                             ("phase", "FOLLOWUP"), ("startMs", "1999")):
            with self.subTest(field=field):
                previous = self.trace[1][field]
                self.trace[1][field] = value
                self.assertFalse(self.evidence()["valid"])
                self.trace[1][field] = previous
        self.trace.pop(0)
        self.assertFalse(self.evidence()["valid"])
        del self.trace[0]["pageOrderNos"]
        self.assertEqual(self.evidence()["malformedRows"], 1)

    def test_late_response_is_unseen_even_if_order_matches(self):
        self.purchase.update(visible=False, observed=32.001)
        self.trace[1]["endMs"] = "32001"
        report = self.evidence()
        self.assertEqual(report["unseenWithin30s"], ["FD8"])
        self.assertFalse(report["valid"])

    def test_later_observation_does_not_erase_first_empty_response(self):
        self.trace[0]["status"] = "200"
        self.trace[1].update(phase="FOLLOWUP", pendingOrderNos="", pageOrderNos="FD8")
        self.purchase["visible"] = False
        report = self.evidence()
        self.assertFalse(report["valid"])
        self.assertEqual(report["visibleWithin30s"], 1)
        self.assertEqual(report["firstReadableResponseMissing"], ["FD8"])
        self.assertFalse(report["inconsistentOrderNos"])
