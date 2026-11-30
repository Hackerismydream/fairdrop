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

    void attach(CsSession session);

    void releaseClaim(CsSession session);

    CompletableFuture<String> prompt(CsSession session, String text, Consumer<Event> listener);

    void cancel(CsSession session);

    void detach(CsSession session);

    void recycle(CsSession session);

    boolean ownsDirectory();

    int attachedAtTurn(String sessionNo);

    void observeTurn(String sessionNo, int turn, int pluginTurn);

    void detachIdle();

    List<Slot> slots();
}
