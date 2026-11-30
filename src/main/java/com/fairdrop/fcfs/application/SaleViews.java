package com.fairdrop.fcfs.application;

import com.fairdrop.common.DependencyFailures;
import com.fairdrop.draw.DrawOutcomes;
import com.fairdrop.drop.DropQueryService;
import com.fairdrop.drop.DropStatus;
import com.fairdrop.fcfs.domain.*;
import com.fairdrop.payment.application.FcfsOrders;

import org.springframework.stereotype.Service;

import java.time.*;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class SaleViews {
    private final SaleService service;
    private final SaleRepository sales;
    private final DropQueryService drops;
    private final DrawOutcomes draw;
    private final FcfsOrders orders;
    private final StockStore stock;
    private final Ledger ledger;
    private final OrderMessages messages;

    SaleViews(
            SaleService service,
            StockStore stock,
            Ledger ledger,
            OrderMessages messages,
            SaleRepository sales,
            DropQueryService drops,
            DrawOutcomes draw,
            FcfsOrders orders) {
        this.service = service;
        this.sales = sales;
        this.drops = drops;
        this.draw = draw;
        this.orders = orders;
        this.stock = stock;
        this.ledger = ledger;
        this.messages = messages;
    }

    public Map<String, Object> visible(long drop) {
        drops.requireVisible(drop);
        var now = stock.now();
        var result = new LinkedHashMap<String, Object>();
        result.put("serverTime", now);
        var sale =
                sales.history(drop).stream().filter(s -> s.status().equals("ACTIVE")).findFirst();
        if (sale.isEmpty()) return result;
        var s = sale.get();
        var skus =
                sales.skus(s.id()).stream()
                        .collect(Collectors.toMap(SaleRepository.Sku::skuId, k -> k));
        var items =
                draw.pinnedSnapshot(drop).skus().stream()
                        .map(
                                k -> {
                                    boolean sold = s.warmedAt() != null && isEmpty(s, k.id());
                                    return Map.of(
                                            "skuId",
                                            k.id(),
                                            "skuName",
                                            k.name(),
                                            "priceCents",
                                            k.priceCents(),
                                            "quantity",
                                            skus.get(k.id()).quantity(),
                                            "soldOut",
                                            sold);
                                })
                        .toList();
        result.put(
                "sale",
                Map.of(
                        "saleId",
                        s.id(),
                        "opensAt",
                        s.opensAt().atOffset(Sale.OFFSET),
                        "closesAt",
                        s.closesAt().atOffset(Sale.OFFSET),
                        "phase",
                        s.phase(now),
                        "skus",
                        items));
        return result;
    }

    private boolean isEmpty(Sale sale, long sku) {
        for (String bucket : StockBuckets.distribute(0, sale.stockBuckets(), 0).keySet()) {
            Long left = stock.remaining(sale.id(), bucket, sku);
            if (left != null && left > 0) return false;
        }
        return true;
    }

    public Map<String, Object> me(long drop, long user) {
        drops.requireVisible(drop);
        var rejected = ledger.failures(user, drop, true);
        var compensated =
                ledger.hasPurchase(user, drop)
                        ? List.<Ledger.Failure>of()
                        : ledger.failures(user, drop, false);
        if (rejected.isEmpty() && compensated.isEmpty())
            return Map.of("rejected", List.of(), "compensated", List.of());
        var names = new HashMap<Long, String>();
        draw.pinnedSnapshot(drop).skus().forEach(s -> names.put(s.id(), s.name()));
        return Map.of(
                "rejected", failures(rejected, names), "compensated", failures(compensated, names));
    }

    private List<Map<String, Object>> failures(
            List<Ledger.Failure> failures, Map<Long, String> names) {
        return failures.stream()
                .map(
                        f -> {
                            Map<String, Object> m = new LinkedHashMap<>();
                            m.put("orderNo", f.orderNo());
                            m.put("skuId", f.skuId());
                            m.put("skuName", names.get(f.skuId()));
                            m.put("acceptedAt", f.acceptedAt().atOffset(Sale.OFFSET));
                            if (f.reason() != null) m.put("reason", f.reason());
                            return m;
                        })
                .toList();
    }

    public Map<String, Object> dashboard(long drop) {
        var d = drops.requireInActiveSkin(drop);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("backfillFinished", orders.backfillFinished(drop));
        orders.backfillDeadline(drop)
                .ifPresent(t -> result.put("backfillDeadline", t.atOffset(Sale.OFFSET)));
        result.put(
                "sellable",
                d.getStatus() == DropStatus.DRAWN ? service.quantities(drop) : List.of());
        result.put("sales", sales.history(drop).stream().map(this::admin).toList());
        return result;
    }

    public Map<String, Object> admin(Sale s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("saleId", s.id());
        m.put("status", s.status());
        m.put("phase", s.phase(drops.now().toInstant(Sale.OFFSET)));
        m.put("opensAt", s.opensAt().atOffset(Sale.OFFSET));
        m.put("closesAt", s.closesAt().atOffset(Sale.OFFSET));
        m.put("stockBuckets", s.stockBuckets());
        m.put("poolPercent", s.poolPercent());
        if (s.warmedAt() != null) m.put("warmedAt", s.warmedAt().atOffset(Sale.OFFSET));
        if (s.settledAt() != null) m.put("settledAt", s.settledAt().atOffset(Sale.OFFSET));
        var buckets = sales.buckets(s.id());
        var counts = new HashMap<Long, Map<String, Long>>();
        boolean redis = true;
        try {
            for (int i = 0; i < s.stockBuckets(); i++)
                for (var e : stock.scan(s, "" + i))
                    counts.computeIfAbsent(e.order().skuId(), k -> new HashMap<>())
                            .merge(e.state(), 1L, Long::sum);
        } catch (RuntimeException e) {
            if (DependencyFailures.classify(e).isEmpty()) throw e;
            redis = false;
        }
        var facts = ledger.facts(s.id());
        var live = orders.liveOrderNumbers(s.dropId());
        var items = new ArrayList<Object>();
        for (var k : sales.skus(s.id())) {
            var bins = new ArrayList<Object>();
            for (var b : buckets)
                if (b.skuId() == k.skuId()) {
                    Map<String, Object> bin = new LinkedHashMap<>();
                    bin.put("stockBucket", b.stockBucket());
                    bin.put("initial", b.initialStock());
                    if (redis) {
                        try {
                            var left = stock.remaining(s.id(), b.stockBucket(), k.skuId());
                            if (left != null) bin.put("remaining", left);
                        } catch (RuntimeException e) {
                            if (DependencyFailures.classify(e).isEmpty()) throw e;
                            redis = false;
                        }
                    }
                    bins.add(bin);
                }
            var c = counts.getOrDefault(k.skuId(), Map.of());
            items.add(
                    Map.of(
                            "skuId",
                            k.skuId(),
                            "restockQty",
                            k.restockQty(),
                            "quantity",
                            k.quantity(),
                            "buckets",
                            bins,
                            "reservations",
                            Map.of(
                                    "reserved",
                                    c.getOrDefault("R", 0L),
                                    "confirmed",
                                    c.getOrDefault("C", 0L),
                                    "persisting",
                                    c.getOrDefault("P", 0L)),
                            "liveOrders",
                            facts.stream()
                                    .filter(
                                            f ->
                                                    f.skuId() == k.skuId()
                                                            && live.contains(f.orderNo()))
                                    .count()));
        }
        m.put("skus", items);
        m.put(
                "transfers",
                Map.of(
                        "started",
                        sales.transfers(s.id(), "STARTED"),
                        "done",
                        sales.transfers(s.id(), "DONE")));
        if (s.status().equals("ACTIVE"))
            ledger.blocked(s.id()).ifPresent(reason -> m.put("settleBlockedBy", reason));
        m.put("deadLetters", messages.deadLetters());
        m.put(
                "reconcileRuns",
                ledger.audits(s.id()).stream()
                        .map(
                                a ->
                                        Map.of(
                                                "action",
                                                a.action(),
                                                "skuId",
                                                a.skuId(),
                                                "diff",
                                                a.diff(),
                                                "createdAt",
                                                a.createdAt().atOffset(Sale.OFFSET),
                                                "reason",
                                                Objects.toString(a.reason(), "")))
                        .toList());
        return m;
    }

    public void cancel(long id) {
        var s = service.requireActive(id);
        sales.cancel(id);
        try {
            stock.cancel(s);
        } catch (RuntimeException e) {
            if (DependencyFailures.classify(e).isEmpty()) throw e;
        }
    }
}
