package com.fairdrop.moderation.interfaces;

import com.fairdrop.moderation.application.LeadSyncService;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "fairdrop.moderation.workers-enabled", matchIfMissing = true)
public class LeadSyncJob {
    private final LeadSyncService service;

    public LeadSyncJob(LeadSyncService service) {
        this.service = service;
    }

    @Scheduled(fixedDelayString = "${fairdrop.moderation.lead.sync-interval}")
    void tick() {
        service.schedule();
    }
}
