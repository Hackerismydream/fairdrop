package com.fairdrop.ai.application;

import com.fairdrop.ai.domain.AiCallRepository;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;

@Service
public class StalePendingSweeper {
    private final AiCallRepository calls;
    private final Clock clock;
    private final AiProperties properties;

    public StalePendingSweeper(AiCallRepository calls, Clock clock, AiProperties properties) {
        this.calls = calls;
        this.clock = clock;
        this.properties = properties;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void sweep() {
        LocalDateTime now = LocalDateTime.now(clock);
        calls.abandon(null, now.minus(properties.pendingStaleAfter()), now);
    }
}
