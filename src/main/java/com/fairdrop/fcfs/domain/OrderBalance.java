package com.fairdrop.fcfs.domain;

import java.util.*;

/** 对同一数据库快照投影出 Redis 应保留的 P，以及 MySQL 尚未扣回的 sold。 */
public record OrderBalance(Set<String> differentOrders, long expected, long actual) {
    public static OrderBalance compare(
            long sku,
            long sold,
            List<Ledger.OrderFact> facts,
            Set<String> live,
            Set<String> persisting) {
        var expectedOrders = new HashSet<String>();
        long expectedSold = 0;
        for (var order : facts) {
            if (order.skuId() != sku) continue;
            boolean countsAsSold =
                    live.contains(order.orderNo()) || "NEW".equals(order.returnState());
            if (countsAsSold) expectedSold++;
            if (countsAsSold || "COUNTED".equals(order.returnState()))
                expectedOrders.add(order.orderNo());
        }
        var differences = new HashSet<>(expectedOrders);
        for (var no : persisting) if (!differences.remove(no)) differences.add(no);
        if (differences.isEmpty()) return new OrderBalance(Set.of(), expectedSold, sold);
        return new OrderBalance(Set.copyOf(differences), expectedOrders.size(), persisting.size());
    }

    public boolean matches() {
        return differentOrders.isEmpty() && expected == actual;
    }
}
