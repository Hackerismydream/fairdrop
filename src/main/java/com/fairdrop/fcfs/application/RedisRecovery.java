package com.fairdrop.fcfs.application;

import com.fairdrop.common.DependencyFailures;

import io.micrometer.core.instrument.MeterRegistry;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.*;

@Component
public class RedisRecovery {
    private final Clock clock;
    private final Duration grace;
    private final MeterRegistry metrics;
    private Instant failure, firstDeferred;

    RedisRecovery(
            Clock clock,
            @Value("${fairdrop.fcfs.reserve-grace:60s}") Duration grace,
            MeterRegistry metrics) {
        this.clock = clock;
        this.grace = grace;
        this.metrics = metrics;
    }

    public synchronized boolean observe(Throwable e) {
        if (DependencyFailures.classify(e)
                .filter(m -> m.dependency() == DependencyFailures.Dependency.REDIS)
                .isEmpty()) return false;
        failure = clock.instant();
        return true;
    }

    synchronized boolean defer() {
        Instant now = clock.instant();
        if (failure == null || !now.isBefore(failure.plus(grace))) {
            firstDeferred = null;
            return false;
        }
        if (firstDeferred == null) firstDeferred = now;
        if (!now.isBefore(firstDeferred.plus(grace.multipliedBy(2)))) {
            firstDeferred = null;
            metrics.counter("fcfs.reconcile.compensate_defer_capped").increment();
            return false;
        }
        metrics.counter("fcfs.reconcile.compensate_deferred").increment();
        return true;
    }
}
