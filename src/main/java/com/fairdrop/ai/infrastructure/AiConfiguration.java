package com.fairdrop.ai.infrastructure;

import com.fairdrop.ai.application.AiProperties;
import com.fairdrop.ai.application.FeatureGuards;
import com.fairdrop.ai.domain.*;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.util.EnumMap;
import java.util.concurrent.Semaphore;

@Configuration
class AiConfiguration {
    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(AiConfiguration.class);

    @Bean
    FeatureGuards featureGuards(AiProperties config, Clock clock) {
        var guards = new EnumMap<LlmFeature, FeatureGuards.Checks>(LlmFeature.class);
        var connectTimeout = config.deepseek().connectTimeout();
        for (LlmFeature feature : LlmFeature.values()) {
            var f = config.features().get(feature);
            var b = f.breaker();
            if (f.deadline().compareTo(config.pendingStaleAfter()) >= 0
                    || f.maxConcurrency() < 1
                    || b.minCalls() < 1
                    || b.window() < b.minCalls()
                    || b.failureRate() <= 0
                    || b.failureRate() > 1
                    || f.maxRetries() < 0
                    || f.schemaReask() < 0
                    || f.maxOutputTokens() < 1)
                throw new IllegalArgumentException("无效的网关配置 " + feature);
            if (feature == LlmFeature.CS_AGENT) {
                if (f.firstByteTimeout() == null
                        || f.idleTimeout() == null
                        || f.keepaliveInterval() == null
                        || f.maxRequestInputTokens() == null)
                    throw new IllegalArgumentException("缺少客服流式超时或输入上限配置");
            }
            boolean streaming = feature == LlmFeature.CS_AGENT;
            var responseTimeout = streaming ? f.firstByteTimeout() : f.attemptTimeout();
            if (connectTimeout.compareTo(responseTimeout) >= 0) {
                log.warn(
                        "{} 的 connect-timeout={} 不小于 {}={}，建连失败可能按请求超时计费",
                        feature,
                        connectTimeout,
                        streaming ? "first-byte-timeout" : "attempt-timeout",
                        responseTimeout);
            }
            var breaker =
                    new CircuitBreaker(
                            clock, b.window(), b.minCalls(), b.failureRate(), b.openFor());
            var reserve =
                    ReservePolicy.forLimits(
                            AiProperties.micros(f.reservePerAttemptYuan()),
                            f.maxInputTokens(),
                            f.maxOutputTokens(),
                            config.prices());
            if (reserve.configured() < reserve.formula())
                log.warn("{} 单次预留额低于 token 上限对应的费用，按公式预留", feature);
            guards.put(
                    feature,
                    new FeatureGuards.Checks(
                            new AvailabilityCheck(
                                    f.enabled(),
                                    "stub".equals(config.provider())
                                            || !config.deepseek().apiKey().isBlank()),
                            new CircuitBreakerCheck(breaker),
                            new ConcurrencyCheck(
                                    new Semaphore(f.maxConcurrency()), f.acquireTimeout()),
                            reserve));
        }
        return new FeatureGuards(guards);
    }
}
