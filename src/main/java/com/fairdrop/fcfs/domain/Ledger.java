package com.fairdrop.fcfs.domain;

import java.time.*;
import java.util.*;

public interface Ledger {
    void purchase(long orderId, Reservation order);

    boolean increment(Reservation order);

    boolean purchased(String no);

    boolean compensated(String no);

    String rejection(String no);

    void prepareCompensation(Reservation order);

    String compensationStatus(String no);

    List<Reservation> pendingCompensations(long sale);

    void completeCompensation(String no);

    void forgetCompensation(String no);

    void reject(Reservation order, String reason);

    record Failure(String orderNo, long skuId, LocalDateTime acceptedAt, String reason) {}

    List<Failure> failures(long user, long drop, boolean rejected);

    boolean hasPurchase(long user, long drop);

    boolean enqueueReturn(long orderId);

    record Return(long orderId, String status, Reservation order) {}

    long lastPendingReturnId();

    List<Return> returns(long after, long through);

    boolean lockCountedReturn(long orderId);

    boolean advanceReturn(long orderId, String from, String to);

    int decrement(Reservation order);

    record OrderFact(String orderNo, long userId, long skuId, String returnState) {}

    List<OrderFact> facts(long sale);

    void audit(
            long sale,
            long sku,
            String action,
            String reason,
            String orderNo,
            long expected,
            long actual);

    record Audit(long skuId, String action, String reason, long diff, LocalDateTime createdAt) {}

    record BucketCount(String stockBucket, long remaining, long persisting) {}

    void settled(long sale, long sku, long expected, long actual, List<BucketCount> buckets);

    void compensationRun(long sale, long sku, List<String> orders);

    void redisLoss(Reservation order, String lost);

    Optional<String> blocked(long sale);

    List<Audit> audits(long sale);

    record ManualItem(
            long skuId,
            String reason,
            List<String> orderNos,
            Map<String, String> losses,
            long expected,
            long actual) {}

    List<ManualItem> manualItems(long sale);
}
