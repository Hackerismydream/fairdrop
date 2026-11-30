package com.fairdrop.moderation.infrastructure;

import com.fairdrop.moderation.domain.RateGate;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Clock;

@Component
public class TokenBucketRateGate implements RateGate {
    interface Sleeper {
        void sleep(long ms) throws InterruptedException;
    }

    private final Clock clock;
    private final Sleeper sleeper;
    private int rate = 20;
    private long next;

    @Autowired
    public TokenBucketRateGate(Clock clock) {
        this(clock, Thread::sleep);
    }

    TokenBucketRateGate(Clock clock, Sleeper sleeper) {
        this.clock = clock;
        this.sleeper = sleeper;
    }

    public synchronized void setRate(int rate) {
        this.rate = rate;
        this.next = clock.millis();
    }

    public void awaitPermit() throws InterruptedException {
        while (true) {
            long delay;
            synchronized (this) {
                long now = clock.millis();
                if (rate > 0 && now >= next) {
                    next = now + (1000L + rate - 1) / rate;
                    return;
                }
                delay = rate == 0 ? 100 : Math.max(1, next - now);
            }
            sleeper.sleep(delay);
        }
    }
}
