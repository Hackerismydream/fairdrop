package com.fairdrop.ai.interfaces;

import com.fairdrop.ai.application.StalePendingSweeper;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class StalePendingJob {
    private final StalePendingSweeper sweeper;

    public StalePendingJob(StalePendingSweeper sweeper) {
        this.sweeper = sweeper;
    }

    @Scheduled(fixedDelay = 30000, initialDelay = 30000)
    public void sweep() {
        sweeper.sweep();
    }
}
