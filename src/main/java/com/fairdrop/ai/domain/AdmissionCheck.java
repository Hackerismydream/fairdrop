package com.fairdrop.ai.domain;

import java.util.ArrayDeque;
import java.util.Deque;

public interface AdmissionCheck {
    record Denial(LlmStatus status, String code) {}

    final class Admission implements AutoCloseable {
        private final Deque<Runnable> releases = new ArrayDeque<>();
        private CircuitBreaker.Permit permit;

        void onRelease(Runnable action) {
            releases.push(action);
        }

        void permit(CircuitBreaker.Permit permit) {
            this.permit = permit;
        }

        public CircuitBreaker.Permit permit() {
            return permit;
        }

        @Override
        public void close() {
            while (!releases.isEmpty()) releases.pop().run();
        }
    }

    Denial check(Admission admission);
}
