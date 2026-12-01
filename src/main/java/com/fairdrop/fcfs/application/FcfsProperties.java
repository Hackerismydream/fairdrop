package com.fairdrop.fcfs.application;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

@ConfigurationProperties("fairdrop.fcfs")
public record FcfsProperties(
        @DefaultValue("2m") Duration minLead,
        @DefaultValue("8") int defaultStockBuckets,
        @DefaultValue("20") int defaultPoolPercent,
        @DefaultValue("50") int transferBatch,
        @DefaultValue("3s") Duration confirmTimeout,
        @DefaultValue("60s") Duration reserveGrace,
        @DefaultValue("2m") Duration settleAfter,
        @DefaultValue("30m") Duration settleTimeout) {
    public FcfsProperties {
        if (defaultStockBuckets < 1
                || defaultStockBuckets > 32
                || defaultPoolPercent < 0
                || defaultPoolPercent > 50
                || transferBatch <= 0
                || minLead.isNegative()
                || confirmTimeout.isNegative()
                || confirmTimeout.isZero()
                || reserveGrace.compareTo(confirmTimeout) <= 0
                || settleAfter.compareTo(reserveGrace) <= 0
                || settleTimeout.compareTo(settleAfter) < 0)
            throw new IllegalArgumentException("场次分桶或超时配置无效");
    }
}
