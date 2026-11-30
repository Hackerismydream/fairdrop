package com.fairdrop.moderation.application;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import com.fairdrop.moderation.domain.SensitiveWindowPolicy.Window;

@ConfigurationProperties("fairdrop.moderation")
public record ModerationProperties(String rulesVersion,int contentMaxChars,RateLimit rateLimit,int maxModelAttempts,
        Duration modelClaimLease,Duration inFlightRedispatchAfter,Relay relay,Consumer consumer,Throttle throttle,Lead lead,Rabbit rabbit) {
    public record RateLimit(int perMinute,int perDay){}
    public record Relay(Duration interval,int batch,int sensitiveBatch,Duration confirmTimeout,Duration retryBackoff){}
    public record Consumer(int concurrency,int maxPerSecond,Duration dbRetryBackoff,Duration dbRetryMaxBackoff){}
    public record Throttle(boolean enabled,Duration checkInterval,int sensitiveConcurrency,int sensitiveMaxPerSecond,Windows windows){}
    public record Windows(Window opens,Window closes,Window draw){}
    public record Lead(Duration lookback,Duration syncInterval){}
    public record Rabbit(String exchange,String queue,String routingKey,String deadLetterExchange,String deadLetterQueue){}
}
