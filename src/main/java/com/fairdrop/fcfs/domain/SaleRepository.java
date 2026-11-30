package com.fairdrop.fcfs.domain;

import java.time.*;
import java.util.*;

public interface SaleRepository {
    record Sku(long skuId, int restockQty, long quantity, long sold) {}

    record Bucket(long skuId, String stockBucket, long initialStock) {}

    long create(
            long drop,
            LocalDateTime opens,
            LocalDateTime closes,
            int buckets,
            int percent,
            long admin);

    void addSku(long sale, Sku sku, Map<String, Long> distribution);

    Optional<Sale> sale(long id);

    enum LockMode {
        SHARED,
        EXCLUSIVE
    }

    boolean lockActive(long id, LockMode mode);

    List<Sale> active();

    List<Sale> history(long drop);

    List<Sku> skus(long sale);

    List<Bucket> buckets(long sale);

    long restocked(long drop, long sku);

    void warmed(long sale);

    boolean cancel(long sale);

    boolean settle(long sale);

    boolean start(StockStore.Transfer transfer);

    long lastSequence(long sale, String targetBucket);

    List<StockStore.Transfer> stalled(long sale);

    void done(String transfer, long taken);

    long transfers(long sale, String status);
}
