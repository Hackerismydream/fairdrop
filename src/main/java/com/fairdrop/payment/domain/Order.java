package com.fairdrop.payment.domain;

public record Order(
        long id,
        String orderNo,
        long dropId,
        long userId,
        long skuId,
        String source,
        String bucketKey,
        Integer slotNo,
        Integer slotRound,
        Integer bucketRank,
        int amountCents,
        OrderStatus status,
        java.time.LocalDateTime expireAt,
        java.time.LocalDateTime paidAt,
        java.time.LocalDateTime closedAt,
        String closeReason) {}
