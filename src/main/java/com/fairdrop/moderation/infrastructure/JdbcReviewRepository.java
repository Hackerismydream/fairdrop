package com.fairdrop.moderation.infrastructure;

import com.fairdrop.moderation.domain.*;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.*;

@Repository
public class JdbcReviewRepository implements ReviewRepository {
    private final JdbcClient db;

    public JdbcReviewRepository(JdbcClient db) {
        this.db = db;
    }

    public void open(Post post, String reason, Set<Long> candidates, LocalDateTime now) {
        db.sql(
                        """
INSERT INTO fd_post_review(post_id,post_created_at,reason,status,from_status,candidate_user_ids,created_at)
VALUES (?,?,?,'OPEN',?,?,?)
""")
                .params(
                        post.id(),
                        post.createdAt(),
                        reason,
                        post.status().name(),
                        candidates.toString(),
                        now)
                .update();
    }

    public void finish(
            Post p, String decision, List<String> labels, long admin, LocalDateTime now) {
        String codes = String.join(",", labels);
        if (p.status() == PostStatus.IN_REVIEW) {
            if (db.sql(
                                    """
UPDATE fd_post_review SET status='DONE',decision=?,labels=?,reviewer_id=?,decided_at=?
WHERE post_id=? AND status='OPEN'
""")
                            .params(decision, codes, admin, now, p.id())
                            .update()
                    != 1) throw new IllegalStateException("缺少待审任务");
        } else {
            db.sql(
                            """
INSERT INTO fd_post_review(post_id,post_created_at,reason,status,from_status,decision,labels,reviewer_id,created_at,decided_at)
VALUES (?,?,?,'DONE',?,?,?,?,?,?)
""")
                    .params(
                            p.id(),
                            p.createdAt(),
                            p.status().queued() ? "DIRECT" : "REJUDGE",
                            p.status().name(),
                            decision,
                            codes,
                            admin,
                            now,
                            now)
                    .update();
        }
    }

    public List<Set<Long>> candidates(LocalDateTime from, LocalDateTime to) {
        return db
                .sql(
                        """
SELECT candidate_user_ids FROM fd_post_review WHERE status='OPEN' AND post_created_at>=? AND post_created_at<?
""")
                .params(from, to)
                .query(String.class)
                .list()
                .stream()
                .map(
                        raw -> {
                            Set<Long> ids = new HashSet<>();
                            for (String s : raw.substring(1, raw.length() - 1).split(","))
                                if (!s.isBlank()) ids.add(Long.valueOf(s.strip()));
                            return ids;
                        })
                .toList();
    }

    public PostRepository.Page<PostReview> page(ReviewStatus status, int size, long offset) {
        var total =
                db.sql("SELECT COUNT(*) FROM fd_post_review WHERE status=?")
                        .param(status.name())
                        .query(Long.class)
                        .single();
        var items =
                db.sql(
                                "SELECT * FROM fd_post_review WHERE status=? ORDER BY created_at,id"
                                    + " LIMIT ? OFFSET ?")
                        .params(status.name(), size, offset)
                        .query(PostReview.class)
                        .list();
        return new PostRepository.Page<>(items, total);
    }

    public List<PostReview> decisions(LocalDateTime from, LocalDateTime to) {
        return db.sql(
                        "SELECT * FROM fd_post_review WHERE decided_at>=? AND decided_at<? ORDER BY"
                            + " id")
                .params(from, to)
                .query(PostReview.class)
                .list();
    }
}
