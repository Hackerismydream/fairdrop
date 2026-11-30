package com.fairdrop.moderation.application;

import com.fairdrop.draw.DrawExclusionQuery;
import com.fairdrop.drop.*;
import com.fairdrop.moderation.domain.*;
import com.fairdrop.skin.SkinRegistry;

import jakarta.annotation.PreDestroy;

import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
public class LeadSyncService {
    private final DropQueryService query;
    private final DropStateService drops;
    private final SkinRegistry skins;
    private final LeadAssessment assessment;
    private final DrawExclusionQuery draw;
    private final LeadRepository leads;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final ExecutorService worker =
            Executors.newSingleThreadExecutor(r -> new Thread(r, "moderation-lead-sync-1"));
    private final AtomicBoolean scheduled = new AtomicBoolean();

    public LeadSyncService(
            DropQueryService query,
            DropStateService drops,
            SkinRegistry skins,
            LeadAssessment assessment,
            DrawExclusionQuery draw,
            LeadRepository leads,
            TransactionTemplate tx,
            Clock clock) {
        this.query = query;
        this.drops = drops;
        this.skins = skins;
        this.assessment = assessment;
        this.draw = draw;
        this.leads = leads;
        this.tx = tx;
        this.clock = clock;
    }

    @TransactionalEventListener
    public void changed(ScalperEvidenceChanged event) {
        schedule();
    }

    public void schedule() {
        if (scheduled.compareAndSet(false, true))
            worker.execute(
                    () -> {
                        scheduled.set(false);
                        try {
                            for (long drop : query.publishedIds()) sync(drop);
                        } catch (RuntimeException failure) {
                            LoggerFactory.getLogger(getClass())
                                    .warn("同步线索失败 {}", failure.getClass().getSimpleName());
                        }
                    });
    }

    public void refresh(long id) {
        CompletableFuture.runAsync(() -> sync(id), worker).join();
    }

    public void sync(long id) {
        tx.executeWithoutResult(
                status -> {
                    var drop = drops.lockForUpdate(id);
                    if (drop == null
                            || !skins.activeSkin().equals(drop.getSkin())
                            || drop.getStatus() != DropStatus.PUBLISHED) return;
                    var s = assessment.assess(id, drop.getClosesAt());
                    var now = LocalDateTime.now(clock);
                    boolean frozen = draw.isFrozen(id);
                    for (var e : s.latest().entrySet())
                        if (!s.leads().containsKey(e.getKey()))
                            leads.add(
                                    id,
                                    e.getKey(),
                                    frozen ? LeadStatus.LATE : LeadStatus.PENDING,
                                    e.getValue(),
                                    now);
                    if (frozen) return;
                    for (var lead : s.leads().values()) {
                        Long latest = s.latest().get(lead.userId());
                        var next = lead.status();
                        if (next == LeadStatus.EXCLUDED
                                        && !s.exclusions().containsKey(lead.userId())
                                || next == LeadStatus.PENDING)
                            next = latest == null ? LeadStatus.WITHDRAWN : LeadStatus.PENDING;
                        else if (latest != null
                                && (next == LeadStatus.WITHDRAWN
                                        || (next == LeadStatus.DISMISSED
                                                && lead.reviewedLinkId() < latest)))
                            next = LeadStatus.PENDING;
                        long evidence =
                                next == LeadStatus.PENDING && latest != null
                                        ? latest
                                        : lead.evidenceLinkId();
                        String reason =
                                next == LeadStatus.EXCLUDED
                                        ? s.exclusions().get(lead.userId())
                                        : null;
                        if (next != lead.status()
                                || evidence != lead.evidenceLinkId()
                                || !Objects.equals(reason, lead.exclusionReason()))
                            leads.sync(lead, next, evidence, reason, now);
                    }
                });
    }

    @PreDestroy
    void close() {
        worker.shutdownNow();
    }
}
