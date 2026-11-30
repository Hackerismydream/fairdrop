package com.fairdrop.fcfs.application;

import com.fairdrop.fcfs.domain.*;
import com.fairdrop.payment.application.FcfsOrders;
import com.fairdrop.payment.domain.OrderClosed;

import io.micrometer.core.instrument.MeterRegistry;

import org.slf4j.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.*;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class FcfsOrderWriter {
    private final StockStore stock;
    private final Ledger ledger;
    private final Compensations compensations;
    private final FcfsOrders payment;
    private final TransactionTemplate tx;
    private final MeterRegistry metrics;
    private final SaleRepository sales;
    private static final Logger log = LoggerFactory.getLogger(FcfsOrderWriter.class);

    FcfsOrderWriter(
            StockStore stock,
            Ledger ledger,
            Compensations compensations,
            FcfsOrders payment,
            TransactionTemplate tx,
            MeterRegistry metrics,
            SaleRepository sales) {
        this.stock = stock;
        this.ledger = ledger;
        this.compensations = compensations;
        this.payment = payment;
        this.tx = tx;
        this.metrics = metrics;
        this.sales = sales;
    }

    static class Oversold extends RuntimeException {}

    public void handle(Reservation r) {
        if (ledger.compensationStatus(r.orderNo()) != null && compensationStops(r)) return;
        boolean claimed = !stock.transition(r, "claim", 0).equals("MISSING");
        String outcome;
        do {
            try {
                outcome = tx.execute(status -> persist(r, claimed));
            } catch (Oversold full) {
                outcome = "OVERSOLD";
            }
            if (outcome != null && !outcome.equals("COMPENSATION_PENDING")) {
                outcome = reject(r, outcome);
            }
            if ("COMPENSATION_PENDING".equals(outcome) && compensationStops(r)) return;
        } while ("COMPENSATION_PENDING".equals(outcome));
    }

    private boolean compensationStops(Reservation r) {
        var decision = compensations.resolve(r);
        if (decision == Compensations.Decision.PROCEED) return false;
        if (decision != Compensations.Decision.UNKNOWN) {
            metrics.counter("fcfs.order.dropped").increment();
            log.debug("FCFS_DROP {} {}", r.saleId(), r.orderNo());
        }
        return true;
    }

    private String persist(Reservation r, boolean claimed) {
        boolean active = sales.lockActive(r.saleId(), SaleRepository.LockMode.SHARED);
        if (ledger.purchased(r.orderNo())) return null;
        if (ledger.compensationStatus(r.orderNo()) != null) return "COMPENSATION_PENDING";
        String reason = ledger.rejection(r.orderNo());
        if (reason != null) return reason;
        if (!active) return "SETTLED_BEFORE_PURCHASE";
        if (!claimed) return "RESERVATION_LOST";
        var result = payment.create(r.orderNo(), r.dropId(), r.userId(), r.skuId());
        if (result instanceof FcfsOrders.CreateResult.Created created) {
            ledger.purchase(created.orderId(), r);
            if (!ledger.increment(r)) throw new Oversold();
        }
        return result instanceof FcfsOrders.CreateResult.UserHasOtherOrder ? "HAS_ORDER" : null;
    }

    private String reject(Reservation r, String cause) {
        String reason = cause.equals("SETTLED_BEFORE_PURCHASE") ? "RESERVATION_LOST" : cause;
        String resolved =
                tx.execute(
                        status -> {
                            sales.lockActive(r.saleId(), SaleRepository.LockMode.EXCLUSIVE);
                            if (ledger.purchased(r.orderNo())) return null;
                            if (ledger.compensationStatus(r.orderNo()) != null)
                                return "COMPENSATION_PENDING";
                            String previous = ledger.rejection(r.orderNo());
                            if (previous != null) return previous;
                            ledger.reject(r, reason);
                            ledger.redisLoss(r, cause);
                            return reason;
                        });
        if (resolved == null || resolved.equals("COMPENSATION_PENDING")) return resolved;
        if (!resolved.equals("RESERVATION_LOST")) stock.transition(r, resolved, 0);
        metrics.counter("fcfs.order.rejected", "reason", resolved).increment();
        return null;
    }

    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT)
    public void closed(OrderClosed e) {
        if (e.source().equals("FCFS") && !ledger.enqueueReturn(e.orderId()))
            log.error("抢购订单缺少场次归属 {}", e.orderId());
    }

    public void returnOnce() {
        // 人工核对可以长期保持 COUNTED。以本轮开始时的最大单号为界，继续处理它们后面的归还。
        long through = ledger.lastPendingReturnId();
        long after = 0;
        while (after < through) {
            var rows = ledger.returns(after, through);
            if (rows.isEmpty()) break;
            for (var row : rows) {
                if (row.status().equals("NEW")
                        && !Boolean.TRUE.equals(tx.execute(status -> countReturn(row)))) continue;
                tx.executeWithoutResult(status -> creditReturn(row));
            }
            after = rows.get(rows.size() - 1).orderId();
        }
    }

    private boolean countReturn(Ledger.Return row) {
        var order = row.order();
        if (!sales.lockActive(order.saleId(), SaleRepository.LockMode.SHARED)) {
            ledger.advanceReturn(row.orderId(), "NEW", "SKIPPED");
            return false;
        }
        if (!ledger.advanceReturn(row.orderId(), "NEW", "COUNTED")) return false;
        if (ledger.decrement(order) != 1) throw new IllegalStateException("关单退库的 sold 为零");
        return true;
    }

    private void creditReturn(Ledger.Return row) {
        var order = row.order();
        if (!sales.lockActive(order.saleId(), SaleRepository.LockMode.SHARED)) {
            ledger.advanceReturn(row.orderId(), "COUNTED", "SKIPPED");
            return;
        }
        if (!ledger.lockCountedReturn(row.orderId())) return;
        String result = stock.transition(order, "return", 0);
        if ("DONE".equals(result) || "REPLAY".equals(result)) {
            ledger.advanceReturn(row.orderId(), "COUNTED", "DONE");
        } else {
            ledger.audit(
                    order.saleId(),
                    order.skuId(),
                    "MANUAL",
                    "RETURN_UNKNOWN",
                    order.orderNo(),
                    1,
                    0);
        }
    }
}
