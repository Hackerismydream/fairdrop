package com.fairdrop.payment.domain;

public record Cursor(
        String bucketKey,
        int quota,
        int lastRank,
        int nextRank,
        java.time.LocalDateTime exhaustedAt,
        String exhaustedReason) {}
