package com.fairdrop.ai.application;

import com.fairdrop.ai.domain.LlmFeature;
import com.fairdrop.ai.domain.SettlementRule.Prices;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

@ConfigurationProperties("fairdrop.ai")
public record AiProperties(
        String provider,
        Duration pendingStaleAfter,
        DeepSeek deepseek,
        Map<String, Prices> pricing,
        Map<String, String> prompts,
        Map<LlmFeature, Feature> features) {
    public record DeepSeek(
            URI baseUrl,
            String model,
            String apiKey,
            Duration connectTimeout,
            boolean promptHeader) {
        @Override
        public String toString() {
            return "DeepSeek[model=" + model + "]";
        }
    }

    public record Breaker(int window, int minCalls, double failureRate, Duration openFor) {}

    public record Feature(
            boolean enabled,
            int maxConcurrency,
            Duration acquireTimeout,
            Duration attemptTimeout,
            Duration deadline,
            int maxRetries,
            int schemaReask,
            int maxInputTokens,
            int maxOutputTokens,
            int dailyCallCap,
            BigDecimal dailyCostCapYuan,
            BigDecimal reservePerAttemptYuan,
            Breaker breaker) {
        long minimumReserve(Prices prices) {
            if (prices == null) return 0;
            BigDecimal input =
                    Stream.of(prices.inputUncached(), prices.cacheRead(), prices.cacheWrite())
                            .filter(Objects::nonNull)
                            .max(BigDecimal::compareTo)
                            .orElse(BigDecimal.ZERO);
            return input.multiply(BigDecimal.valueOf(maxInputTokens))
                    .add(
                            Objects.requireNonNullElse(prices.output(), BigDecimal.ZERO)
                                    .multiply(BigDecimal.valueOf(maxOutputTokens)))
                    .setScale(0, RoundingMode.CEILING)
                    .longValueExact();
        }
    }

    public static long micros(BigDecimal yuan) {
        return yuan.movePointRight(6).longValueExact();
    }

    Prices prices() {
        return pricing.get(deepseek.model());
    }
}
