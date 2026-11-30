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
        boolean active = sales.lockActive(r.saleId(), false);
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
                            sales.lockActive(r.saleId(), true);
                            if (ledger.purchased(r.orderNo())) return null;
                            if (ledger.compensationStatus(r.orderNo()) != null)
                                return "COMPENSATION_PENDING";
                            ledger.reject(r, reason);
                            ledger.redisLoss(r, cause);
                            return reason;
                        });
        if (reason.equals(resolved)) {
            if (!reason.equals("RESERVATION_LOST")) stock.transition(r, reason, 0);
            metrics.counter("fcfs.order.rejected", "reason", reason).increment();
            return null;
        }
        return resolved;
    }

    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT)
    public void closed(OrderClosed e) {
        if (e.source().equals("FCFS") && !ledger.enqueueReturn(e.orderId()))
            log.error("抢购订单缺少场次归属 {}", e.orderId());
    }

    public void returnOnce() {
        for (var row : ledger.returns()) {
            var r = row.order();
            if (row.status().equals("NEW")) {
                boolean counted =
                        Boolean.TRUE.equals(
                                tx.execute(
                                        s -> {
                                            if (!sales.lockActive(r.saleId(), false)) {
                                                ledger.advanceReturn(
                                                        row.orderId(), "NEW", "SKIPPED");
                                                return false;
                                            }
                                            if (!ledger.advanceReturn(
                                                    row.orderId(), "NEW", "COUNTED")) return false;
                                            if (ledger.decrement(r) != 1)
                                                throw new IllegalStateException("关单退库的 sold 为零");
                                            return true;
                                        }));
                if (!counted) continue;
            }
            tx.executeWithoutResult(
                    status -> {
                        if (!sales.lockActive(r.saleId(), false)) {
                            ledger.advanceReturn(row.orderId(), "COUNTED", "SKIPPED");
                            return;
                        }
                        if (!ledger.returnCounted(row.orderId())) return;
                        String result = stock.transition(r, "return", 0);
                        if ("DONE".equals(result) || "REPLAY".equals(result)) {
                            ledger.advanceReturn(row.orderId(), "COUNTED", "DONE");
                        } else {
                            ledger.audit(
                                    r.saleId(),
                                    r.skuId(),
                                    "MANUAL",
                                    "RETURN_UNKNOWN",
                                    r.orderNo(),
                                    1,
                                    0);
                        }
                    });
        }
    }
}
