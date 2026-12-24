package com.fairdrop.announcement.infrastructure;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.fairdrop.announcement.domain.*;

import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;

@Repository
class SqlAnnouncementRepository implements AnnouncementRepository {
    private final AnnouncementMapper announcements;
    private final AnnouncementCheckMapper checks;
    private final AnnouncementOverrideMapper overrides;

    SqlAnnouncementRepository(
            AnnouncementMapper announcements,
            AnnouncementCheckMapper checks,
            AnnouncementOverrideMapper overrides) {
        this.announcements = announcements;
        this.checks = checks;
        this.overrides = overrides;
    }

    private QueryWrapper<Announcement> versionsOf(long dropId) {
        return new QueryWrapper<Announcement>().eq("drop_id", dropId).orderByDesc("version");
    }

    public List<Announcement> versions(long dropId) {
        return announcements.selectList(versionsOf(dropId));
    }

    public Announcement latest(long dropId) {
        return announcements.selectOne(versionsOf(dropId).last("LIMIT 1"));
    }

    public Announcement version(long dropId, int version) {
        return announcements.selectOne(
                new QueryWrapper<Announcement>().eq("drop_id", dropId).eq("version", version));
    }

    public Announcement published(long dropId) {
        return announcements.selectOne(
                new QueryWrapper<Announcement>().eq("published_drop_id", dropId));
    }

    public void insert(Announcement row) {
        announcements.insert(row);
    }

    public boolean publish(Announcement row, LocalDateTime at, String anchor, String override) {
        row.status.requireTransition(Announcement.Status.PUBLISHED);
        return announcements.update(
                        new UpdateWrapper<Announcement>()
                                .eq("id", row.id)
                                .eq("status", row.status.name())
                                .set("status", "PUBLISHED")
                                .set("published_at", at)
                                .set("anchor_json", anchor)
                                .set("override_record_json", override))
                == 1;
    }

    public AnnouncementCheck check(long id) {
        return checks.selectById(id);
    }

    private QueryWrapper<AnnouncementCheck> attempts(long id) {
        return new QueryWrapper<AnnouncementCheck>()
                .eq("announcement_id", id)
                .orderByDesc("attempt");
    }

    public AnnouncementCheck lastCheck(long id, boolean doneOnly) {
        return checks.selectOne(attempts(id).eq(doneOnly, "status", "DONE").last("LIMIT 1"));
    }

    public List<AnnouncementCheck> checks(long id) {
        return checks.selectList(attempts(id));
    }

    public void abortStale(long id, LocalDateTime before, LocalDateTime at) {
        AnnouncementCheck.Status.RUNNING.requireTransition(AnnouncementCheck.Status.ABORTED);
        checks.update(
                new UpdateWrapper<AnnouncementCheck>()
                        .eq("announcement_id", id)
                        .eq("status", "RUNNING")
                        .lt("started_at", before)
                        .set("status", "ABORTED")
                        .set("finished_at", at));
    }

    public void insert(AnnouncementCheck row) {
        checks.insert(row);
    }

    public boolean finish(AnnouncementCheck row) {
        row.status.requireTransition(AnnouncementCheck.Status.DONE);
        return checks.update(
                        new UpdateWrapper<AnnouncementCheck>()
                                .eq("id", row.id)
                                .eq("status", "RUNNING")
                                .set("status", "DONE")
                                .set("verdict", row.verdict.name())
                                .set("reason_code", row.reasonCode)
                                .set("fields", row.fields)
                                .set("ai_call_id", row.aiCallId)
                                .set("prompt_version", row.promptVersion)
                                .set("finished_at", row.finishedAt))
                == 1;
    }

    public AnnouncementOverride override(long id) {
        return overrides.selectOne(new QueryWrapper<AnnouncementOverride>().eq("check_id", id));
    }

    public void insert(AnnouncementOverride row) {
        overrides.insert(row);
    }

    public boolean approve(AnnouncementOverride row, long admin, LocalDateTime at) {
        row.status.requireTransition(AnnouncementOverride.Status.APPROVED);
        return overrides.update(
                        new UpdateWrapper<AnnouncementOverride>()
                                .eq("id", row.id)
                                .eq("status", "REQUESTED")
                                .ne("requested_by", admin)
                                .set("status", "APPROVED")
                                .set("approved_by", admin)
                                .set("approved_at", at))
                == 1;
    }
}
