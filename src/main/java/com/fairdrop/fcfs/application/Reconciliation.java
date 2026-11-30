package com.fairdrop.fcfs.application;

import com.fairdrop.fcfs.domain.*;
import com.fairdrop.payment.application.FcfsOrders;

import io.micrometer.core.instrument.MeterRegistry;

import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.*;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class Reconciliation {
    private final SaleRepository sales;
    private final Ledger ledger;
    private final StockStore stock;
    private final Transfers transfers;
    private final RedisRecovery recovery;
    private final MeterRegistry metrics;
    private final Duration grace, settleAfter, timeout;
    private final TransactionTemplate tx;
    private final FcfsOrders orders;
    private final Set<Long> diffLastRound = new HashSet<>();

    Reconciliation(
            SaleRepository sales,
            Ledger ledger,
            StockStore stock,
            Transfers transfers,
            RedisRecovery recovery,
            MeterRegistry metrics,
            TransactionTemplate tx,
            FcfsOrders orders,
            FcfsProperties props) {
        this.sales = sales;
        this.ledger = ledger;
        this.stock = stock;
        this.transfers = transfers;
        this.recovery = recovery;
        this.metrics = metrics;
        this.grace = props.reserveGrace();
        this.settleAfter = props.settleAfter();
        this.timeout = props.settleTimeout();
        this.tx = tx;
        this.orders = orders;
    }

    public record Result(int transfersFinished, int compensated, int manual) {}

    public synchronized Result run(Sale sale) {
        try {
            return reconcile(sale);
        } catch (RuntimeException e) {
            recovery.observe(e);
            throw e;
        }
    }

    private Result reconcile(Sale s) {
        if (s.cancelledAt() != null) stock.cancel(s);
        int finished = 0, compensated = 0, manual = 0;
        for (var t : sales.stalled(s.id())) {
            transfers.finish(t);
            finished++;
        }
        var now = stock.now();
        Boolean defer = null;
        var restored = new LinkedHashMap<Long, List<String>>();
        for (int i = 0; i < s.stockBuckets(); i++)
            for (var entry : stock.scan(s, "" + i)) {
                var r = entry.order();
                var state = entry.state();
                long age = now.toEpochMilli() - r.acceptedAtMs();
                if (age < (state.equals("P") ? 300000 : grace.toMillis())) continue;
                if (ledger.purchased(r.orderNo())) {
                    if (!state.equals("P")
                            && List.of("R", "C").contains(stock.transition(r, "reclaim", 0))) {
                        ledger.redisLoss(r, "CLAIM_LOST");
                        metrics.counter("fcfs.reconcile.reclaimed").increment();
                        manual++;
                    }
                    continue;
                }
                String reason = ledger.rejection(r.orderNo());
                if (reason != null) {
                    if (!reason.equals("RESERVATION_LOST")) stock.transition(r, reason, 0);
                    continue;
                }
                if (state.equals("P")) {
                    ledger.audit(s.id(), r.skuId(), "MANUAL", "PERSIST_MISSING", r.orderNo(), 1, 0);
                    manual++;
                    continue;
                }
                if (state.equals("C")) {
                    metrics.counter("fcfs.reconcile.confirmed_skipped").increment();
                    org.slf4j.LoggerFactory.getLogger(Reconciliation.class)
                            .debug("FCFS_SKIP {} {}", s.id(), r.orderNo());
                    continue;
                }
                if (defer == null) defer = recovery.defer();
                if (defer) continue;
                ledger.compensate(r);
                String result = stock.transition(r, "compensate", grace.toMillis());
                if (result.equals("DONE")) {
                    restored.computeIfAbsent(r.skuId(), k -> new ArrayList<>()).add(r.orderNo());
                    compensated++;
                } else if (!result.equals("MISSING")) ledger.forgetCompensation(r.orderNo());
            }
        restored.forEach((sku, numbers) -> ledger.compensationRun(s.id(), sku, numbers));
        if (s.warmedAt() != null && s.phase(now).equals("UPCOMING")) {
            for (var sku : sales.skus(s.id())) {
                long remaining = remaining(s, sku.skuId());
                if (remaining != sku.quantity() && s.phase(stock.now()).equals("UPCOMING")) {
                    ledger.audit(
                            s.id(),
                            sku.skuId(),
                            "MANUAL",
                            "STOCK_DIFF",
                            "",
                            sku.quantity(),
                            remaining);
                    manual++;
                }
            }
        }
        return new Result(finished, compensated, manual);
    }

    long remaining(Sale s, long sku) {
        long sum = 0;
        for (String b : StockBuckets.distribute(0, s.stockBuckets(), 0).keySet())
            sum += Objects.requireNonNullElse(stock.remaining(s.id(), b, sku), 0L);
        return sum;
    }

    record Snapshot(
            List<Ledger.OrderFact> facts, Set<String> live, List<SaleRepository.Sku> skus) {}

    public synchronized void settle(Sale s) {
        Instant now = stock.now(), end = s.end().toInstant(Sale.OFFSET);
        if (now.isBefore(end.plus(settleAfter))) return;
        run(s);
        var images =
                StockBuckets.distribute(0, s.stockBuckets(), 0).keySet().stream()
                        .map(b -> stock.snapshot(s, b))
                        .toList();
        var snapshot =
                tx.execute(
                        status ->
                                new Snapshot(
                                        ledger.facts(s.id()),
                                        orders.liveOrderNumbers(s.dropId()),
                                        sales.skus(s.id())));
        Set<String> purchased =
                snapshot.facts().stream()
                        .map(Ledger.OrderFact::orderNo)
                        .collect(Collectors.toSet());
        var persisting = new HashMap<Long, Set<String>>();
        String blocked = "";
        if (sales.transfers(s.id(), "STARTED") > 0) blocked = "TRANSFER_STARTED";
        if (snapshot.facts().stream()
                .anyMatch(f -> "NEW".equals(f.returnState()) || "COUNTED".equals(f.returnState())))
            blocked = "RETURN_PENDING";
        for (var image : images)
            for (var e : image.reservations()) {
                if (!e.state().equals("P") || !purchased.contains(e.order().orderNo()))
                    blocked = "RESERVATION_PENDING";
                persisting
                        .computeIfAbsent(e.order().skuId(), k -> new HashSet<>())
                        .add(e.order().orderNo());
            }
        if (!blocked.isEmpty()) {
            diffLastRound.remove(s.id());
            if (!now.isBefore(end.plus(timeout)))
                for (var sku : snapshot.skus())
                    ledger.audit(s.id(), sku.skuId(), "MANUAL", "SETTLE_BLOCKED", blocked, 0, 0);
            return;
        }
        var differences = new HashMap<Long, OrderBalance>();
        for (var sku : snapshot.skus()) {
            var balance =
                    OrderBalance.compare(
                            sku.skuId(),
                            sku.sold(),
                            snapshot.facts(),
                            snapshot.live(),
                            persisting.getOrDefault(sku.skuId(), Set.of()));
            if (!balance.matches()) differences.put(sku.skuId(), balance);
        }
        if (!differences.isEmpty() && diffLastRound.add(s.id())) return;
        var totals = new HashMap<Long, Long>();
        for (var sku : snapshot.skus())
            totals.put(
                    sku.skuId(),
                    images.stream()
                                    .mapToLong(b -> b.remaining().getOrDefault(sku.skuId(), 0L))
                                    .sum()
                            + persisting.getOrDefault(sku.skuId(), Set.of()).size());
        tx.executeWithoutResult(
                status -> {
                    if (!sales.settle(s.id())) return;
                    for (var sku : snapshot.skus()) {
                        long id = sku.skuId(), expected = sku.quantity(), actual = totals.get(id);
                        var diff = differences.get(id);
                        if (diff != null) {
                            if (diff.differentOrders().isEmpty())
                                ledger.audit(
                                        s.id(),
                                        id,
                                        "MANUAL",
                                        "ORDER_DIFF",
                                        "",
                                        diff.expected(),
                                        diff.actual());
                            for (var no : diff.differentOrders())
                                ledger.audit(
                                        s.id(),
                                        id,
                                        "MANUAL",
                                        "ORDER_DIFF",
                                        no,
                                        diff.expected(),
                                        diff.actual());
                        }
                        if (expected != actual)
                            ledger.audit(s.id(), id, "MANUAL", "STOCK_DIFF", "", expected, actual);
                        var buckets =
                                images.stream()
                                        .map(
                                                b ->
                                                        new Ledger.BucketCount(
                                                                b.stockBucket(),
                                                                b.remaining().getOrDefault(id, 0L),
                                                                b.reservations().stream()
                                                                        .filter(
                                                                                e ->
                                                                                        e.order()
                                                                                                        .skuId()
                                                                                                == id)
                                                                        .count()))
                                        .toList();
                        ledger.settled(s.id(), id, expected, actual, buckets);
                    }
                });
        diffLastRound.remove(s.id());
    }
}
