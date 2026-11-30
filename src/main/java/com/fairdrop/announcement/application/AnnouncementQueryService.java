package com.fairdrop.announcement.application;

import com.fairdrop.ai.application.AiCallQueryService;
import com.fairdrop.ai.application.AiCallQueryService.CallInfo;
import com.fairdrop.announcement.domain.*;
import com.fairdrop.common.BizException;
import com.fairdrop.draw.*;
import com.fairdrop.drop.*;
import com.fasterxml.jackson.databind.JsonNode;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@Transactional(readOnly = true)
public class AnnouncementQueryService {
    public record Check(
            AnnouncementCheck row,
            int version,
            boolean current,
            JsonNode fields,
            CallInfo call,
            AnnouncementOverride override) {}

    public record Version(Announcement row, Check latest) {}

    public record Published(
            Announcement row,
            JsonNode anchor,
            JsonNode override,
            String checkedAt,
            CallInfo call) {}

    private final AnnouncementRepository repo;
    private final DropQueryService drops;
    private final AnnouncementService announcements;
    private final DrawConfiguration configurations;
    private final AiCallQueryService calls;
    private final AnnouncementJson json;

    AnnouncementQueryService(
            AnnouncementRepository repo,
            DropQueryService drops,
            AnnouncementService announcements,
            DrawConfiguration configurations,
            AiCallQueryService calls,
            AnnouncementJson json) {
        this.repo = repo;
        this.drops = drops;
        this.announcements = announcements;
        this.configurations = configurations;
        this.calls = calls;
        this.json = json;
    }

    private String hash(long dropId) {
        var drop = drops.requireInActiveSkin(dropId);
        return drop.getStatus() == DropStatus.DRAFT
                ? DrawAlgorithm.hash(configurations.preview(dropId).canonicalJson())
                : null;
    }

    private Check expand(AnnouncementCheck row, int version, String hash) {
        return row == null
                ? null
                : new Check(
                        row,
                        version,
                        row.configHash.equals(hash),
                        json.read(row.fields),
                        row.aiCallId == null ? null : calls.callInfo(row.aiCallId),
                        repo.override(row.id));
    }

    private Version version(Announcement row, String hash) {
        return new Version(row, expand(repo.lastCheck(row.id, false), row.version, hash));
    }

    public List<Version> versions(long dropId) {
        String hash = hash(dropId);
        return repo.versions(dropId).stream().map(r -> version(r, hash)).toList();
    }

    public Version version(long dropId, int version) {
        String hash = hash(dropId);
        return version(announcements.requireVersion(dropId, version), hash);
    }

    public List<Check> checks(long dropId, int version) {
        String hash = hash(dropId);
        return repo.checks(announcements.requireVersion(dropId, version).id).stream()
                .map(r -> expand(r, version, hash))
                .toList();
    }

    public Check checked(AnnouncementCheck row, int version) {
        return expand(row, version, hash(row.dropId));
    }

    public Published published(long id) {
        drops.requireVisible(id);
        var row = repo.published(id);
        if (row == null) throw BizException.notFound("ANNOUNCEMENT_NOT_FOUND", "没有已发布的公告");
        var anchor = json.read(row.anchorJson);
        var check = repo.check(anchor.get("checkId").asLong());
        return new Published(
                row,
                anchor,
                json.read(row.overrideRecordJson),
                check == null ? null : AnnouncementJson.time(check.finishedAt),
                check == null || check.aiCallId == null ? null : calls.callInfo(check.aiCallId));
    }
}
