package com.fairdrop.fcfs.application;

import com.fairdrop.common.DependencyFailures;
import com.fairdrop.fcfs.domain.*;
import com.fairdrop.payment.application.*;

import org.slf4j.*;
import org.springframework.stereotype.Service;

import java.time.*;
import java.util.*;
import java.util.stream.*;

@Service
public class FcfsPendingOrders implements PendingOrderSource {
    private final ActiveSales active;
    private final StockStore stock;
    private static final Logger log = LoggerFactory.getLogger(FcfsPendingOrders.class);

    FcfsPendingOrders(ActiveSales active, StockStore stock) {
        this.active = active;
        this.stock = stock;
    }

    public List<PendingOrder> pending(long user) {
        try {
            return stock.pending(active.all(), user).stream()
                    .map(
                            r ->
                                    new PendingOrder(
                                            r.orderNo(),
                                            r.dropId(),
                                            r.skuId(),
                                            Instant.ofEpochMilli(r.acceptedAtMs())))
                    .toList();
        } catch (RuntimeException e) {
            var fault = DependencyFailures.classify(e);
            if (fault.isEmpty()) throw e;
            log.warn("{}", DependencyFailures.describe(fault.get(), e, "fcfs.pending"));
            return List.of();
        }
    }
}
