package com.fairdrop.payment.infrastructure;

import com.fairdrop.payment.domain.*;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.*;

@Repository
class JdbcBackfillRepository implements BackfillRepository {
    private final JdbcClient db;

    private final LostRanksMapper lostRanks;

    JdbcBackfillRepository(JdbcClient db, LostRanksMapper lostRanks) {
        this.db = db;
        this.lostRanks = lostRanks;
    }

    @Override
    public Set<Long> issued() {
        return Set.copyOf(db.sql("SELECT drop_id FROM fd_order_issue").query(Long.class).list());
    }

    @Override
    public void claim(long dropId, int winners, long windowMs) {
        db.sql(
                        """
INSERT INTO fd_order_issue(drop_id,winner_count,backfill_deadline,issued_at)
VALUES (?,?,TIMESTAMPADD(MICROSECOND,?,NOW(3)),NOW(3))
""")
                .params(dropId, winners, windowMs * 1000)
                .update();
    }

    @Override
    public Optional<Issue> issue(long dropId) {
        return db.sql("SELECT * FROM fd_order_issue WHERE drop_id=?")
                .param(dropId)
                .query(Issue.class)
                .optional();
    }

    @Override
    public void addCursor(long dropId, String bucket, int quota, int size) {
        db.sql(
                        """
INSERT INTO fd_backfill_cursor(drop_id,bucket_key,quota,last_rank,next_rank,exhausted_at,exhausted_reason)
VALUES (?,?,?,?,?,IF(?,NOW(3),NULL),IF(?,'WAITLIST_EXHAUSTED',NULL))
""")
                .params(dropId, bucket, quota, size, (long) quota + 1, size <= quota, size <= quota)
                .update();
    }

    @Override
    public Cursor lock(long dropId, String bucket) {
        return db.sql(
                        "SELECT * FROM fd_backfill_cursor WHERE drop_id=? AND bucket_key=? FOR"
                            + " UPDATE")
                .params(dropId, bucket)
                .query(Cursor.class)
                .single();
    }

    @Override
    public List<Cursor> cursors(long dropId) {
        return db.sql("SELECT * FROM fd_backfill_cursor WHERE drop_id=? ORDER BY bucket_key")
                .param(dropId)
                .query(Cursor.class)
                .list();
    }

    @Override
    public boolean deadlinePassed(long dropId) {
        return db.sql("SELECT NOW(3)>=backfill_deadline FROM fd_order_issue WHERE drop_id=?")
                .param(dropId)
                .query(Boolean.class)
                .single();
    }

    @Override
    public boolean gateOpen(long dropId) {
        return db.sql(
                        """
SELECT EXISTS (SELECT 1 FROM fd_order_issue WHERE drop_id=? AND (backfill_deadline<=NOW(3)
OR NOT EXISTS (SELECT 1 FROM fd_backfill_cursor WHERE drop_id=? AND exhausted_at IS NULL)))
""")
                .params(dropId, dropId)
                .query(Boolean.class)
                .single();
    }

    @Override
    public void awaitInFlight(long dropId) {
        db.sql("SELECT id FROM fd_backfill_cursor WHERE drop_id=? FOR SHARE")
                .param(dropId)
                .query(Long.class)
                .list();
    }

    @Override
    public void advance(long dropId, String bucket, long next) {
        db.sql("UPDATE fd_backfill_cursor SET next_rank=? WHERE drop_id=? AND bucket_key=?")
                .params(next, dropId, bucket)
                .update();
    }

    @Override
    public void exhaust(long dropId, String bucket, String reason) {
        db.sql(
                        "UPDATE fd_backfill_cursor SET exhausted_at=NOW(3),exhausted_reason=? WHERE"
                            + " drop_id=? AND bucket_key=? AND exhausted_at IS NULL")
                .params(reason, dropId, bucket)
                .update();
    }

    @Override
    public void release(
            long dropId, String bucket, int slot, int slotCount, Integer lastRound, String reason) {
        db.sql(
                        "INSERT INTO"
                            + " fd_slot_release(drop_id,bucket_key,slot_no,slot_count,last_round,reason,released_at)"
                            + " VALUES (?,?,?,?,?,?,NOW(3))")
                .params(dropId, bucket, slot, slotCount, lastRound, reason)
                .update();
    }

    @Override
    public boolean released(BackfillEvent e) {
        return db.sql(
                        "SELECT EXISTS(SELECT 1 FROM fd_slot_release WHERE drop_id=? AND"
                            + " bucket_key=? AND ? BETWEEN slot_no AND slot_no + slot_count - 1)")
                .params(e.dropId(), e.bucketKey(), e.slotNo())
                .query(Boolean.class)
                .single();
    }

    @Override
    public Optional<Order> round(BackfillEvent e, int round) {
        return db.sql(
                        "SELECT * FROM fd_order WHERE drop_id=? AND bucket_key=? AND slot_no=? AND"
                            + " slot_round=?")
                .params(e.dropId(), e.bucketKey(), e.slotNo(), round)
                .query(Order.class)
                .optional();
    }

    @Override
    public List<SlotState> slots(long dropId, String bucket) {
        return db.sql(
                        """
SELECT slot_no,1 AS slot_count,slot_round AS round,status FROM (
  SELECT slot_no,slot_round,status,ROW_NUMBER() OVER(PARTITION BY slot_no ORDER BY slot_round DESC) seq
  FROM fd_order WHERE drop_id=? AND bucket_key=?) o WHERE seq=1
  AND NOT EXISTS(SELECT 1 FROM fd_slot_release r WHERE r.drop_id=? AND r.bucket_key=? AND o.slot_no BETWEEN r.slot_no AND r.slot_no+r.slot_count-1)
UNION ALL SELECT slot_no,slot_count,COALESCE(last_round,0),'RELEASED' FROM fd_slot_release WHERE drop_id=? AND bucket_key=?
ORDER BY slot_no
""")
                .params(dropId, bucket, dropId, bucket, dropId, bucket)
                .query(SlotState.class)
                .list();
    }

    @Override
    public int releaseCount(long dropId, String bucket) {
        return db.sql(
                        "SELECT COALESCE(SUM(slot_count),0) FROM fd_slot_release WHERE drop_id=?"
                            + " AND bucket_key=?")
                .params(dropId, bucket)
                .query(Integer.class)
                .single();
    }

    @Override
    public List<LostRank> lost(Collection<LostRank> keys, long graceMillis) {
        return keys.isEmpty() ? List.of() : lostRanks.lost(keys, graceMillis * 1000);
    }
}
