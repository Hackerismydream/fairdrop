package com.fairdrop.ai.domain;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;

public class CircuitBreaker {
    public enum State {
        CLOSED,
        OPEN,
        HALF_OPEN
    }

    public record Snapshot(State state, int windowCalls, double failureRate, Instant openUntil) {}

    public static final class Permit {
        private final long generation;
        private final boolean probe;
        private boolean sent;

        private Permit(long generation, boolean probe) {
            this.generation = generation;
            this.probe = probe;
        }

        public boolean singleAttempt() {
            return probe;
        }
    }

    private final Clock clock;
    private final int window;
    private final int minCalls;
    private final double threshold;
    private final Duration openFor;
    private final Deque<Boolean> results = new ArrayDeque<>();
    private int failures;
    private State state = State.CLOSED;
    private Instant openUntil;
    private Permit probeOwner;
    private long generation;

    public CircuitBreaker(
            Clock clock, int window, int minCalls, double threshold, Duration openFor) {
        this.clock = clock;
        this.window = window;
        this.minCalls = minCalls;
        this.threshold = threshold;
        this.openFor = openFor;
    }

    public synchronized Permit tryAcquire() {
        advance();
        if (state == State.OPEN || probeOwner != null) return null;
        Permit permit = new Permit(generation, state == State.HALF_OPEN);
        if (permit.probe) probeOwner = permit;
        return permit;
    }

    public synchronized boolean begin(Permit permit) {
        advance();
        if (permit.generation != generation) return false;
        if (!permit.probe) return state == State.CLOSED;
        if (probeOwner != permit || permit.sent) return false;
        permit.sent = true;
        return true;
    }

    public synchronized void release(Permit permit) {
        if (probeOwner == permit) probeOwner = null;
    }

    public synchronized void onResult(Permit permit, AttemptOutcome outcome) {
        // 上一代仍在途的请求不能改变恢复探测的结论。
        if (permit.generation != generation) return;
        boolean failed = outcome.breakerFailure();
        if (permit.probe) {
            if (probeOwner != permit) return;
            probeOwner = null;
            if (failed) {
                open();
            } else {
                generation++;
                state = State.CLOSED;
                openUntil = null;
                results.clear();
                failures = 0;
            }
        } else if (state == State.CLOSED) {
            results.addLast(failed);
            if (failed) failures++;
            if (results.size() > window && results.removeFirst()) failures--;
            if (results.size() >= minCalls && rate() >= threshold) open();
        }
    }

    public synchronized Snapshot snapshot() {
        advance();
        return new Snapshot(state, results.size(), rate(), openUntil);
    }

    private void advance() {
        if (state == State.OPEN && !clock.instant().isBefore(openUntil)) state = State.HALF_OPEN;
    }

    private void open() {
        generation++;
        state = State.OPEN;
        openUntil = clock.instant().plus(openFor);
    }

    private double rate() {
        return results.isEmpty() ? 0 : (double) failures / results.size();
    }
}
