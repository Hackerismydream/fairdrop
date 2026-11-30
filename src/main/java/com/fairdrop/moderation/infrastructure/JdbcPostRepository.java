package com.fairdrop.moderation.infrastructure;

import com.fairdrop.moderation.domain.*;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.*;

@Repository
public class JdbcPostRepository implements PostRepository {
    private static final String QUEUED = " status IN ('QUEUED_HIDDEN','QUEUED_VISIBLE') ";
    private final JdbcClient db;

    public JdbcPostRepository(JdbcClient db) {
        this.db = db;
    }

    public Optional<Post> get(long id) {
        return db.sql("SELECT * FROM fd_post WHERE id=?").param(id).query(Post.class).optional();
    }

    public Optional<Post> existing(long author, String clientId) {
        return db.sql("SELECT * FROM fd_post WHERE author_id=? AND client_request_id=?")
                .params(author, clientId)
                .query(Post.class)
                .optional();
    }

    public long countSince(long author, LocalDateTime since) {
        return db.sql("SELECT COUNT(*) FROM fd_post WHERE author_id=? AND created_at>=?")
                .params(author, since)
                .query(Long.class)
                .single();
    }

    public Created insert(NewPost p) {
        boolean fresh = true;
        try {
            db.sql(
                            """
INSERT INTO fd_post(drop_id,parent_id,kind,author_id,content,content_sha256,client_request_id,publish_policy,
    policy_reason,status,rule_version,rule_verdict,rule_hits,next_dispatch_at,created_at,updated_at)
VALUES (?,?,?,?,?,SHA2(?,256),?,?,?,?,?,?,?,?,?,?)
""")
                    .params(
                            p.dropId(),
                            p.parentId(),
                            p.parentId() == null ? "POST" : "COMMENT",
                            p.authorId(),
                            p.content(),
                            p.content(),
                            p.clientId(),
                            p.policy(),
                            p.reason(),
                            p.policy().equals("PRE") ? "QUEUED_HIDDEN" : "QUEUED_VISIBLE",
                            p.ruleVersion(),
                            p.rule().verdict(),
                            String.join(",", p.rule().hits()),
                            p.now(),
                            p.now(),
                            p.now())
                    .update();
        } catch (DuplicateKeyException raced) {
            fresh = false;
        }
        return new Created(existing(p.authorId(), p.clientId()).orElseThrow(), fresh);
    }

    public Page<Post> list(Filter f, int size, long offset, boolean asc) {
        var where = new StringBuilder(" FROM fd_post WHERE 1=1");
        var args = new HashMap<String, Object>();
        filter(where, args, "drop_id=:drop", "drop", f.dropId());
        filter(where, args, "parent_id=:parent", "parent", f.parentId());
        filter(where, args, "author_id=:author", "author", f.authorId());
        filter(where, args, "kind=:kind", "kind", f.kind());
        filter(where, args, "status IN (:statuses)", "statuses", f.statuses());
        filter(where, args, "auto_stage=:stage", "stage", f.autoStage());
        filter(where, args, "decided_by=:decided", "decided", f.decidedBy());
        filter(where, args, "created_at>=:start", "start", f.from());
        filter(where, args, "created_at<:end", "end", f.to());
        long total = db.sql("SELECT COUNT(*)" + where).params(args).query(Long.class).single();
        var items =
                db.sql(
                                "SELECT *"
                                        + where
                                        + " ORDER BY id "
                                        + (asc ? "ASC" : "DESC")
                                        + " LIMIT :limit OFFSET :offset")
                        .params(args)
                        .param("limit", size)
                        .param("offset", offset)
                        .query(Post.class)
                        .list();
        return new Page<>(items, total);
    }

    private void filter(
            StringBuilder query,
            Map<String, Object> args,
            String clause,
            String name,
            Object value) {
        if (value != null) {
            query.append(" AND ").append(clause);
            args.put(name, value);
        }
    }

    public List<Dispatch> due(LocalDateTime now, int limit) {
        return db.sql(
                        "SELECT id,dispatch_count,next_dispatch_at FROM fd_post WHERE"
                                + " next_dispatch_at<=? ORDER BY next_dispatch_at,id LIMIT ?")
                .params(now, limit)
                .query(Dispatch.class)
                .list();
    }

    public void dispatched(Dispatch observed, LocalDateTime now, LocalDateTime retry) {
        boolean confirmed = retry == null;
        // A consumer can finish or defer a lease before the broker confirm reaches the relay.
        db.sql(
                        """
UPDATE fd_post SET next_dispatch_at=IF(next_dispatch_at=?, ?, next_dispatch_at), dispatch_count=dispatch_count+?,
    last_dispatched_at=IF(?, ?, last_dispatched_at),updated_at=?
WHERE id=? AND dispatch_count=? AND (next_dispatch_at=? OR ?)
""")
                .params(
                        observed.nextDispatchAt(),
                        retry,
                        confirmed ? 1 : 0,
                        confirmed,
                        now,
                        now,
                        observed.id(),
                        observed.dispatchCount(),
                        observed.nextDispatchAt(),
                        confirmed)
                .update();
    }

    public boolean defer(long id, int attempt, LocalDateTime when) {
        return db.sql(
                                "UPDATE fd_post SET"
                                    + " next_dispatch_at=GREATEST(COALESCE(next_dispatch_at,?),?)"
                                    + " WHERE id=? AND model_attempt=? AND "
                                        + QUEUED)
                        .params(when, when, id, attempt)
                        .update()
                == 1;
    }

    public boolean redispatch(long id, LocalDateTime now) {
        return db.sql("UPDATE fd_post SET next_dispatch_at=? WHERE id=? AND " + QUEUED)
                        .params(now, id)
                        .update()
                == 1;
    }

    public boolean claim(long id, int seen, int max, LocalDateTime now, LocalDateTime expired) {
        return db.sql(
                                "UPDATE fd_post SET"
                                    + " model_attempt=model_attempt+1,model_claimed_at=? WHERE id=?"
                                    + " AND "
                                        + QUEUED
                                        + " AND model_attempt=? AND model_attempt<? AND"
                                        + " (model_claimed_at IS NULL OR model_claimed_at<=?)")
                        .params(now, id, seen, max, expired)
                        .update()
                == 1;
    }

    public boolean conclude(long id, ModerationChain.Outcome o, LocalDateTime now) {
        var m = o.model();
        String finalVerdict =
                switch (o.outcome()) {
                    case "PASS" -> "NORMAL";
                    case "BLOCK" -> "SCALPER";
                    default -> null;
                };
        String status =
                finalVerdict == null
                        ? "IN_REVIEW"
                        : finalVerdict.equals("NORMAL") ? "VISIBLE" : "REMOVED";
        var labels = new ArrayList<String>();
        if (m != null) {
            labels.addAll(m.categories());
            labels.addAll(m.evasion());
        }
        return db.sql(
                                """
UPDATE fd_post SET status=?,model_status=?,model_verdict=?,model_labels=?,ai_call_id=?,prompt_version=?,
   keyword_hit=?,auto_outcome=?,auto_stage=?,auto_at=?,final_verdict=?,decided_by=?,decided_at=?,
   next_dispatch_at=NULL,model_claimed_at=NULL,updated_at=? WHERE id=? AND
"""
                                        + QUEUED)
                        .params(
                                status,
                                m == null ? null : m.status(),
                                m == null ? null : m.verdict(),
                                m == null ? null : String.join(",", labels),
                                m == null ? null : m.id(),
                                m == null ? null : m.promptVersion(),
                                o.keywordHit(),
                                o.outcome(),
                                o.stage(),
                                now,
                                finalVerdict,
                                finalVerdict == null ? null : o.stage(),
                                finalVerdict == null ? null : now,
                                now,
                                id)
                        .update()
                == 1;
    }

    public boolean judge(long id, PostStatus expected, String decision, LocalDateTime now) {
        var target = decision.equals("NORMAL") ? PostStatus.VISIBLE : PostStatus.REMOVED;
        if (!expected.permits(target)) return false;
        return db.sql(
                                """
UPDATE fd_post SET status=?,final_verdict=?,decided_by='HUMAN',decided_at=?,next_dispatch_at=NULL,
  model_claimed_at=NULL,updated_at=? WHERE id=? AND status=?
""")
                        .params(target.name(), decision, now, now, id, expected.name())
                        .update()
                == 1;
    }

    public boolean hasPosts() {
        return db.sql("SELECT EXISTS(SELECT 1 FROM fd_post)").query(Boolean.class).single();
    }

    public long queuedBetween(LocalDateTime from, LocalDateTime to) {
        return db.sql(
                        "SELECT COUNT(*) FROM fd_post WHERE "
                                + QUEUED
                                + " AND created_at>=? AND created_at<?")
                .params(from, to)
                .query(Long.class)
                .single();
    }
}
