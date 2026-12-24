"""串联同一场次的一笔真实发布确认、原桶退还和迟到投递。"""

from datetime import datetime
import json
import subprocess

from audit_payment import rows, save


def assess(evidence):
    try:
        return _checks(evidence)
    except (KeyError, TypeError, ValueError):
        return {"completeEvidence": False}


def _checks(evidence):
    ack = evidence["confirmed"]
    order = ack["order"]
    no, user = order["orderNo"], order["userId"]
    before, delivery = evidence["beforeKill"], evidence["delivery"]
    confirms = evidence["brokerConfirms"]
    payments = evidence["finalBuyerOrders"]
    db = evidence["compensation"]
    kill, restart = evidence["killMs"], evidence["restartMs"]
    return dict(
        scope=(order["saleId"], order["skuId"]) == (evidence["sale"], evidence["sku"]),
        realRoutedConfirm=len(confirms) == 1 and all(
            c["user"] == user and c["ack"] and not c["returned"] and c["correlationId"]
            and c["queue"] == "fairdrop.fcfs-order.bench" and c["ms"] <= ack["confirmedMs"]
            for c in confirms
        ),
        heldAtKill=(before["sale"], before["user"], before["bucket"]) == (order["saleId"], user, order["stockBucket"])
            and before["reservation"] == [no, str(order["skuId"]), "R", str(order["acceptedAtMs"])]
            and ack["confirmedMs"] <= before["checkedMs"] <= kill and before["remaining"] <= evidence["quantity"] * .6,
        buyerInterrupted=any(a["status"] == 0 and a["start"] * 1000 <= kill and a["end"] * 1000 >= kill
                             for a in evidence["buyerAttempts"]),
        originalBucketRefund=db == [str(user), str(order["dropId"]), str(order["skuId"]), order["stockBucket"], "DONE"]
            and evidence["redisReceipt"] == "COMPENSATED",
        deliveredAfterRecovery=delivery.get("messageId") == no and delivery.get("queue") == "fairdrop.fcfs-order.bench"
            and delivery.get("compensated") is True and restart <= delivery["receivedMs"] <= delivery["releasedMs"],
        consumerDropped=bool(evidence["dropEventMs"]) and bool(delivery)
            and all(at >= delivery["releasedMs"] for at in evidence["dropEventMs"]),
        noOldPaymentOrder=evidence["oldPaymentCount"] == 0,
        replacementOwnership=all(r[0] == r[2] != no and r[1] == r[3] == str(user)
            and r[4] == r[5] == str(order["skuId"]) and r[6] == r[7] == str(order["dropId"]) and r[8] == "FCFS"
            for r in payments) and all(any(r[0] == a["orderNo"] for r in payments)
            for a in evidence["buyerAttempts"] if a["status"] == 200),
    )


def audit_confirmed_message(directory, boundary, sale, sku, quantity, attempts, kill_at, restart_at):
    def read(name):
        path = boundary / name
        return json.loads(path.read_text()) if path.exists() else {}

    confirmed = read("confirmed.json")
    order = confirmed["order"]
    no, user = order["orderNo"], int(order["userId"])
    confirms, dropped = [], []
    for line in (directory / "app.log").read_text().splitlines():
        if " FCFS_BROKER_CONFIRM " in line:
            fields = line.split(" FCFS_BROKER_CONFIRM ", 1)[1].split()
            if len(fields) != 7 or (fields[0], fields[2]) != (str(sale), no):
                continue
            confirms.append(dict(ms=log_millis(line), user=int(fields[1]), correlationId=fields[3],
                                 queue=fields[4], ack=fields[5] == "true", returned=fields[6] != "false"))
        elif line.endswith(f" FCFS_DROP {sale} {no}"):
            dropped.append(log_millis(line))

    refunded = rows(f"""SELECT order_no,user_id,drop_id,sku_id,stock_bucket,status
                         FROM fd_fcfs_compensation WHERE sale_id={sale} AND user_id={user}""")
    payments = rows(f"""SELECT p.order_no,p.user_id,o.order_no,o.user_id,p.sku_id,o.sku_id,p.drop_id,o.drop_id,
                              o.source,o.status FROM fd_fcfs_purchase p LEFT JOIN fd_order o ON o.id=p.order_id
                         WHERE p.sale_id={sale} AND (p.user_id={user} OR o.user_id={user}) ORDER BY p.order_no""")
    # 直接检查旧号是否在支付表出现，包括没有 FCFS 归属行的异常订单。
    old_orders = rows(f"""SELECT o.order_no FROM fd_order o JOIN fd_fcfs_compensation c ON c.order_no=o.order_no
                           WHERE c.sale_id={sale} AND c.user_id={user}""")
    key = f"fcfs:{{{sale}:{order['stockBucket']}}}:receipts"
    receipt = subprocess.check_output(["docker", "exec", "fairdrop-redis-master-1", "redis-cli", "--raw",
                                       "-n", "2", "HGET", key, no], text=True).strip()
    evidence = dict(sale=sale, sku=sku, quantity=quantity, confirmed=confirmed, beforeKill=read("before-kill.json"),
                    delivery=read("delivery.json"), brokerConfirms=confirms, dropEventMs=dropped,
                    killMs=int(kill_at * 1000), restartMs=int(restart_at * 1000), redisReceipt=receipt,
                    buyerAttempts=[a for a in attempts if a["user"] == user], finalBuyerOrders=payments,
                    compensation=next((r[1:] for r in refunded if r[0] == no), []),
                    oldPaymentCount=sum(r[0] == no for r in old_orders))
    checks = assess(evidence)
    evidence.update(checks=checks, valid=all(checks.values()))
    save(boundary / "audit.json", evidence)
    return dict(orderNo=no, user=user, checks=checks, valid=evidence["valid"])


def log_millis(line):
    return round(datetime.fromisoformat(line.split(maxsplit=1)[0]).timestamp() * 1000)
