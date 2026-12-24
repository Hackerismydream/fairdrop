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
    private final ActiveSales active;
    private final SaleRepository sales;
    private final DropQueryService drops;
    private final DrawOutcomes draw;
    private final FcfsOrders orders;
    private final StockStore stock;
    private final Ledger ledger;
    private final OrderMessages messages;

    SaleViews(
            SaleService service,
            ActiveSales active,
            StockStore stock,
            Ledger ledger,
            OrderMessages messages,
            SaleRepository sales,
            DropQueryService drops,
            DrawOutcomes draw,
            FcfsOrders orders) {
        this.service = service;
        this.active = active;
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
                                    boolean sold = active.soldOut(s, k.id());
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

    public record Dashboard(
            boolean backfillFinished,
            LocalDateTime deadline,
            boolean missingPrice,
            List<SaleService.Stock> sellable,
            List<AdminSale> sales) {}

    public record Bucket(SaleRepository.Bucket allocation, Long remaining) {}

    public record AdminSku(
            SaleRepository.Sku allocation,
            List<Bucket> buckets,
            Map<String, Long> reservations,
            long liveOrders) {}

    public record AdminSale(
            Sale sale,
            String phase,
            List<AdminSku> skus,
            long started,
            long done,
            String blockedBy,
            Integer deadLetters,
            List<Ledger.ManualItem> manual,
            List<Ledger.Audit> runs) {}

    public Dashboard dashboard(long drop) {
        boolean drawn = drops.requireInActiveSkin(drop).getStatus() == DropStatus.DRAWN;
        var history = sales.history(drop);
        Integer deadLetters = history.isEmpty() ? null : messages.deadLetters();
        return new Dashboard(
                orders.backfillFinished(drop),
                orders.backfillDeadline(drop).orElse(null),
                drawn && draw.pinnedSnapshot(drop).schemaVersion() == 1,
                drawn ? service.quantities(drop) : List.of(),
                history.stream().map(s -> admin(s, deadLetters)).toList());
    }

    public AdminSale admin(Sale s) {
        return admin(s, messages.deadLetters());
    }

    private AdminSale admin(Sale s, Integer deadLetters) {
        var counts = reservationCounts(s);
        var buckets = sales.buckets(s.id());
        var facts = ledger.facts(s.id());
        var live = orders.liveOrderNumbers(s.dropId());
        var items = new ArrayList<AdminSku>();
        boolean readable = counts != null;
        for (var sku : sales.skus(s.id())) {
            var bins = new ArrayList<Bucket>();
            for (var bucket : buckets) {
                if (bucket.skuId() != sku.skuId()) continue;
                Long left = null;
                if (readable) {
                    try {
                        left = stock.remaining(s.id(), bucket.stockBucket(), sku.skuId());
                    } catch (RuntimeException e) {
                        if (DependencyFailures.classify(e).isEmpty()) throw e;
                        readable = false;
                    }
                }
                bins.add(new Bucket(bucket, left));
            }
            long purchased =
                    facts.stream()
                            .filter(f -> f.skuId() == sku.skuId() && live.contains(f.orderNo()))
                            .count();
            items.add(
                    new AdminSku(
                            sku,
                            bins,
                            counts == null ? null : counts.getOrDefault(sku.skuId(), Map.of()),
                            purchased));
        }
        return new AdminSale(
                s,
                s.phase(drops.now().toInstant(Sale.OFFSET)),
                items,
                sales.transfers(s.id(), "STARTED"),
                sales.transfers(s.id(), "DONE"),
                s.status().equals("ACTIVE") ? ledger.blocked(s.id()).orElse(null) : null,
                deadLetters,
                ledger.manualItems(s.id()),
                ledger.audits(s.id()));
    }

    private Map<Long, Map<String, Long>> reservationCounts(Sale s) {
        var counts = new HashMap<Long, Map<String, Long>>();
        try {
            for (int i = 0; i < s.stockBuckets(); i++)
                for (var entry : stock.scan(s, Integer.toString(i)))
                    counts.computeIfAbsent(entry.order().skuId(), k -> new HashMap<>())
                            .merge(entry.state(), 1L, Long::sum);
        } catch (RuntimeException e) {
            if (DependencyFailures.classify(e).isEmpty()) throw e;
            return null;
        }
        return counts;
    }

    public void cancel(long id) {
        var s = service.requireActive(id);
        if (!sales.cancel(id)) service.requireActive(id);
        try {
            stock.cancel(s);
        } catch (RuntimeException e) {
            if (DependencyFailures.classify(e).isEmpty()) throw e;
        }
    }
}
