package com.fairdrop.ai.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;

/** 所有金额以微元计。一次 HTTP 请求必须覆盖配置下限、token 上限估价及调用方估价。 */
public record ReservePolicy(long configured, long formula) {
    public static ReservePolicy forLimits(
            long configured, int maxInput, int maxOutput, SettlementRule.Prices prices) {
        if (prices == null) return new ReservePolicy(configured, 0);
        BigDecimal input = Objects.requireNonNullElse(prices.highestInputRate(), BigDecimal.ZERO);
        BigDecimal output = Objects.requireNonNullElse(prices.output(), BigDecimal.ZERO);
        long formula =
                input.multiply(BigDecimal.valueOf(maxInput))
                        .add(output.multiply(BigDecimal.valueOf(maxOutput)))
                        .setScale(0, RoundingMode.CEILING)
                        .longValueExact();
        return new ReservePolicy(configured, formula);
    }

    public long reserve(long requested) {
        if (requested < 0) throw new IllegalArgumentException("预留额必须非负");
        return Math.max(Math.max(configured, formula), requested);
    }
}
