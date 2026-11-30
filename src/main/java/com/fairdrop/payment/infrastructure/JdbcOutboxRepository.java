package com.fairdrop.payment.infrastructure;

import com.fairdrop.payment.domain.*;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.*;

@Repository
class JdbcOutboxRepository implements OutboxRepository {
    private final JdbcClient db;

    JdbcOutboxRepository(JdbcClient db) {
        this.db = db;
    }

    @Override
    public void append(BackfillEvent e) {
        String key = e.dropId() + ":" + e.bucketKey() + ":" + e.slotNo() + ":" + e.nextRound();
        db.sql(
                        """
INSERT INTO fd_outbox(event_type,event_key,payload,status,next_attempt_at)
VALUES ('BACKFILL',?,JSON_OBJECT('dropId',?,'bucketKey',?,'slotNo',?,'nextRound',?),'NEW',NOW(3))
""")
                .params(key, e.dropId(), e.bucketKey(), e.slotNo(), e.nextRound())
                .update();
    }

    @Override
    public List<OutboxEvent> pending() {
        return db.sql(
                        "SELECT id, JSON_UNQUOTE(JSON_EXTRACT(payload,'$.dropId')) AS"
                            + " drop_id,payload FROM fd_outbox WHERE event_type='BACKFILL' AND"
                            + " status='NEW' AND next_attempt_at<=NOW(3) ORDER BY id LIMIT 100")
                .query(OutboxEvent.class)
                .list();
    }

    @Override
    public Optional<OutboxEvent> find(long id) {
        return db.sql(
                        "SELECT id, JSON_UNQUOTE(JSON_EXTRACT(payload,'$.dropId')) AS"
                            + " drop_id,payload FROM fd_outbox WHERE id=? AND"
                            + " event_type='BACKFILL'")
                .param(id)
                .query(OutboxEvent.class)
                .optional();
    }

    @Override
    public void sent(long id) {
        db.sql("UPDATE fd_outbox SET status='SENT',sent_at=NOW(3) WHERE id=? AND status='NEW'")
                .param(id)
                .update();
    }

    @Override
    public void retry(long id) {
        db.sql(
                        """
UPDATE fd_outbox SET attempts=attempts+1,next_attempt_at=TIMESTAMPADD(SECOND,LEAST(60,1 << LEAST(attempts,6)),NOW(3))
WHERE id=? AND status='NEW'
""")
                .param(id)
                .update();
    }
}
