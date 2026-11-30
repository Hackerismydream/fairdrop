package com.fairdrop.announcement.domain;

import java.time.OffsetDateTime;
import java.util.List;

public record RuleConfig(
        OffsetDateTime opensAt,
        OffsetDateTime closesAt,
        OffsetDateTime drawAt,
        int paymentWindowMinutes,
        List<Sku> skus) {
    public record Sku(String name, int quota, Long priceCents) {}
}
