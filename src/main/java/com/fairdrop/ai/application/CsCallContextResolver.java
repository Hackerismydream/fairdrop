package com.fairdrop.ai.application;

import java.util.Optional;

public interface CsCallContextResolver {
    record CsCallContext(String refKey, int turnNo, int attachedAtTurn, String evalRunId) {}

    Optional<CsCallContext> resolve(String dshSessionId);

    default void observeTurn(CsCallContext context, int pluginTurn) {}
}
