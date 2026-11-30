package com.fairdrop.moderation.infrastructure;

import com.fairdrop.moderation.domain.*;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.*;

@Repository
public class JdbcLeadRepository implements LeadRepository {
    private final JdbcClient db;

    public JdbcLeadRepository(JdbcClient db) {
        this.db = db;
    }

    public List<ScalperLead> forDrop(long drop) {
        return db.sql("SELECT * FROM fd_scalper_lead WHERE drop_id=? ORDER BY id")
                .param(drop)
                .query(ScalperLead.class)
                .list();
    }

    public void add(long drop, long user, LeadStatus status, long evidence, LocalDateTime now) {
        db.sql(
                        "INSERT INTO"
                            + " fd_scalper_lead(drop_id,user_id,status,evidence_link_id,created_at,updated_at)"
                            + " VALUES (?,?,?,?,?,?)")
                .params(drop, user, status.name(), evidence, now, now)
                .update();
    }

    public void sync(
            ScalperLead lead, LeadStatus next, long evidence, String reason, LocalDateTime now) {
        if (next != lead.status() && !lead.status().permits(next))
            throw new IllegalStateException("不允许的线索状态变化");
        db.sql(
                        "UPDATE fd_scalper_lead SET"
                            + " status=?,evidence_link_id=?,exclusion_reason=?,updated_at=? WHERE"
                            + " id=? AND status=?")
                .params(next.name(), evidence, reason, now, lead.id(), lead.status().name())
                .update();
    }

    public boolean decide(
            ScalperLead l,
            LeadStatus expected,
            LeadStatus next,
            long reviewed,
            long admin,
            String note,
            String reason,
            LocalDateTime now) {
        return db.sql(
                                """
UPDATE fd_scalper_lead SET status=?,reviewed_link_id=?,reviewer_id=?,note=?,exclusion_reason=?,decided_at=?,updated_at=?
WHERE id=? AND status=?
""")
                        .params(
                                next.name(),
                                reviewed,
                                admin,
                                note,
                                reason,
                                now,
                                now,
                                l.id(),
                                expected.name())
                        .update()
                == 1;
    }
}
