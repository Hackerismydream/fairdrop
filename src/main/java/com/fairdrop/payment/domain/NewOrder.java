package com.fairdrop.payment.domain;

public record NewOrder(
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
        int windowMinutes) {}
