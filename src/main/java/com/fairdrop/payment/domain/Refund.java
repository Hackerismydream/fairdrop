package com.fairdrop.payment.domain;

public record Refund(
        long id,
        String refundNo,
        String paymentNo,
        String channelTxnId,
        int amountCents,
        int attempts) {}
