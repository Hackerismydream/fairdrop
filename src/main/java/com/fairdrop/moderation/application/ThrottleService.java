package com.fairdrop.moderation.application;

import com.fairdrop.drop.*;
import com.fairdrop.moderation.domain.*;

import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.*;

@Service
public class ThrottleService {
    public record State(
            String mode, int consumers, int maxPerSecond, SensitiveWindowPolicy.Period window) {
        public boolean sensitive() {
            return mode.equals("SENSITIVE");
        }
    }

    private final DropQueryService drops;
    private final ModerationProperties config;
    private final ConsumerControl control;
    private final Clock clock;
    private volatile State current;

    public ThrottleService(
            DropQueryService drops,
            ModerationProperties config,
            ConsumerControl control,
            Clock clock) {
        this.drops = drops;
        this.config = config;
        this.control = control;
        this.clock = clock;
    }

    public State state() {
        State known = current;
        return known != null ? known : config.throttle().enabled() ? sensitive(null) : normal();
    }

    private State normal() {
        return new State(
                "NORMAL", config.consumer().concurrency(), config.consumer().maxPerSecond(), null);
    }

    private State sensitive(SensitiveWindowPolicy.Period window) {
        return new State(
                "SENSITIVE",
                config.throttle().sensitiveConcurrency(),
                config.throttle().sensitiveMaxPerSecond(),
                window);
    }

    public synchronized void refresh() {
        State next = normal();
        if (config.throttle().enabled()) {
            try {
                var now = LocalDateTime.now(clock);
                var windows = config.throttle().windows();
                for (var t : drops.timesBetween(now.minusHours(1), now.plusHours(1))) {
                    var window =
                            SensitiveWindowPolicy.match(
                                            t.id(), "OPENS", t.opensAt(), windows.opens(), now)
                                    .or(
                                            () ->
                                                    SensitiveWindowPolicy.match(
                                                            t.id(),
                                                            "CLOSES",
                                                            t.closesAt(),
                                                            windows.closes(),
                                                            now))
                                    .or(
                                            () ->
                                                    SensitiveWindowPolicy.match(
                                                            t.id(),
                                                            "DRAW",
                                                            t.drawAt(),
                                                            windows.draw(),
                                                            now));
                    if (window.isPresent()) {
                        next = sensitive(window.get());
                        break;
                    }
                }
            } catch (RuntimeException failure) {
                LoggerFactory.getLogger(getClass())
                        .warn("读取发售时间失败，审核降速 {}", failure.getClass().getSimpleName());
                next = sensitive(null);
            }
        }
        if (current == null || !current.mode.equals(next.mode))
            control.apply(next.consumers, next.maxPerSecond);
        current = next;
    }
}
