package com.fairdrop.moderation.interfaces;

import com.fairdrop.moderation.application.ThrottleService;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "fairdrop.moderation.workers-enabled", matchIfMissing = true)
public class ThrottleJob {
    private final ThrottleService service;
    private volatile boolean ready;

    public ThrottleJob(ThrottleService service) {
        this.service = service;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        service.refresh();
        ready = true;
    }

    @Scheduled(fixedDelayString = "${fairdrop.moderation.throttle.check-interval}")
    void refresh() {
        if (ready) service.refresh();
    }
}
