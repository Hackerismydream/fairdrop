package com.fairdrop.payment.application;

import com.fairdrop.payment.domain.OrderStatus;

import java.time.*;

public record OrderSummary(
        String orderNo,
        long dropId,
        String dropTitle,
        long skuId,
        String skuName,
        String source,
        Integer slotRound,
        int amountCents,
        OrderStatus status,
        LocalDateTime expireAt,
        LocalDateTime paidAt,
        LocalDateTime closedAt,
        String closeReason,
        LocalDateTime backfillDeadline,
        LocalDateTime serverTime) {
    public static final ZoneOffset OFFSET = ZoneOffset.ofHours(8);
}
