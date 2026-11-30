package com.fairdrop.moderation.infrastructure;

import com.fairdrop.moderation.application.ModerationProperties;
import com.fairdrop.moderation.domain.ModerationStatistics;
import com.fairdrop.registration.readiness.RabbitQueueProbe;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.*;
import java.util.*;

@Repository
public class JdbcModerationStatistics implements ModerationStatistics {
    private final JdbcClient db;
    private final RabbitQueueProbe probe;
    private final ModerationProperties config;

    public JdbcModerationStatistics(
            JdbcClient db, RabbitQueueProbe probe, ModerationProperties config) {
        this.db = db;
        this.probe = probe;
        this.config = config;
    }

    private Map<String, Long> counts(String column, LocalDateTime from, LocalDateTime to) {
        var result = new LinkedHashMap<String, Long>();
        db.sql(
                        "SELECT "
                                + column
                                + ",COUNT(*) FROM fd_post WHERE created_at>=? AND created_at<? AND "
                                + column
                                + " IS NOT NULL GROUP BY "
                                + column)
                .params(from, to)
                .query((rs, n) -> Map.entry(rs.getString(1), rs.getLong(2)))
                .list()
                .forEach(e -> result.put(e.getKey(), e.getValue()));
        return result;
    }

    public Map<String, Object> summarize(LocalDateTime from, LocalDateTime to, LocalDateTime now) {
        var result = new LinkedHashMap<String, Object>();
        result.put(
                "posts",
                db.sql("SELECT COUNT(*) FROM fd_post WHERE created_at>=? AND created_at<?")
                        .params(from, to)
                        .query(Long.class)
                        .single());
        result.put("byAutoOutcome", counts("auto_outcome", from, to));
        result.put("byAutoStage", counts("auto_stage", from, to));
        var statuses = counts("model_status", from, to);
        result.put("modelStatus", statuses);
        long total = statuses.values().stream().mapToLong(Long::longValue).sum();
        result.put(
                "degradedRate",
                total == 0 ? 0 : (double) (total - statuses.getOrDefault("OK", 0L)) / total);
        var byReason = new TreeMap<String, Map<String, Long>>();
        var rejudged = new TreeMap<String, Long>();
        long reviewed = 0, direct = 0;
        record Group(String reason, String decision, String stage, long count) {}
        for (var g :
                db.sql(
                                """
SELECT r.reason, r.decision,
       CASE WHEN r.reason = 'REJUDGE' AND EXISTS (
           SELECT 1 FROM fd_post_review prior
           WHERE prior.post_id = r.post_id AND prior.status = 'DONE' AND prior.id < r.id
       ) THEN 'HUMAN' ELSE p.auto_stage END AS stage,
       COUNT(*) count
FROM fd_post_review r JOIN fd_post p ON r.post_id = p.id
WHERE r.decided_at >= ? AND r.decided_at < ? GROUP BY r.reason, r.decision, stage
""")
                        .params(from, to)
                        .query(Group.class)
                        .list()) {
            reviewed += g.count();
            if (g.reason().equals("DIRECT")) direct += g.count();
            else if (g.reason().equals("REJUDGE")) {
                if (g.stage() != null) rejudged.merge(g.stage(), g.count(), Long::sum);
            } else
                byReason.computeIfAbsent(g.reason(), k -> new TreeMap<>())
                        .merge(g.decision(), g.count(), Long::sum);
        }
        result.put(
                "human",
                Map.of(
                        "reviewed",
                        reviewed,
                        "byReason",
                        byReason,
                        "rejudgedByStage",
                        rejudged,
                        "direct",
                        direct));
        result.put(
                "backlog",
                db.sql(
                                """
SELECT COUNT(CASE WHEN status LIKE 'QUEUED%' THEN 1 END) queued,COUNT(CASE WHEN status='IN_REVIEW' THEN 1 END) inReview,
    COALESCE(TIMESTAMPDIFF(SECOND,MIN(CASE WHEN status LIKE 'QUEUED%' THEN created_at END),?),0) oldestQueuedSeconds
FROM fd_post WHERE status IN ('QUEUED_VISIBLE','QUEUED_HIDDEN','IN_REVIEW')
""")
                        .param(now)
                        .query()
                        .singleRow());
        return result;
    }

    public Map<String, Long> queue() {
        var result = new LinkedHashMap<String, Long>();
        result.put("ready", null);
        result.put("unacked", null);
        result.put("deadLetters", null);
        var q = probe.depth(config.rabbit().queue());
        var d = probe.depth(config.rabbit().deadLetterQueue());
        if (q.error() == null && d.error() == null) {
            result.put("ready", q.ready());
            result.put("unacked", q.unacked());
            result.put("deadLetters", d.ready());
        }
        return result;
    }
}
