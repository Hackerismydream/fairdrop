package com.fairdrop.fcfs.domain;

import java.time.*;
import java.util.*;

public interface StockStore {
    record BucketSnapshot(
            String stockBucket, Map<Long, Long> remaining, List<Reservation.Entry> reservations) {}

    BucketSnapshot snapshot(Sale sale, String bucket);

    Set<Long> availableSkus(Sale sale);

    Instant now();

    void warm(Sale sale, String bucket, Map<Long, Long> quantities, List<Long> users);

    void cancel(Sale sale);

    String reserve(Sale sale, long user, long sku, String no);

    String transition(Reservation order, String action, long graceMs);

    List<Reservation.Entry> scan(Sale sale, String bucket);

    List<Reservation> pending(Collection<Sale> sales, long user);

    Long remaining(long sale, String bucket, long sku);

    boolean soldOut(long sale, long sku);

    void soldOutBriefly(long sale, long sku);

    boolean lock(long sale, String bucket, long sku, String token);

    void unlock(long sale, String bucket, long sku, String token);

    String nextSequence(Sale sale, String targetBucket, long minimum);

    long take(Transfer transfer);

    void give(Transfer transfer, long taken);

    record Transfer(
            String transferNo,
            long saleId,
            long skuId,
            String fromBucket,
            String toBucket,
            int requested) {}
}
