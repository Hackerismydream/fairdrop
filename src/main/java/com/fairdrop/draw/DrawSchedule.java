package com.fairdrop.draw;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "fairdrop.draw.scheduled", matchIfMissing = true)
class DrawSchedule {
    private final DrawRunner runner;

    DrawSchedule(DrawRunner runner) {
        this.runner = runner;
    }

    @Scheduled(fixedDelay = 1000)
    void scan() {
        runner.tick();
    }
}
