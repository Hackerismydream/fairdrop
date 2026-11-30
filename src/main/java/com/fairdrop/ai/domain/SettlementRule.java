package com.fairdrop.ai.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;

public final class SettlementRule {
    public record Prices(
            BigDecimal inputUncached,
            BigDecimal cacheRead,
            BigDecimal cacheWrite,
            BigDecimal output) {
        public BigDecimal highestInputRate() {
            return java.util.stream.Stream.of(inputUncached, cacheRead, cacheWrite)
                    .filter(java.util.Objects::nonNull)
                    .max(BigDecimal::compareTo)
                    .orElse(null);
        }
    }

    public record Charge(Long recorded, long budget, boolean estimated) {}

    public static Charge settle(
            AttemptOutcome outcome, TokenUsage usage, Prices prices, long reserved) {
        if (outcome == AttemptOutcome.TIMEOUT
                || outcome == AttemptOutcome.HTTP_OTHER
                || outcome == AttemptOutcome.HTTP_5XX
                || outcome == AttemptOutcome.OK && (usage == null || !usage.reported())) {
            return new Charge(reserved, reserved, true);
        }
        if (outcome != AttemptOutcome.OK) {
            return new Charge(0L, 0, false);
        }
        if (prices == null) {
            return new Charge(null, reserved, true);
        }
        BigDecimal total = BigDecimal.ZERO;
        Integer[] counts = {
            usage.uncachedInput(), usage.cacheRead(), usage.cacheWrite(), usage.output()
        };
        BigDecimal[] rates = {
            usage.estimatedInput() ? prices.highestInputRate() : prices.inputUncached(),
            prices.cacheRead(),
            prices.cacheWrite(),
            prices.output()
        };
        for (int i = 0; i < counts.length; i++) {
            if (counts[i] == null || counts[i] == 0) continue;
            if (rates[i] == null) return new Charge(null, reserved, true);
            total = total.add(rates[i].multiply(BigDecimal.valueOf(counts[i])));
        }
        long cost = total.setScale(0, RoundingMode.CEILING).longValueExact();
        return new Charge(cost, cost, usage.estimatedInput());
    }

    private SettlementRule() {}
}
