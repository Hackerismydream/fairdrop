package com.fairdrop.payment.domain;

public record Cursor(
        String bucketKey,
        int quota,
        int lastRank,
        long nextRank,
        java.time.LocalDateTime exhaustedAt,
        String exhaustedReason) {}
