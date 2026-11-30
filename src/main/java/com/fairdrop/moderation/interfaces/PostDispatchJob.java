package com.fairdrop.moderation.interfaces;

import com.fairdrop.moderation.application.PostDispatchService;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "fairdrop.moderation.workers-enabled", matchIfMissing = true)
public class PostDispatchJob {
    private final PostDispatchService service;

    public PostDispatchJob(PostDispatchService service) {
        this.service = service;
    }

    @Scheduled(fixedDelayString = "${fairdrop.moderation.relay.interval}")
    void dispatch() {
        service.schedule();
    }
}
