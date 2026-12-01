package com.fairdrop.ai.application;

import com.fairdrop.ai.domain.LlmFeature;
import com.fairdrop.ai.domain.SettlementRule.Prices;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.util.Map;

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
        public DeepSeek {
            apiKey = apiKey == null ? "" : apiKey.strip();
            if (apiKey.chars().anyMatch(c -> c < 33 || c > 126)) {
                // 配置绑定异常可能回显原值。标为不可用，诊断消息只包含配置项的名称。
                org.slf4j.LoggerFactory.getLogger(DeepSeek.class)
                        .warn("DEEPSEEK_API_KEY 含非法字符，模型客户端不可用");
                apiKey = "";
            }
        }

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
            Breaker breaker,
            Duration firstByteTimeout, Duration idleTimeout, Duration keepaliveInterval, Integer maxRequestInputTokens) {
        @org.springframework.boot.context.properties.bind.ConstructorBinding
        public Feature {}
        public Feature(boolean enabled,int maxConcurrency,Duration acquireTimeout,Duration attemptTimeout,Duration deadline,
                int maxRetries,int schemaReask,int maxInputTokens,int maxOutputTokens,int dailyCallCap,
                BigDecimal dailyCostCapYuan,BigDecimal reservePerAttemptYuan,Breaker breaker) {
            this(enabled,maxConcurrency,acquireTimeout,attemptTimeout,deadline,maxRetries,schemaReask,maxInputTokens,
                    maxOutputTokens,dailyCallCap,dailyCostCapYuan,reservePerAttemptYuan,breaker,null,null,null,null);
        }
    }

    public static long micros(BigDecimal yuan) {
        return yuan.movePointRight(6).longValueExact();
    }

    public Prices prices() {
        return pricing.get(deepseek.model());
    }
}
