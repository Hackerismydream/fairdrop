package com.fairdrop.announcement.interfaces;

import com.fairdrop.ai.application.AiCallQueryService.CallInfo;
import com.fairdrop.ai.domain.LlmStatus;
import com.fairdrop.announcement.application.AnnouncementQueryService.*;
import com.fairdrop.announcement.domain.*;
import com.fairdrop.draw.DrawJson;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.time.*;

final class AnnouncementViews {
    static String time(LocalDateTime at) {
        return at == null ? null : DrawJson.time(at.toInstant(ZoneOffset.ofHours(8)));
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    record OverrideView(
            long id,
            long checkId,
            AnnouncementOverride.Status status,
            String reason,
            long requestedBy,
            String requestedAt,
            Long approvedBy,
            String approvedAt) {
        static OverrideView of(AnnouncementOverride r) {
            return r == null
                    ? null
                    : new OverrideView(
                            r.id,
                            r.checkId,
                            r.status,
                            r.reason,
                            r.requestedBy,
                            time(r.requestedAt),
                            r.approvedBy,
                            time(r.approvedAt));
        }
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    record CallView(
            long id,
            LlmStatus status,
            String model,
            String promptVersion,
            Integer latencyMs,
            String costYuan) {
        static CallView of(CallInfo c) {
            return c == null
                    ? null
                    : new CallView(
                            c.id(),
                            c.status(),
                            c.model(),
                            c.promptVersion(),
                            c.latencyMs(),
                            c.costMicroYuan() == null
                                    ? null
                                    : BigDecimal.valueOf(c.costMicroYuan(), 6).toPlainString());
        }
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    record CheckView(
            long id,
            long announcementId,
            int version,
            int attempt,
            AnnouncementCheck.Status status,
            VerdictPolicy.Verdict verdict,
            String reasonCode,
            String configHash,
            boolean configIsCurrent,
            JsonNode fields,
            CallView aiCall,
            long requestedBy,
            String startedAt,
            String finishedAt,
            OverrideView override) {
        static CheckView of(Check c) {
            if (c == null) return null;
            var r = c.row();
            return new CheckView(
                    r.id,
                    r.announcementId,
                    c.version(),
                    r.attempt,
                    r.status,
                    r.verdict,
                    r.reasonCode,
                    r.configHash,
                    c.current(),
                    c.fields(),
                    CallView.of(c.call()),
                    r.requestedBy,
                    time(r.startedAt),
                    time(r.finishedAt),
                    OverrideView.of(c.override()));
        }
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    record AnnouncementView(
            long id,
            long dropId,
            int version,
            String title,
            String body,
            String bodySha256,
            Announcement.Status status,
            long createdBy,
            String createdAt,
            String publishedAt,
            CheckView latestCheck) {
        static AnnouncementView of(Version v) {
            var r = v.row();
            return new AnnouncementView(
                    r.id,
                    r.dropId,
                    r.version,
                    r.title,
                    r.body,
                    r.bodySha256,
                    r.status,
                    r.createdBy,
                    time(r.createdAt),
                    time(r.publishedAt),
                    CheckView.of(v.latest()));
        }
    }

    record PublicOverride(String reason, String approvedAt, JsonNode fields) {}

    @JsonInclude(JsonInclude.Include.ALWAYS)
    record Verification(
            String verdict,
            String checkedAt,
            String model,
            String promptVersion,
            PublicOverride override) {}

    record PublicView(
            long dropId,
            int version,
            String title,
            String body,
            String bodySha256,
            String publishedAt,
            String configHash,
            Verification verification) {
        static PublicView of(Published p) {
            var a = p.anchor();
            var r = p.row();
            var o = p.override();
            var override =
                    o == null
                            ? null
                            : new PublicOverride(
                                    o.get("reason").asText(),
                                    o.get("approvedAt").asText(),
                                    o.get("fields"));
            return new PublicView(
                    r.dropId,
                    r.version,
                    r.title,
                    r.body,
                    a.get("bodySha256").asText(),
                    a.get("publishedAt").asText(),
                    a.get("configHash").asText(),
                    new Verification(
                            a.get("verdict").asText(),
                            p.checkedAt(),
                            p.call() == null ? null : p.call().model(),
                            p.call() == null ? null : p.call().promptVersion(),
                            override));
        }
    }

    private AnnouncementViews() {}
}
