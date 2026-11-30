package com.fairdrop.fcfs.application;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import io.lettuce.core.RedisReadOnlyException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import org.junit.jupiter.api.Test;

import java.time.*;

class RedisRecoveryTest {
    @Test
    void repeatedOutagesDeferForTwoGracePeriodsFromFirstSkipThenRestart() {
        var clock = mock(Clock.class);
        var meter = new SimpleMeterRegistry();
        var recovery = new RedisRecovery(clock, Duration.ofSeconds(10), meter);
        assertThat(recovery.defer()).isFalse();
        for (long t : new long[] {0, 5, 14, 23, 25, 26}) {
            when(clock.instant()).thenReturn(Instant.ofEpochSecond(t));
            recovery.observe(new RedisReadOnlyException("READONLY"));
            if (t != 0) assertThat(recovery.defer()).isEqualTo(t != 25);
        }
        assertThat(meter.counter("fcfs.reconcile.compensate_deferred").count()).isEqualTo(4);
        assertThat(meter.counter("fcfs.reconcile.compensate_defer_capped").count()).isEqualTo(1);
        when(clock.instant()).thenReturn(Instant.ofEpochSecond(36));
        assertThat(recovery.defer()).isFalse();
    }
}
