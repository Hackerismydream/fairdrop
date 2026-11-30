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
    private final FcfsOrders payment;
    private final TransactionTemplate tx;
    private final MeterRegistry metrics;
    private final SaleRepository sales;
    private static final Logger log = LoggerFactory.getLogger(FcfsOrderWriter.class);

    FcfsOrderWriter(
            StockStore stock,
            Ledger ledger,
            FcfsOrders payment,
            TransactionTemplate tx,
            MeterRegistry metrics,
            SaleRepository sales) {
        this.stock = stock;
        this.ledger = ledger;
        this.payment = payment;
        this.tx = tx;
        this.metrics = metrics;
        this.sales = sales;
    }

    static class Oversold extends RuntimeException {}

    public void handle(Reservation r) {
        if (stock.transition(r, "claim", 0).equals("MISSING")) {
            if (ledger.purchased(r.orderNo())) return;
            if (ledger.compensated(r.orderNo())) {
                metrics.counter("fcfs.order.dropped").increment();
                log.debug("FCFS_DROP {} {}", r.saleId(), r.orderNo());
                return;
            }
            if (ledger.rejection(r.orderNo()) == null) reject(r, "RESERVATION_LOST");
            return;
        }
        String rejected = ledger.rejection(r.orderNo());
        if (rejected == null) {
            try {
                rejected =
                        tx.execute(
                                status -> {
                                    var result =
                                            payment.create(
                                                    r.orderNo(), r.dropId(), r.userId(), r.skuId());
                                    if (result instanceof FcfsOrders.CreateResult.Created) {
                                        var created = (FcfsOrders.CreateResult.Created) result;
                                        ledger.purchase(created.orderId(), r);
                                        if (!ledger.increment(r)) throw new Oversold();
                                    }
                                    return result
                                                    instanceof
                                                    FcfsOrders.CreateResult.UserHasOtherOrder
                                            ? "HAS_ORDER"
                                            : null;
                                });
            } catch (Oversold full) {
                rejected = "OVERSOLD";
            }
        }
        if (rejected != null) reject(r, rejected);
    }

    private void reject(Reservation r, String reason) {
        tx.executeWithoutResult(
                status -> {
                    ledger.reject(r, reason);
                    ledger.audit(r.saleId(), r.skuId(), "MANUAL", "REDIS_LOSS", r.orderNo(), 0, 0);
                });
        if (!reason.equals("RESERVATION_LOST")) stock.transition(r, reason, 0);
        metrics.counter("fcfs.order.rejected", "reason", reason).increment();
    }

    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT)
    public void closed(OrderClosed e) {
        if (e.source().equals("FCFS") && ledger.enqueueReturn(e.orderId()) == 0)
            log.error("抢购订单缺少归属或已经退库 {}", e.orderId());
    }

    public void returnOnce() {
        for (var row : ledger.returns()) {
            var r = row.order();
            if (sales.sale(r.saleId()).orElseThrow().status().equals("SETTLED")) {
                ledger.advanceReturn(row.orderId(), row.status(), "SKIPPED");
                continue;
            }
            if (row.status().equals("NEW")) {
                boolean counted =
                        Boolean.TRUE.equals(
                                tx.execute(
                                        s -> {
                                            if (!ledger.advanceReturn(
                                                    row.orderId(), "NEW", "COUNTED")) return false;
                                            if (ledger.decrement(r) != 1)
                                                throw new IllegalStateException("关单退库的 sold 为零");
                                            return true;
                                        }));
                if (!counted) continue;
            }
            stock.transition(r, "return", 0);
            ledger.advanceReturn(row.orderId(), "COUNTED", "DONE");
        }
    }
}
