package com.fairdrop.cs.interfaces;

import com.fairdrop.cs.application.*;
import com.fairdrop.cs.domain.*;

import jakarta.annotation.PreDestroy;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Set;
import java.util.concurrent.*;

@Component
@ConditionalOnProperty(name = "fairdrop.cs.enabled", havingValue = "true")
class CsJobs {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(CsJobs.class);
    private final ExecutorService workers =
            Executors.newFixedThreadPool(3, r -> new Thread(r, "cs-maintenance"));
    private final Set<String> active = ConcurrentHashMap.newKeySet();
    private final CsRepository repo;
    private final CsProperties config;
    private final AgentGateway pool;
    private final CsTurnService turns;
    private final CsActionService actions;

    CsJobs(
            CsRepository repo,
            CsProperties config,
            AgentGateway pool,
            CsTurnService turns,
            CsActionService actions) {
        this.repo = repo;
        this.config = config;
        this.pool = pool;
        this.turns = turns;
        this.actions = actions;
    }

    void submit(String name, Runnable run) {
        if (!pool.ownsDirectory() || !active.add(name)) return;
        try {
            workers.execute(
                    () -> {
                        try {
                            run.run();
                        } finally {
                            active.remove(name);
                        }
                    });
        } catch (RejectedExecutionException e) {
            active.remove(name);
        }
    }

    @Scheduled(fixedDelay = 60000)
    void detach() {
        submit("detach", pool::detachIdle);
    }

    @Scheduled(fixedDelay = 60000)
    void actions() {
        submit("actions", actions::compensate);
    }

    @Scheduled(fixedDelay = 60000)
    void interrupted() {
        submit("turns", () -> turns.recover(false));
    }

    @Scheduled(fixedDelay = 3600000)
    void idle() {
        submit(
                "idle",
                () ->
                        repo.stale(config.idleClose(), false)
                                .forEach(
                                        s -> {
                                            if (repo.closeIdle(s.id(), config.idleClose()))
                                                pool.detach(s);
                                        }));
    }

    @Scheduled(cron = "${fairdrop.cs.purge-cron:0 0 4 * * *}", zone = "Asia/Shanghai")
    void purge() {
        submit("purge", this::purgeOld);
    }

    void purgeOld() {
        var age = Duration.ofDays(config.retentionDays());
        for (var s : repo.stale(age, true)) {
            if (!repo.claimPurge(s.id(), age)) continue;
            if (s.status().equals("HANDOFF")) LOG.warn("客服待人工会话保留期已届满 session={}", s.sessionNo());
            pool.detach(s);
            repo.purge(s);
        }
    }

    @PreDestroy
    void stop() {
        workers.shutdownNow();
    }
}
