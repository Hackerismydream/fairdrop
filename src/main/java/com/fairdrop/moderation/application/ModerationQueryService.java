package com.fairdrop.moderation.application;

import com.fairdrop.common.*;
import com.fairdrop.moderation.domain.*;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.*;
import java.util.*;

@Service
public class ModerationQueryService {
    private final PostRepository posts;
    private final ReviewRepository reviews;
    private final UserDirectory users;
    private final ModerationStatistics stats;
    private final ThrottleService throttle;
    private final Clock clock;
    private final ObjectMapper json;

    public ModerationQueryService(
            PostRepository posts,
            ReviewRepository reviews,
            UserDirectory users,
            ModerationStatistics stats,
            ThrottleService throttle,
            Clock clock,
            ObjectMapper json) {
        this.posts = posts;
        this.reviews = reviews;
        this.users = users;
        this.stats = stats;
        this.throttle = throttle;
        this.clock = clock;
        this.json = json;
    }

    static List<String> codes(String raw) {
        return raw == null || raw.isBlank() ? List.of() : List.of(raw.split(","));
    }

    record Rule(String version, String verdict, List<String> hits) {}

    record Model(
            String status,
            String verdict,
            List<String> labels,
            Long aiCallId,
            String promptVersion,
            int attempt) {}

    record Auto(String outcome, String stage, OffsetDateTime at) {}

    record Final(String verdict, String decidedBy, OffsetDateTime at) {}

    public Map<String, Object> view(Post p, UserDirectory.Brief author) {
        var v = new LinkedHashMap<String, Object>();
        v.put("id", p.id());
        v.put("dropId", p.dropId());
        v.put("kind", p.kind());
        v.put("parentId", p.parentId());
        v.put("author", author);
        v.put("content", p.content());
        v.put("status", p.status());
        v.put("publishPolicy", p.publishPolicy());
        v.put("policyReason", p.policyReason());
        v.put("rule", new Rule(p.ruleVersion(), p.ruleVerdict(), codes(p.ruleHits())));
        v.put(
                "model",
                p.modelStatus() == null
                        ? null
                        : new Model(
                                p.modelStatus(),
                                p.modelVerdict(),
                                codes(p.modelLabels()),
                                p.aiCallId(),
                                p.promptVersion(),
                                p.modelAttempt()));
        v.put("keywordHit", p.keywordHit());
        v.put(
                "auto",
                p.autoAt() == null
                        ? null
                        : new Auto(
                                p.autoOutcome(), p.autoStage(), ScalperLeadQuery.time(p.autoAt())));
        v.put(
                "final",
                p.decidedAt() == null
                        ? null
                        : new Final(
                                p.finalVerdict(),
                                p.decidedBy(),
                                ScalperLeadQuery.time(p.decidedAt())));
        v.put("dispatchCount", p.dispatchCount());
        v.put("createdAt", ScalperLeadQuery.time(p.createdAt()));
        return v;
    }

    public Map<String, Object> view(Post p) {
        return view(p, users.briefs(List.of(p.authorId())).get(p.authorId()));
    }

    public PageResult<?> page(PostRepository.Filter filter, int page, int size) {
        var found = posts.list(filter, size, PageResult.offsetOf(page, size), false);
        var authors = users.briefs(found.items().stream().map(Post::authorId).distinct().toList());
        return new PageResult<>(
                found.items().stream().map(p -> view(p, authors.get(p.authorId()))).toList(),
                found.total(),
                page,
                size);
    }

    record Review(
            long id,
            String reason,
            ReviewStatus status,
            OffsetDateTime createdAt,
            String decision,
            List<String> labels,
            Long reviewerId,
            OffsetDateTime decidedAt,
            Map<String, Object> post) {}

    public PageResult<?> reviews(ReviewStatus status, int page, int size) {
        var found = reviews.page(status, size, PageResult.offsetOf(page, size));
        return new PageResult<>(
                found.items().stream()
                        .map(
                                r ->
                                        new Review(
                                                r.id(),
                                                r.reason(),
                                                r.status(),
                                                ScalperLeadQuery.time(r.createdAt()),
                                                r.decision(),
                                                codes(r.labels()),
                                                r.reviewerId(),
                                                ScalperLeadQuery.time(r.decidedAt()),
                                                view(posts.get(r.postId()).orElseThrow())))
                        .toList(),
                found.total(),
                page,
                size);
    }

    public void redispatch(long id) {
        if (posts.redispatch(id, LocalDateTime.now(clock))) return;
        if (posts.get(id).isEmpty()) throw PostService.missing();
        throw BizException.conflict("POST_NOT_QUEUED", "帖子已结束排队");
    }

    public record Range(LocalDateTime from, LocalDateTime to) {}

    public Range range(OffsetDateTime from, OffsetDateTime to) {
        var end = to == null ? LocalDateTime.now(clock) : local(to);
        var start = from == null ? end.minusDays(1) : local(from);
        if (!start.isBefore(end) || end.isAfter(start.plusDays(31)))
            throw BizException.badRequest("INVALID_REQUEST", "时间范围须在 31 天以内");
        return new Range(start, end);
    }

    public static LocalDateTime local(OffsetDateTime t) {
        return t == null ? null : t.withOffsetSameInstant(ZoneOffset.ofHours(8)).toLocalDateTime();
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    record QueueView(Long ready, Long unacked, Long deadLetters) {}

    record WindowView(long dropId, String kind, OffsetDateTime from, OffsetDateTime to) {}

    record ThrottleView(String mode, int consumers, int maxPerSecond, WindowView window) {}

    public Object stats(Range range) {
        var counts = stats.summarize(range.from(), range.to(), LocalDateTime.now(clock));
        counts.put("from", ScalperLeadQuery.time(range.from()));
        counts.put("to", ScalperLeadQuery.time(range.to()));
        var depth = stats.queue();
        counts.put(
                "queue",
                new QueueView(depth.get("ready"), depth.get("unacked"), depth.get("deadLetters")));
        var state = throttle.state();
        var period = state.window();
        var window =
                period == null
                        ? null
                        : new WindowView(
                                period.dropId(),
                                period.kind(),
                                ScalperLeadQuery.time(period.from()),
                                ScalperLeadQuery.time(period.to()));
        counts.put(
                "throttle",
                new ThrottleView(state.mode(), state.consumers(), state.maxPerSecond(), window));
        return counts;
    }

    public String export(Range range) {
        var latest = new LinkedHashMap<Long, PostReview>();
        reviews.decisions(range.from(), range.to()).forEach(r -> latest.put(r.postId(), r));
        var result = new StringBuilder();
        for (var review : latest.values()) {
            var p = posts.get(review.postId()).orElseThrow();
            String escaped =
                    p.content()
                            .replace("<<<正文开始>>>", "<<<已移除>>>")
                            .replace("<<<正文结束>>>", "<<<已移除>>>");
            try {
                String key =
                        HexFormat.of()
                                .formatHex(
                                        MessageDigest.getInstance("SHA-256")
                                                .digest(escaped.getBytes(StandardCharsets.UTF_8)));
                result.append(
                                json.writeValueAsString(
                                        Map.of(
                                                "id",
                                                "H-" + p.id(),
                                                "split",
                                                "human",
                                                "label",
                                                review.decision(),
                                                "kind",
                                                p.kind(),
                                                "content",
                                                p.content(),
                                                "contacts",
                                                List.of(),
                                                "tags",
                                                codes(review.labels()),
                                                "source",
                                                "human:" + review.id(),
                                                "promptKey",
                                                key)))
                        .append('\n');
            } catch (NoSuchAlgorithmException | JsonProcessingException e) {
                throw new IllegalStateException(e);
            }
        }
        return result.toString();
    }
}
