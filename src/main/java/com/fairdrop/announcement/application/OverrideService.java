package com.fairdrop.announcement.application;

import com.fairdrop.announcement.domain.*;
import com.fairdrop.common.BizException;
import com.fairdrop.draw.*;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.*;
import java.time.temporal.ChronoUnit;

@Service
public class OverrideService {
    private final AnnouncementService announcements;
    private final AnnouncementRepository repo;
    private final DrawConfiguration configurations;
    private final Clock clock;

    OverrideService(
            AnnouncementService announcements,
            AnnouncementRepository repo,
            DrawConfiguration configurations,
            Clock clock) {
        this.announcements = announcements;
        this.repo = repo;
        this.configurations = configurations;
        this.clock = clock;
    }

    private AnnouncementCheck eligible(long dropId, int version, long id) {
        announcements.lockDraft(dropId);
        var check = repo.check(id);
        var announcement = repo.version(dropId, version);
        if (announcement == null || check == null || check.announcementId != announcement.id)
            throw BizException.notFound("CHECK_NOT_FOUND", "校验不存在");
        var latest = repo.lastCheck(announcement.id, true);
        if (repo.latest(dropId).version != version || latest == null || latest.id != id)
            throw BizException.conflict("CHECK_NOT_LATEST", "只能放行最新版公告最近完成的校验");
        if (check.verdict == VerdictPolicy.Verdict.CONSISTENT)
            throw BizException.conflict("CHECK_CONSISTENT", "一致的校验无需放行");
        String hash = DrawAlgorithm.hash(configurations.preview(dropId).canonicalJson());
        if (!check.configHash.equals(hash)) throw PublishGateService.stale(check.configHash, hash);
        return check;
    }

    @Transactional
    public AnnouncementOverride request(
            long dropId, int version, long id, String reason, long admin) {
        var check = eligible(dropId, version, id);
        if (repo.override(id) != null) throw BizException.conflict("OVERRIDE_EXISTS", "该次校验已有放行申请");
        var row = new AnnouncementOverride();
        row.checkId = id;
        row.dropId = dropId;
        row.announcementId = check.announcementId;
        row.requestedBy = admin;
        row.requestedAt = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MILLIS);
        row.reason = reason;
        row.status = AnnouncementOverride.Status.REQUESTED;
        repo.insert(row);
        return row;
    }

    @Transactional
    public AnnouncementOverride approve(long dropId, int version, long id, long admin) {
        eligible(dropId, version, id);
        var row = repo.override(id);
        if (row == null) throw BizException.notFound("OVERRIDE_NOT_FOUND", "放行申请不存在");
        if (row.status != AnnouncementOverride.Status.REQUESTED)
            throw BizException.conflict("OVERRIDE_NOT_REQUESTED", "申请不在待确认状态");
        if (row.requestedBy == admin)
            throw BizException.conflict("OVERRIDE_SAME_ADMIN", "请另一位管理员确认");
        if (!repo.approve(row, admin, LocalDateTime.now(clock).truncatedTo(ChronoUnit.MILLIS)))
            throw BizException.conflict("OVERRIDE_NOT_REQUESTED", "申请不在待确认状态");
        return repo.override(id);
    }
}
