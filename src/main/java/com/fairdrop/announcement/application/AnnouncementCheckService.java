package com.fairdrop.announcement.application;

import com.fairdrop.announcement.domain.*;
import com.fairdrop.common.BizException;
import com.fairdrop.draw.*;
import com.fairdrop.drop.DropStateService;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.*;
import java.time.temporal.ChronoUnit;

@Service
public class AnnouncementCheckService {
    private final AnnouncementService announcements;
    private final AnnouncementRepository repo;
    private final DrawConfiguration configurations;
    private final ConfigTranslation translator;
    private final AnnouncementEvalService evaluation;
    private final AnnouncementProperties properties;
    private final Clock clock;
    private final TransactionTemplate tx;
    private final DropStateService states;

    AnnouncementCheckService(
            AnnouncementService announcements,
            AnnouncementRepository repo,
            DrawConfiguration configurations,
            ConfigTranslation translator,
            AnnouncementEvalService evaluation,
            AnnouncementProperties properties,
            Clock clock,
            TransactionTemplate tx,
            DropStateService states) {
        this.states = states;
        this.announcements = announcements;
        this.repo = repo;
        this.configurations = configurations;
        this.translator = translator;
        this.evaluation = evaluation;
        this.properties = properties;
        this.clock = clock;
        this.tx = tx;
    }

    private record Attempt(Announcement announcement, AnnouncementCheck check, RuleConfig config) {}

    private Attempt start(long dropId, int version, long admin) {
        announcements.lockDraft(dropId);
        var announcement = announcements.requireVersion(dropId, version);
        if (repo.latest(dropId).version != version)
            throw BizException.conflict("ANNOUNCEMENT_NOT_LATEST", "只能校验最新版公告");
        var snapshot = configurations.preview(dropId);
        var row = new AnnouncementCheck();
        row.startedAt = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MILLIS);
        repo.abortStale(
                announcement.id, row.startedAt.minus(properties.checkStaleAfter()), row.startedAt);
        var previous = repo.lastCheck(announcement.id, false);
        row.announcementId = announcement.id;
        row.dropId = dropId;
        row.attempt = previous == null ? 1 : previous.attempt + 1;
        row.configSnapshot = snapshot.canonicalJson();
        row.configHash = DrawAlgorithm.hash(row.configSnapshot);
        row.status = AnnouncementCheck.Status.RUNNING;
        row.requestedBy = admin;
        try {
            repo.insert(row);
        } catch (DuplicateKeyException e) {
            throw BizException.conflict("CHECK_IN_PROGRESS", "该版公告正在校验");
        }
        return new Attempt(announcement, row, translator.from(snapshot));
    }

    @Transactional(propagation = Propagation.NEVER)
    public AnnouncementCheck check(long dropId, int version, long admin) {
        var attempt = tx.execute(t -> start(dropId, version, admin));
        var row = attempt.check();
        var result =
                evaluation.evaluate(
                        attempt.config(),
                        attempt.announcement().title,
                        attempt.announcement().body,
                        row.startedAt.toLocalDate(),
                        "ANN:" + row.id,
                        Long.toString(row.announcementId),
                        null);
        row.verdict = result.comparison().verdict();
        row.reasonCode = result.comparison().reasonCode();
        row.fields = DrawJson.canonical(result.comparison().fields());
        row.aiCallId = result.call().callId();
        row.promptVersion = result.call().promptVersion();
        tx.executeWithoutResult(
                t -> {
                    // Serialize the newest DONE check with publication and override decisions.
                    states.lockForUpdate(dropId);
                    row.finishedAt = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MILLIS);
                    if (!repo.finish(row))
                        throw BizException.conflict("CHECK_ABORTED", "校验已过期，请重试");
                });
        row.status = AnnouncementCheck.Status.DONE;
        return row;
    }
}
