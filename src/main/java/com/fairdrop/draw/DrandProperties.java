package com.fairdrop.draw;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.net.URI;
import java.time.Duration;
import java.util.List;

@ConfigurationProperties("fairdrop.draw.drand")
public record DrandProperties(
        String chainHash,
        long genesis,
        int period,
        List<URI> baseUrls,
        Duration connectTimeout,
        Duration readTimeout,
        Duration retryBackoff,
        Duration retryMaxBackoff) {
    public DrandProperties {
        baseUrls = List.copyOf(baseUrls);
        if (chainHash == null
                || !chainHash.matches("[0-9a-f]{64}")
                || period <= 0
                || baseUrls.isEmpty()
                || baseUrls.stream()
                        .anyMatch(
                                u ->
                                        u.getHost() == null
                                                || !List.of("http", "https")
                                                        .contains(u.getScheme()))) {
            throw new IllegalArgumentException("drand 链或中继配置无效");
        }
        if (connectTimeout.toMillis() <= 0
                || readTimeout.toMillis() <= 0
                || retryBackoff.toMillis() <= 0
                || retryMaxBackoff.compareTo(retryBackoff) < 0
                || connectTimeout
                                .plus(readTimeout)
                                .multipliedBy(baseUrls.size())
                                .compareTo(Duration.ofSeconds(25))
                        >= 0) {
            throw new IllegalArgumentException("drand 超时或退避无效，中继总超时必须小于 25 秒");
        }
    }
}
