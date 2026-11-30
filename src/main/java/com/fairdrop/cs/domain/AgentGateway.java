package com.fairdrop.cs.domain;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

public interface AgentGateway {
    record Event(String type, String text, String callId, String name, String status) {}

    record Slot(
            int slot,
            String status,
            Long pid,
            int sessions,
            int running,
            int restarts,
            String lastExitAt,
            Integer exitCode) {}

    /** One claim on one process generation. A replacement mount always gets a new claim. */
    final class Claim {
        public enum End {
            RUNNING,
            TIMEOUT,
            CRASH
        }

        public final String sessionNo;
        private volatile End end = End.RUNNING;

        public Claim(String sessionNo) {
            this.sessionNo = sessionNo;
        }

        public End end() {
            return end;
        }

        public synchronized boolean expire() {
            if (end != End.RUNNING) return false;
            end = End.TIMEOUT;
            return true;
        }

        public synchronized void crash() {
            if (end == End.RUNNING) end = End.CRASH;
        }
    }

    Claim attach(CsSession session);

    void releaseClaim(CsSession session);

    CompletableFuture<String> prompt(Claim claim, String text, Consumer<Event> listener);

    void cancel(CsSession session);

    void detach(CsSession session);

    boolean expire(Claim claim);

    void recycle(Claim claim);

    boolean ownsDirectory();

    int attachedAtTurn(String sessionNo);

    void observeTurn(String sessionNo, int turn, int pluginTurn);

    void detachIdle();

    List<Slot> slots();
}
