package com.fairdrop.announcement.application;

import com.fairdrop.announcement.domain.*;
import com.fairdrop.common.BizException;
import com.fairdrop.draw.DrawAlgorithm;
import com.fairdrop.drop.*;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

@Service
public class AnnouncementService {
    private final AnnouncementRepository repo;
    private final DropQueryService drops;
    private final DropStateService states;
    private final Clock clock;

    AnnouncementService(
            AnnouncementRepository repo,
            DropQueryService drops,
            DropStateService states,
            Clock clock) {
        this.repo = repo;
        this.drops = drops;
        this.states = states;
        this.clock = clock;
    }

    void lockDraft(long dropId) {
        states.lockForUpdate(dropId);
        if (drops.requireInActiveSkin(dropId).getStatus() != DropStatus.DRAFT)
            throw BizException.conflict("DROP_NOT_DRAFT", "只可修改草稿发售");
    }

    Announcement requireVersion(long dropId, int version) {
        var row = repo.version(dropId, version);
        if (row == null) throw BizException.notFound("ANNOUNCEMENT_NOT_FOUND", "公告不存在");
        return row;
    }

    @Transactional
    public Announcement create(long dropId, String title, String body, long admin) {
        lockDraft(dropId);
        var latest = repo.latest(dropId);
        var row = new Announcement();
        row.dropId = dropId;
        row.version = latest == null ? 1 : latest.version + 1;
        row.title = title;
        row.body = body;
        row.bodySha256 = DrawAlgorithm.hash(title + "\n" + body);
        row.status = Announcement.Status.DRAFT;
        row.createdBy = admin;
        row.createdAt = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MILLIS);
        repo.insert(row);
        return row;
    }
}
