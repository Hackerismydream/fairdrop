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


def audit(
    directory,
    sale,
    sku,
    quantity,
    attempts,
    kill_at,
    restart_at,
    skipped,
    dropped,
    peak,
    dead,
    expected_users,
):
    orders = {
        row[0]
        for row in rows(
            f"SELECT o.order_no FROM fd_fcfs_purchase p JOIN fd_order o USING(order_no) WHERE sale_id={sale}"
        )
    }
    live = scalar(
        f"SELECT COUNT(*) FROM fd_fcfs_purchase p JOIN fd_order o USING(order_no) WHERE sale_id={sale} AND o.status IN ('PENDING_PAYMENT','PAID')"
    )
    ok = [a for a in attempts if a["status"] == 200]
    missing = {a["orderNo"] for a in ok} - orders
    disconnected = {a["user"] for a in attempts if a["status"] == 0}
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
        compensated=scalar(
            f"SELECT COUNT(*) FROM fd_fcfs_compensation WHERE sale_id={sale}"
        ),
        transfers=scalar(
            f"SELECT COUNT(*) FROM fd_stock_transfer WHERE sale_id={sale} AND taken>0"
        ),
        rejections=rows(
            f"SELECT reason,COUNT(*) FROM fd_fcfs_rejection WHERE sale_id={sale} GROUP BY reason"
        ),
        manual=rows(
            f"SELECT manual_reason FROM fd_reconcile_run WHERE scope_key LIKE 'sale:{sale}:%' AND action='MANUAL'"
        ),
        reclaimed=scalar(f"""SELECT COUNT(*) FROM fd_reconcile_run AS a JOIN JSON_TABLE(
            JSON_EXTRACT(a.detail,'$.losses.*'),'$[*]' COLUMNS (loss VARCHAR(32) PATH '$')) AS losses
            WHERE a.scope_key LIKE 'sale:{sale}:%' AND a.manual_reason='REDIS_LOSS' AND losses.loss='CLAIM_LOST'"""),
        confirmedSkipped=sorted(skipped),
        dropped=dropped,
        statuses=counts,
        httpCounts={status: response_counts[status] for status in (0, 200, 202, 409, 503)},
        peakQueue=peak,
        deadLetters=dead,
        persistedAfterCloseSeconds=rows(
            f"SELECT TIMESTAMPDIFF(MICROSECOND,s.closes_at,MAX(p.created_at))/1000000 FROM fd_fcfs_sale s JOIN fd_fcfs_purchase p ON p.sale_id=s.id WHERE s.id={sale} GROUP BY s.closes_at"
        ),
        invisible=sum(a.get("visible") is False for a in ok),
    )
    checks = dict(
        allUsersAttempted=len({a["user"] for a in attempts}) == expected_users,
        expectedResponses=all(a["status"] in (0, 200, 202, 409, 503) for a in attempts),
        beforeKill=any(a["end"] <= kill_at for a in ok),
        afterRestart=any(a["start"] >= restart_at for a in ok),
        retried=any(a["user"] in disconnected for a in ok),
        disconnected=bool(disconnected),
        soldOut=counts["409:SOLD_OUT"] > 0,
        transferred=result["transfers"] > 0,
        compensated=result["compensated"] > 0,
        skipped=bool(skipped) and skipped <= orders,
        dropped=dropped > 0,
        noRejections=not result["rejections"],
        noManual=not result["manual"],
        noReclaimed=result["reclaimed"] == 0,
        visible=result["invisible"] == 0,
        noDeadLetters=dead == 0,
        conserved=result["stockDiff"] == 0,
        allPurchasedExist=not missing,
    )
    result.update(
        valid=all(checks.values()), missing=[k for k, v in checks.items() if not v]
    )
    save(directory / "audit.json", result)
    return result
