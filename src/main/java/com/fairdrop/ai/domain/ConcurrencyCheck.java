package com.fairdrop.ai.domain;

import java.time.Duration;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

public record ConcurrencyCheck(Semaphore slots, Duration waitTime) implements AdmissionCheck {
    @Override
    public Denial check(Admission admission) {
        try {
            if (slots.tryAcquire(waitTime.toNanos(), TimeUnit.NANOSECONDS)) {
                admission.onRelease(slots::release);
                return null;
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        return new Denial(LlmStatus.CONCURRENCY_LIMITED, null);
    }
}
