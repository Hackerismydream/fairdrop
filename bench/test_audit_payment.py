"""Replay the seven audit queries against an isolated pair of ledgers."""

import sqlite3
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import audit_payment


class PaymentAuditTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(":memory:")
        self.addCleanup(self.db.close)
        self.db.executescript("""
            CREATE TABLE fd_order(id, drop_id, bucket_key, slot_no, slot_round, bucket_rank,
                source, status, amount_cents, paid_payment_id, created_at, expire_at, closed_at);
            INSERT INTO fd_order VALUES
                (1,7,'s',1,0,1,'DRAW','CLOSED',100,NULL,10,20,20),
                (2,7,'s',1,1,2,'BACKFILL','CLOSED',100,NULL,21,30,30),
                (3,7,'s',1,2,3,'BACKFILL','PAID',100,3,31,50,NULL),
                (5,7,NULL,NULL,NULL,NULL,'FCFS','PAID',100,5,10,70,NULL);
            CREATE TABLE fd_payment(id, payment_no, order_id, amount_cents, channel_txn_id,
                status, notified_at, notified_via);
            INSERT INTO fd_payment VALUES
                (2,'p2',2,100,'t2','SUCCEEDED',32,'HTTP'),
                (3,'p3',3,100,'t3','SUCCEEDED',40,'HTTP'),
                (4,'p4',3,100,'t4','SUCCEEDED',41,'QUERY'),
                (5,'p5',5,100,'t5','SUCCEEDED',45,'QUERY');
            CREATE TABLE fd_refund(refund_no, payment_id, order_id, amount_cents, status, reason);
            INSERT INTO fd_refund VALUES ('r2',2,2,100,'SUCCEEDED','PAID_AFTER_CLOSE'),
                ('r4',4,3,100,'SUCCEEDED','DUPLICATE_PAYMENT');
            CREATE TABLE fd_backfill_cursor(drop_id,bucket_key,quota);
            INSERT INTO fd_backfill_cursor VALUES(7,'s',1);
            CREATE TABLE fd_slot_release(drop_id,bucket_key,slot_no,slot_count,last_round);
        """)
        self.work = tempfile.TemporaryDirectory()
        self.addCleanup(self.work.cleanup)
        self.directory = Path(self.work.name)
        self.channel = {
            "dropId": 7,
            "payments": [dict(paymentNo=f"p{i}", channelTxnId=f"t{i}", amountCents=100,
                              callbacks=0 if i >= 4 else 1) for i in (2, 3, 4, 5)],
            "refunds": [self.refund(i) for i in (2, 4)]
        }
        self.faults = dict(dropId=7, counts=dict(closeAfterUpdate=1, relayAfterConfirm=1, extraCopies=2,
                                                 refundFailedSkipped=1, refundFailedAfterExecute=1))

    @staticmethod
    def refund(i):
        return dict(refundNo=f"r{i}", paymentNo=f"p{i}", channelTxnId=f"t{i}", amountCents=100)

    def run_audit(self):
        audit_payment.save(self.directory / "channel.json", self.channel)
        audit_payment.save(self.directory / "faults.json", self.faults)
        with patch.object(audit_payment, "rows", lambda sql: list(self.db.execute(sql))):
            return audit_payment.audit(7, self.directory)

    def test_valid_fixture(self):
        report = self.run_audit()
        self.assertTrue(report["valid"])
        self.assertFalse(any(report["violations"].values()))

    def test_credit_plus_full_refund(self):
        self.db.execute("INSERT INTO fd_refund VALUES ('r3',3,3,100,'SUCCEEDED','DUPLICATE_PAYMENT')")
        self.channel["refunds"].append(self.refund(3))
        self.assertEqual(1, self.run_audit()["violations"]["unallocated"])

    def test_matching_partial_refunds(self):
        self.db.execute("UPDATE fd_refund SET amount_cents=1 WHERE refund_no='r2'")
        self.channel["refunds"][0]["amountCents"] = 1
        self.assertEqual(1, self.run_audit()["violations"]["unallocated"])

    def test_refund_to_wrong_order(self):
        self.db.execute("UPDATE fd_refund SET order_id=1 WHERE refund_no='r2'")
        self.assertEqual(1, self.run_audit()["violations"]["unallocated"])

    def test_wrong_order_amount(self):
        self.db.execute("UPDATE fd_order SET amount_cents=1 WHERE id=2")
        self.assertEqual(1, self.run_audit()["violations"]["unallocated"])

    def test_missing_destination(self):
        self.db.execute("DELETE FROM fd_refund WHERE refund_no='r2'")
        self.assertEqual(1, self.run_audit()["violations"]["unallocated"])

    def test_extra_channel_row_before_correct_binding(self):
        extra = dict(self.channel["payments"][0], channelTxnId="different")
        self.channel["payments"].insert(0, extra)
        report = self.run_audit()
        self.assertEqual(1, report["violations"]["channelMismatch"])
        self.assertEqual([("p2", "different", 100)], report["paymentDifferences"]["channelOnly"])

    def test_query_wins_even_though_callback_scheduled(self):
        self.db.execute("UPDATE fd_payment SET notified_via='QUERY' WHERE payment_no='p3'")
        report = self.run_audit()
        self.assertEqual(["beforeExpiry"], report["missing"])
        self.assertFalse(report["valid"])

    def test_query_only_refund_does_not_count_as_credit(self):
        self.channel["payments"][-1]["callbacks"] = 1
        self.assertEqual(["queried"], self.run_audit()["missing"])

    def test_counters_from_a_different_drop(self):
        self.faults["dropId"] = 6
        with self.assertRaises(ValueError):
            self.run_audit()
