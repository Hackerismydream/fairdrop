package com.fairdrop.announcement.domain;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;

public record RuleConfig(
        OffsetDateTime opensAt,
        OffsetDateTime closesAt,
        OffsetDateTime drawAt,
        int paymentWindowMinutes,
        List<Sku> skus) {
    public RuleConfig {
        Objects.requireNonNull(opensAt);
        Objects.requireNonNull(closesAt);
        Objects.requireNonNull(drawAt);
        if (paymentWindowMinutes <= 0) throw new IllegalArgumentException("付款时限必须为正");
        skus = List.copyOf(skus);
    }

    public record Sku(String name, int quota, Long priceCents) {
        public Sku {
            if (name == null
                    || name.isBlank()
                    || quota <= 0
                    || priceCents != null && priceCents < 0)
                throw new IllegalArgumentException("款式名称、数量或价格无效");
        }
    }
}
