package com.fairdrop.fcfs.domain;

import java.time.*;

public record Sale(
        long id,
        long dropId,
        LocalDateTime opensAt,
        LocalDateTime closesAt,
        int stockBuckets,
        int poolPercent,
        String status,
        LocalDateTime warmedAt,
        LocalDateTime cancelledAt,
        LocalDateTime settledAt) {
    public static final ZoneOffset OFFSET = ZoneOffset.ofHours(8);

    public String phase(Instant now) {
        if (cancelledAt != null) return "CANCELLED";
        if (now.isBefore(opensAt.toInstant(OFFSET))) return "UPCOMING";
        return now.isBefore(closesAt.toInstant(OFFSET)) ? "OPEN" : "CLOSED";
    }

    public String bucket(long user) {
        return Integer.toString(Math.floorMod(user, stockBuckets));
    }

    public long expiry() {
        return closesAt.toEpochSecond(OFFSET) + 7 * 86400;
    }

    public LocalDateTime end() {
        return cancelledAt == null ? closesAt : cancelledAt;
    }
}
