package com.fairdrop.cs.application;

import com.fairdrop.ai.application.CsCallContextResolver;
import com.fairdrop.cs.domain.*;

import org.springframework.stereotype.Service;

import java.util.Optional;

@Service
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
        name = "fairdrop.cs.enabled",
        havingValue = "true")
class CsCallContextProvider implements CsCallContextResolver {
    private final CsRepository repo;
    private final AgentGateway agent;

    CsCallContextProvider(CsRepository repo, AgentGateway agent) {
        this.repo = repo;
        this.agent = agent;
    }

    public void observeTurn(CsCallContext context, int pluginTurn) {
        agent.observeTurn(context.refKey(), context.turnNo(), pluginTurn);
    }

    public Optional<CsCallContext> resolve(String id) {
        return repo.byAgent(id)
                .map(
                        s ->
                                new CsCallContext(
                                        s.sessionNo(),
                                        s.turns(),
                                        agent.attachedAtTurn(s.sessionNo()),
                                        s.evalRunId()));
    }
}
