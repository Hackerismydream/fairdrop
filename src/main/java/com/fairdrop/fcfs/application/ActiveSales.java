package com.fairdrop.fcfs.application;

import com.fairdrop.drop.DropQueryService;
import com.fairdrop.fcfs.domain.*;
import com.fairdrop.payment.application.*;

import org.springframework.stereotype.Service;

import java.time.*;
import java.util.*;
import java.util.stream.*;

@Service
public class ActiveSales {
    private final SaleRepository sales;
    private final DropQueryService drops;
    private final StockStore stock;
    private final FcfsOrders payment;
    private volatile Map<Long, Sale> byDrop = Map.of();

    ActiveSales(
            SaleRepository sales, DropQueryService drops, StockStore stock, FcfsOrders payment) {
        this.sales = sales;
        this.drops = drops;
        this.stock = stock;
        this.payment = payment;
    }

    @org.springframework.context.event.EventListener(
            org.springframework.boot.context.event.ApplicationReadyEvent.class)
    public void refresh() {
        var rows = sales.active();
        var scope = drops.statusesInActiveSkin(rows.stream().map(Sale::dropId).toList());
        byDrop =
                rows.stream()
                        .filter(s -> scope.containsKey(s.dropId()))
                        .collect(Collectors.toUnmodifiableMap(Sale::dropId, s -> s));
        var available = new HashMap<Long, Set<Long>>();
        for (var sale : byDrop.values()) {
            if (sale.warmedAt() != null) available.put(sale.id(), stock.availableSkus(sale));
        }
        availableBySale = Map.copyOf(available);
    }

    private volatile Map<Long, Set<Long>> availableBySale = Map.of();

    public boolean soldOut(Sale sale, long sku) {
        var available = availableBySale.get(sale.id());
        return available != null && !available.contains(sku);
    }

    public Collection<Sale> all() {
        return byDrop.values();
    }

    public Sale get(long drop) {
        return byDrop.get(drop);
    }

    public void warmOnce() {
        for (var s : all()) if (s.warmedAt() == null) warm(s);
    }

    public void warm(Sale s) {
        var counts = new LinkedHashMap<String, Map<Long, Long>>();
        for (var b : sales.buckets(s.id()))
            counts.computeIfAbsent(b.stockBucket(), k -> new LinkedHashMap<>())
                    .put(b.skuId(), b.initialStock());
        var users =
                payment.usersWithOrders(s.dropId()).stream()
                        .collect(Collectors.groupingBy(s::bucket));
        stock.warm(s, "pool", counts.get("pool"), List.of());
        for (int i = 0; i < s.stockBuckets(); i++)
            stock.warm(s, "" + i, counts.get("" + i), users.getOrDefault("" + i, List.of()));
        sales.warmed(s.id());
    }
}
