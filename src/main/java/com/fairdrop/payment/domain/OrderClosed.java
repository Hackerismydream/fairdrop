package com.fairdrop.payment.domain;

public record OrderClosed(
        long orderId, long dropId, long userId, long skuId, String source, String reason) {}
