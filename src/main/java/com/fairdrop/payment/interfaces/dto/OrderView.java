package com.fairdrop.payment.interfaces.dto;

import com.fairdrop.payment.application.OrderSummary;

import java.time.*;
import java.time.format.DateTimeFormatter;

public record OrderView(
        String orderNo,
        long dropId,
        String dropTitle,
        long skuId,
        String skuName,
        String source,
        Integer slotRound,
        int amountCents,
        String status,
        String expireAt,
        String paidAt,
        String closedAt,
        String closeReason,
        String backfillDeadline,
        String serverTime) {
    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSSxxx")
                    .withZone(OrderSummary.OFFSET);

    public static String time(LocalDateTime at) {
        return at == null ? null : TIME.format(at.toInstant(OrderSummary.OFFSET));
    }

    public static String time(Instant at) {
        return TIME.format(at);
    }

    public static OrderView of(OrderSummary o) {
        return new OrderView(
                o.orderNo(),
                o.dropId(),
                o.dropTitle(),
                o.skuId(),
                o.skuName(),
                o.source(),
                o.slotRound(),
                o.amountCents(),
                o.status().name(),
                time(o.expireAt()),
                time(o.paidAt()),
                time(o.closedAt()),
                o.closeReason(),
                time(o.backfillDeadline()),
                time(o.serverTime()));
    }
}
