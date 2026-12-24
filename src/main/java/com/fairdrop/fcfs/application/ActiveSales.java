package com.fairdrop.fcfs.application;

import com.fairdrop.common.BizException;
import com.fairdrop.common.DependencyFailures;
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
    private final Object publication = new Object();
    private volatile Map<Long, Sale> byDrop;
    private volatile Map<Long, Set<Long>> availableBySale = Map.of();

    ActiveSales(
            SaleRepository sales, DropQueryService drops, StockStore stock, FcfsOrders payment) {
        this.sales = sales;
        this.drops = drops;
        this.stock = stock;
        this.payment = payment;
    }

    @org.springframework.context.event.EventListener(
            org.springframework.boot.context.event.ApplicationReadyEvent.class)
    public synchronized void refresh() {
        var current = loadSales(byDrop);
        var available = new HashMap<Long, Set<Long>>();
        for (var sale : current.values()) {
            if (sale.warmedAt() == null) continue;
            try {
                available.put(sale.id(), stock.availableSkus(sale));
            } catch (RuntimeException e) {
                if (DependencyFailures.classify(e).isEmpty()) throw e;
                // 可售提示可沿用上一秒的快照。购买时仍由 Redis 脚本在本桶实时判断。
                if (availableBySale.containsKey(sale.id()))
                    available.put(sale.id(), availableBySale.get(sale.id()));
            }
        }
        availableBySale = Map.copyOf(available);
    }

    private Map<Long, Sale> listedSales() {
        var rows = sales.active();
        var scope = drops.statusesInActiveSkin(rows.stream().map(Sale::dropId).toList());
        return rows.stream()
                .filter(s -> scope.containsKey(s.dropId()))
                .collect(Collectors.toUnmodifiableMap(Sale::dropId, s -> s));
    }

    private Map<Long, Sale> loadSales(Map<Long, Sale> previous) {
        // 冷读可能已持有订单事务的 JDBC 连接，不能等待正在借连接的刷新线程。
        var loaded = listedSales();
        synchronized (publication) {
            if (byDrop == previous) byDrop = loaded;
            return byDrop;
        }
    }

    public boolean soldOut(Sale sale, long sku) {
        var available = availableBySale.get(sale.id());
        return available != null && !available.contains(sku);
    }

    public Collection<Sale> all() {
        var current = byDrop;
        return (current == null ? loadSales(null) : current).values();
    }

    public Sale get(long drop) {
        var current = byDrop;
        if (current == null) throw BizException.serviceBusy();
        return current.get(drop);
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
