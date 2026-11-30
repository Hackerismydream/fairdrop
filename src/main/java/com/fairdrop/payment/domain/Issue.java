package com.fairdrop.payment.domain;

public record Issue(
        long dropId,
        int winnerCount,
        java.time.LocalDateTime issuedAt,
        java.time.LocalDateTime backfillDeadline) {}
