package com.fairdrop.cs.application;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

@ConfigurationProperties("fairdrop.cs")
public record CsProperties(
        boolean enabled,
        @DefaultValue Agent agent,
        @DefaultValue("150s") Duration turnTimeout,
        @DefaultValue("10s") Duration cancelGrace,
        @DefaultValue("20") int maxTurnsPerSession,
        @DefaultValue("3") int maxOpenPerUser,
        @DefaultValue("20") int dailyNewPerUser,
        @DefaultValue("500") int maxMessageChars,
        @DefaultValue("10m") Duration actionTtl,
        @DefaultValue("24h") Duration idleClose,
        @DefaultValue("30") int retentionDays) {
    public record Agent(
            @DefaultValue("node") String node,
            @DefaultValue("cs-agent") Path projectDir,
            Path workDir,
            List<String> command,
            @DefaultValue("2") int processes,
            @DefaultValue("20") int maxSessionsPerProcess,
            @DefaultValue("30s") Duration initializeTimeout,
            @DefaultValue("20s") Duration resumeTimeout,
            @DefaultValue("30s") Duration restartBackoffMax,
            @DefaultValue("15m") Duration idleDetach,
            @DefaultValue("10s") Duration leaseDuration,
            @DefaultValue("12s") Duration leaseWait,
            @DefaultValue("6") int maxStepsPerTurn,
            @DefaultValue("200000") int maxSessionTokens,
            @DefaultValue("0.1") double cacheReadWeight,
            @DefaultValue("v1") String promptVersion) {}
}
