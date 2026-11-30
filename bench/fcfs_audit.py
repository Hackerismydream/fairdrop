"""把每次 HTTP 响应和最终订单逐单核对。只从 bench 库和 Redis DB 2 取数。"""

from collections import Counter
import subprocess

from audit_payment import rows, scalar, save


def remaining(sale, sku):
    keys = [f"fcfs:{{{sale}:{b}}}:stock" for b in ["pool", *range(8)]]
    script = "local n=0; for i,k in ipairs(KEYS) do n=n+tonumber(redis.call('HGET',k,ARGV[1]) or 0) end; return n"
    return int(
        subprocess.check_output(
            [
                "docker",
                "exec",
                "fairdrop-redis-master-1",
                "redis-cli",
                "-n",
                "2",
                "EVAL",
                script,
                str(len(keys)),
                *keys,
                str(sku),
            ]
        )
    )


def bucket_entries(sale, field):
    for bucket in range(8):
        raw = subprocess.check_output([
            "docker", "exec", "fairdrop-redis-master-1", "redis-cli", "--raw", "-n", "2",
            "HGETALL", f"fcfs:{{{sale}:{bucket}}}:{field}"
        ], text=True).splitlines()
        yield from zip(raw[::2], raw[1::2])


def check_requests(attempts, owners, kill_at, restart_at, expected_users):
    ok = [a for a in attempts if a["status"] == 200]
    interrupted = {}
    for a in attempts:
        if a["status"] == 0 and a["start"] <= restart_at and a["end"] >= kill_at:
            user = a["user"]
            interrupted[user] = min(interrupted.get(user, a["end"]), a["end"])
    missing = sorted({a.get("orderNo", "") for a in ok if owners.get(a.get("orderNo")) != a["user"]})
    invisible = sum(
        a.get("visible") is not True or a.get("queryStatus") != 200 or not a.get("queryAttempts")
        or a.get("queryStart") is None or a.get("observed") is None
        or not a["end"] <= a["queryStart"] <= a["observed"] <= a["end"] + 30
        for a in ok
    )
    # 同毫秒结束的最后一批都必须售罄，不能从并列的响应中挑一个。
    last = max((a["end"] for a in attempts), default=None)
    checks = dict(
        allUsersAttempted=len({a["user"] for a in attempts}) == expected_users,
        expectedResponses=all(a["start"] <= a["end"] and a["status"] in (0, 200, 202, 409, 503) for a in attempts),
        beforeKill=any(a["end"] <= kill_at for a in ok),
        afterRestart=any(a["start"] >= restart_at for a in ok),
        retried=any(a["user"] in interrupted and a["start"] >= max(interrupted[a["user"]], restart_at) for a in ok),
        disconnected=bool(interrupted),
        soldOut=last is not None and all(a["status"] == 409 and a["result"] == "SOLD_OUT" for a in attempts if a["end"] == last),
        visible=invisible == 0,
        allPurchasedExist=not missing,
    )
    return checks, missing, invisible


def audit(directory, sale, sku, quantity, attempts, kill_at, restart_at, skipped,
          dropped, reclaimed, peak, dead, expected_users):
    owners = {
        no: int(user) for no, user in rows(f"""
            SELECT o.order_no,o.user_id FROM fd_fcfs_purchase p JOIN fd_order o ON o.id=p.order_id
            WHERE p.sale_id={sale} AND p.sku_id={sku} AND p.order_no=o.order_no AND p.user_id=o.user_id
              AND p.drop_id=o.drop_id AND p.sku_id=o.sku_id AND o.source='FCFS'
        """)
    }
    live = scalar(f"""
        SELECT COUNT(*) FROM fd_fcfs_purchase p JOIN fd_order o ON p.order_id=o.id
        WHERE p.sale_id={sale} AND p.sku_id={sku} AND o.source='FCFS'
          AND o.status IN ('PENDING_PAYMENT','PAID')
    """)
    checks, missing, invisible = check_requests(attempts, owners, kill_at, restart_at, expected_users)
    refunded = {r[0] for r in rows(f"SELECT order_no FROM fd_fcfs_compensation WHERE sale_id={sale} AND status='DONE'")}
    receipt_ids = {no for no, kind in bucket_entries(sale, "receipts") if kind == "COMPENSATED"}
    reclaim_counts = Counter()
    for no, count in bucket_entries(sale, "reclaims"):
        reclaim_counts[no] += int(count)
    counts = Counter(f"{a['status']}:{a['result']}" for a in attempts)
    stock = remaining(sale, sku)
    response_counts = Counter(a["status"] for a in attempts)
    result = dict(
        quantity=quantity,
        remaining=stock,
        liveOrders=live,
        stockDiff=quantity - stock - live,
        missingOrders=len(missing),
        missingOrderNos=sorted(missing),
        compensated=len(refunded),
        compensatedOrderNos=sorted(refunded),
        compensatedRedisReceipts=sorted(receipt_ids),
        transfers=scalar(
            f"SELECT COUNT(*) FROM fd_stock_transfer WHERE sale_id={sale} AND taken>0"
        ),
        rejections=rows(
            f"SELECT reason,COUNT(*) FROM fd_fcfs_rejection WHERE sale_id={sale} GROUP BY reason"
        ),
        manual=rows(
            f"SELECT manual_reason FROM fd_reconcile_run WHERE scope_key LIKE 'sale:{sale}:%' AND action='MANUAL'"
        ),
        reclaimed=sum(reclaim_counts.values()),
        reclaimedByOrder=reclaim_counts,
        reclaimedLogEvents=reclaimed,
        confirmedSkipped=sorted(skipped),
        dropped=len(dropped),
        droppedEvents=dropped,
        statuses=counts,
        httpCounts={status: response_counts[status] for status in (0, 200, 202, 409, 503)},
        peakQueue=peak,
        deadLetters=dead,
        persistedAfterCloseSeconds=rows(
            f"SELECT TIMESTAMPDIFF(MICROSECOND,s.closes_at,MAX(p.created_at))/1000000 FROM fd_fcfs_sale s JOIN fd_fcfs_purchase p ON p.sale_id=s.id WHERE s.id={sale} GROUP BY s.closes_at"
        ),
        invisible=invisible,
    )
    checks.update(
        transferred=result["transfers"] > 0,
        compensated=bool(refunded) and receipt_ids == refunded and refunded.isdisjoint(owners),
        skipped=bool(skipped) and skipped.issubset(owners),
        dropped=bool(dropped) and set(dropped) <= refunded,
        noRejections=not result["rejections"],
        noManual=not result["manual"],
        noReclaimed=result["reclaimed"] == 0 and not reclaimed,
        reclaimLogMatches=Counter(reclaimed) == reclaim_counts,
        noDeadLetters=dead == 0,
        conserved=result["stockDiff"] == 0,
    )
    result.update(
        valid=all(checks.values()), missing=[k for k, v in checks.items() if not v]
    )
    save(directory / "audit.json", result)
    return result
