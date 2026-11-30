package com.fairdrop.payment.application;

import java.time.Instant;

public record PendingOrder(String orderNo, long dropId, long skuId, Instant acceptedAt) {}
