package com.fairdrop.announcement.application;

import com.fairdrop.announcement.domain.*;
import com.fairdrop.common.BizException;
import com.fairdrop.draw.*;
import com.fairdrop.drop.*;
import com.fasterxml.jackson.annotation.JsonInclude;

import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;

@Service
@Order(200)
public class PublishGateService implements PublishHook {
    private final AnnouncementRepository repo;
    private final AnnouncementProperties properties;
    private final DropQueryService drops;
    private final DrawConfiguration configurations;
    private final CommitLog log;
    private final Clock clock;
    private final AnnouncementJson json;

    PublishGateService(
            AnnouncementRepository repo,
            AnnouncementProperties properties,
            DropQueryService drops,
            DrawConfiguration configurations,
            CommitLog log,
            Clock clock,
            AnnouncementJson json) {
        this.repo = repo;
        this.properties = properties;
        this.drops = drops;
        this.configurations = configurations;
        this.log = log;
        this.clock = clock;
        this.json = json;
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Gate(
            boolean required,
            boolean ready,
            String code,
            Integer announcementVersion,
            Long checkId,
            VerdictPolicy.Verdict verdict,
            String reasonCode,
            AnnouncementOverride.Status overrideStatus,
            String checkedConfigHash,
            String currentConfigHash) {}

    private record Decision(
            Announcement row, AnnouncementCheck check, AnnouncementOverride override, String hash) {
        String rejection() {
            if (row == null) return "ANNOUNCEMENT_REQUIRED";
            if (check == null) return "ANNOUNCEMENT_NOT_CHECKED";
            if (!check.configHash.equals(hash)) return "ANNOUNCEMENT_STALE";
            if (check.verdict == VerdictPolicy.Verdict.CONSISTENT
                    || override != null && override.status == AnnouncementOverride.Status.APPROVED)
                return null;
            return "ANNOUNCEMENT_BLOCKED";
        }
    }

    private Decision decide(PublishingDrop drop) {
        var row = repo.latest(drop.id());
        var check = row == null ? null : repo.lastCheck(row.id, true);
        var override = check == null ? null : repo.override(check.id);
        return new Decision(
                row,
                check,
                override,
                DrawAlgorithm.hash(configurations.preview(drop).canonicalJson()));
    }

    @Transactional(readOnly = true)
    public Gate gate(long id) {
        var drop = drops.requireInActiveSkin(id);
        if (drop.getStatus() != DropStatus.DRAFT)
            return new Gate(
                    properties.required(),
                    false,
                    "DROP_NOT_DRAFT",
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null);
        var d = decide(drops.publishingView(drop));
        var c = d.check;
        String code = properties.required() ? d.rejection() : null;
        return new Gate(
                properties.required(),
                code == null,
                code,
                d.row == null ? null : d.row.version,
                c == null ? null : c.id,
                c == null ? null : c.verdict,
                c == null ? null : c.reasonCode,
                d.override == null ? null : d.override.status,
                c == null ? null : c.configHash,
                d.hash);
    }

    static BizException stale(String checked, String current) {
        return BizException.conflict("ANNOUNCEMENT_STALE", "配置有变化，请重新校验")
                .with("checkedConfigHash", checked)
                .with("currentConfigHash", current);
    }

    @Override
    public void onPublishing(PublishingDrop drop) {
        var d = decide(drop);
        String rejection = d.rejection();
        if (rejection != null) {
            if (!properties.required()) return;
            throw switch (rejection) {
                case "ANNOUNCEMENT_REQUIRED" -> BizException.conflict(rejection, "请先创建公告");
                case "ANNOUNCEMENT_NOT_CHECKED" -> BizException.conflict(rejection, "请先完成公告校验");
                case "ANNOUNCEMENT_STALE" -> stale(d.check.configHash, d.hash);
                default ->
                        BizException.conflict(rejection, "公告需要两位管理员确认")
                                .with("verdict", d.check.verdict)
                                .with("reasonCode", d.check.reasonCode)
                                .with("checkId", d.check.id);
            };
        }
        Instant at = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        String override =
                d.check.verdict == VerdictPolicy.Verdict.CONSISTENT
                        ? null
                        : overrideRecord(d.check, d.override);
        String anchor =
                DrawJson.canonical(
                        new Anchor(
                                "announcement",
                                1,
                                drop.id(),
                                d.row.id,
                                d.row.version,
                                d.row.bodySha256,
                                d.hash,
                                d.check.id,
                                d.check.verdict,
                                override == null ? null : DrawAlgorithm.hash(override),
                                DrawJson.time(at)));
        if (!repo.publish(
                d.row, LocalDateTime.ofInstant(at, ZoneOffset.ofHours(8)), anchor, override))
            throw new IllegalStateException("公告发布状态冲突");
        log.appendAnchor(drop.skin(), drop.id(), anchor, at);
    }

    private record Anchor(
            String type,
            int anchorVersion,
            long dropId,
            long announcementId,
            int version,
            String bodySha256,
            String configHash,
            long checkId,
            VerdictPolicy.Verdict verdict,
            String overrideSha256,
            String publishedAt) {}

    private String overrideRecord(AnnouncementCheck check, AnnouncementOverride row) {
        var fields = new LinkedHashSet<String>();
        json.read(check.fields)
                .forEach(
                        f -> {
                            if (!f.path("status").asText().equals("MATCH"))
                                fields.add(f.get("field").asText());
                        });
        return DrawJson.canonical(
                Map.of(
                        "checkId",
                        check.id,
                        "reason",
                        row.reason,
                        "fields",
                        fields,
                        "requestedAt",
                        AnnouncementJson.time(row.requestedAt),
                        "approvedAt",
                        AnnouncementJson.time(row.approvedAt)));
    }
}
