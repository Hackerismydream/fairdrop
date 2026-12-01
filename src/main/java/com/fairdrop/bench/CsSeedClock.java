package com.fairdrop.bench;

import com.fairdrop.common.InternalCredential;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.web.bind.annotation.*;

import java.time.*;
import java.util.concurrent.atomic.AtomicReference;

@Configuration
@Profile("bench")
@ConditionalOnProperty(name = "fairdrop.bench.cs.seed-clock", havingValue = "true")
class CsSeedClock {
    private final AtomicReference<Instant> frozen = new AtomicReference<>();

    private Clock clockAt(ZoneId zone) {
        return new Clock() {
            public ZoneId getZone() {
                return zone;
            }

            public Clock withZone(ZoneId next) {
                return clockAt(next);
            }

            public Instant instant() {
                Instant fixed = frozen.get();
                return fixed == null ? Instant.now() : fixed;
            }
        };
    }

    @Bean
    @Primary
    Clock csFixtureClock() {
        return clockAt(ZoneId.of("Asia/Shanghai"));
    }

    @RestController
    @Profile("bench")
    @ConditionalOnProperty(name = "fairdrop.bench.cs.seed-clock", havingValue = "true")
    static class Endpoint {
        private final CsSeedClock clock;
        private final InternalCredential auth;

        Endpoint(CsSeedClock clock, InternalCredential auth) {
            this.clock = clock;
            this.auth = auth;
        }

        record At(Instant instant) {}

        @PostMapping("/internal/bench/ai/cs/clock")
        void set(
                @RequestHeader(value = "x-api-key", required = false) String token,
                @RequestBody At at) {
            auth.require(token);
            clock.frozen.set(at.instant());
        }
    }
}
