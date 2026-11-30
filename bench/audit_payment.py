"""按一场发售对照本地账、渠道账和名额轮次。"""

import argparse
import json
import subprocess
from collections import Counter
from pathlib import Path

HERE = Path(__file__).resolve().parent


def rows(sql):
    output = subprocess.check_output(
        ["bash", "-c", 'source ./lib.sh && mysql_bench -e "$1"', "audit", sql], cwd=HERE, text=True
    )
    return [line.split("\t") for line in output.splitlines()]


def scalar(sql):
    return int(rows(sql)[0][0])


def save(path, value):
    path.write_text(json.dumps(value, indent=2, ensure_ascii=False) + "\n")


def audit(drop, directory):
    channel = json.loads((directory / "channel.json").read_bytes())
    faults = json.loads((directory / "faults.json").read_bytes())
    if faults["dropId"] != drop or channel["dropId"] != drop:
        raise ValueError("渠道账或故障计数的发售编号不符")
    joins = f"FROM fd_payment p JOIN fd_order o ON o.id=p.order_id WHERE o.drop_id={drop}"
    paid = Counter(
        (p, txn, int(amount))
        for p, txn, amount in rows(
            f"SELECT p.payment_no,p.channel_txn_id,p.amount_cents {joins} AND p.status='SUCCEEDED'"
        )
    )
    ext_paid = Counter((p["paymentNo"], p["channelTxnId"], p["amountCents"]) for p in channel["payments"])
    local_only, channel_only = paid - ext_paid, ext_paid - paid
    refunded = Counter(
        (r, p, txn, int(a))
        for r, p, txn, a in rows(f"""
        SELECT r.refund_no,p.payment_no,p.channel_txn_id,r.amount_cents
        FROM fd_refund r JOIN fd_payment p ON p.id=r.payment_id
        JOIN fd_order o ON o.id=r.order_id WHERE o.drop_id={drop} AND r.status='SUCCEEDED'""")
    )
    ext_refunds = Counter((r["refundNo"], r["paymentNo"], r["channelTxnId"], r["amountCents"])
                          for r in channel["refunds"])
    refund_mismatch = sum((ext_refunds - refunded).values()) + sum((refunded - ext_refunds).values())
    refund_mismatch += sum(n - 1 for n in Counter(r["paymentNo"] for r in channel["refunds"]).values())
    checks = {
        "lateCredit": scalar(
            f"SELECT COUNT(*) {joins} AND o.paid_payment_id=p.id AND p.notified_at>=o.expire_at"
        ),
        "unallocated": scalar(f"""SELECT COUNT(*) {joins} AND p.status='SUCCEEDED' AND (
            COALESCE(o.paid_payment_id=p.id,0) + (SELECT COUNT(*) FROM fd_refund r WHERE r.payment_id=p.id) <> 1
            OR p.amount_cents<>o.amount_cents
            OR (o.paid_payment_id=p.id AND o.status<>'PAID')
            OR EXISTS (SELECT 1 FROM fd_refund r WHERE r.payment_id=p.id
                AND (r.order_id<>p.order_id OR r.amount_cents<>p.amount_cents OR r.status<>'SUCCEEDED'))
            OR EXISTS (SELECT 1 FROM fd_order other WHERE other.paid_payment_id=p.id AND other.id<>p.order_id))"""),
        "channelMismatch": refund_mismatch + sum(local_only.values()) + sum(channel_only.values()),
        "overlap": scalar(f"""SELECT COUNT(*) FROM fd_order n LEFT JOIN fd_order p ON p.drop_id=n.drop_id
            AND p.bucket_key=n.bucket_key AND p.slot_no=n.slot_no AND p.slot_round=n.slot_round-1
            WHERE n.drop_id={drop} AND n.slot_round>0 AND (p.id IS NULL OR p.status<>'CLOSED' OR n.created_at<p.closed_at)"""),
        "overQuota": scalar(f"""SELECT COUNT(*) FROM fd_backfill_cursor c WHERE c.drop_id={drop} AND c.quota <
            (SELECT COUNT(*) FROM fd_order o WHERE o.drop_id=c.drop_id AND o.bucket_key=c.bucket_key AND o.status<>'CLOSED')
            +(SELECT COALESCE(SUM(r.slot_count),0) FROM fd_slot_release r WHERE r.drop_id=c.drop_id AND r.bucket_key=c.bucket_key)"""),
        "rankOrder": scalar(f"""SELECT COUNT(*) FROM (
            SELECT o.bucket_rank,c.quota,LAG(o.bucket_rank) OVER(PARTITION BY o.bucket_key ORDER BY o.id) prior_rank
            FROM fd_order o JOIN fd_backfill_cursor c ON c.drop_id=o.drop_id AND c.bucket_key=o.bucket_key
            WHERE o.drop_id={drop} AND o.source='BACKFILL') t WHERE bucket_rank<=quota OR bucket_rank<=prior_rank"""),
        "missingSuccessor": scalar(f"""SELECT COUNT(*) FROM fd_order o WHERE o.drop_id={drop} AND o.status='CLOSED'
            AND o.slot_no IS NOT NULL AND NOT EXISTS(SELECT 1 FROM fd_order n WHERE n.drop_id=o.drop_id
            AND n.bucket_key=o.bucket_key AND n.slot_no=o.slot_no AND n.slot_round=o.slot_round+1)
            AND NOT EXISTS(SELECT 1 FROM fd_slot_release r WHERE r.drop_id=o.drop_id AND r.bucket_key=o.bucket_key
            AND r.slot_no=o.slot_no AND r.last_round>=o.slot_round)"""),
    }
    timeline = [
        {"paymentNo": p, "notifiedAt": at, "expireAt": expire, "source": source, "credited": bool(int(credited))}
        for p, at, expire, source, credited in rows(
            f"SELECT p.payment_no,p.notified_at,o.expire_at,p.notified_via,COALESCE(o.paid_payment_id=p.id,0) {joins} AND p.notified_at IS NOT NULL ORDER BY p.notified_at,p.id"
        )
    ]
    save(directory / "timeline.json", timeline)
    callback_times = [t for t in timeline if t["source"] == "HTTP"]
    queried = {t["paymentNo"] for t in timeline if t["source"] == "QUERY" and t["credited"]}
    early = sum(t["notifiedAt"] < t["expireAt"] for t in callback_times)
    conditions = {
        "beforeExpiry": early,
        "afterExpiry": len(callback_times) - early,
        "duplicateRefund": scalar(f"""SELECT COUNT(*) FROM fd_refund r JOIN fd_order o ON o.id=r.order_id
                          WHERE o.drop_id={drop} AND r.reason='DUPLICATE_PAYMENT'"""),
        "queried": sum(p["callbacks"] == 0 and p["paymentNo"] in queried for p in channel["payments"]),
        "paidBackfill": scalar(
            f"SELECT COUNT(*) FROM fd_order WHERE drop_id={drop} AND source='BACKFILL' AND status='PAID'"
        ),
        "closedBackfillRefund": scalar(f"""SELECT COUNT(*) FROM fd_refund r JOIN fd_order o ON o.id=r.order_id
                          WHERE o.drop_id={drop} AND o.source='BACKFILL' AND r.reason='PAID_AFTER_CLOSE'"""),
    }
    for key in (
        "closeAfterUpdate",
        "relayAfterConfirm",
        "extraCopies",
        "refundFailedSkipped",
        "refundFailedAfterExecute",
    ):
        conditions[key] = faults["counts"][key]
    missing = [k for k, n in conditions.items() if not n]
    report = {
        "dropId": drop,
        "violations": checks,
        "paymentDifferences": {
            "localOnly": list(local_only.elements()), "channelOnly": list(channel_only.elements())
        },
        "cases": conditions,
        "missing": missing,
        "valid": not missing,
    }
    save(directory / "audit.json", report)
    return report


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("drop", type=int)
    parser.add_argument("directory", type=Path)
    args = parser.parse_args()
    report = audit(args.drop, args.directory)
    print(json.dumps(report, ensure_ascii=False))
    raise SystemExit(int(not report["valid"] or any(report["violations"].values())))
