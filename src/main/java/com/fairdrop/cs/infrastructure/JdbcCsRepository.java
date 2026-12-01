package com.fairdrop.cs.infrastructure;

import com.fairdrop.cs.domain.*;

import org.springframework.jdbc.core.*;
import org.springframework.stereotype.Repository;

import java.time.*;
import java.util.*;

@Repository
public class JdbcCsRepository implements CsRepository {
    private final JdbcTemplate db;
    private static final RowMapper<CsSession> SESSION = new DataClassRowMapper<>(CsSession.class);
    private static final RowMapper<CsAction> ACTION = new DataClassRowMapper<>(CsAction.class);
    private static final RowMapper<CsMessage> MESSAGE = new DataClassRowMapper<>(CsMessage.class);

    public JdbcCsRepository(JdbcTemplate db) {
        this.db = db;
    }

    public Optional<CsSession> session(String no) {
        return db.query("SELECT * FROM fd_cs_session WHERE session_no=?", SESSION, no).stream()
                .findFirst();
    }

    public Optional<CsSession> byToken(String hash) {
        return db
                .query(
                        "SELECT * FROM fd_cs_session WHERE mcp_token_hash=? AND status='ACTIVE'",
                        SESSION,
                        hash)
                .stream()
                .findFirst();
    }

    public Optional<CsSession> byAgent(String id) {
        return db
                .query(
                        "SELECT * FROM fd_cs_session WHERE dsh_session_id=? AND status='ACTIVE' AND"
                                + " turn_state='RUNNING'",
                        SESSION,
                        id)
                .stream()
                .findFirst();
    }

    public void token(long id, String hash) {
        db.update("UPDATE fd_cs_session SET mcp_token_hash=? WHERE id=?", hash, id);
    }

    public void revoke(long id, String expectedHash) {
        db.update(
                "UPDATE fd_cs_session SET mcp_token_hash=NULL WHERE id=? AND mcp_token_hash=?",
                id,
                expectedHash);
    }

    public boolean attached(long id, String agentId) {
        return db.update(
                        "UPDATE fd_cs_session SET dsh_session_id=? WHERE id=? AND status='ACTIVE'",
                        agentId,
                        id)
                == 1;
    }

    public void create(long user, String no, String run) {
        db.update(
                "INSERT INTO fd_cs_session(session_no,user_id,eval_run_id) VALUES(?,?,?)",
                no,
                user,
                run);
    }

    public int countActive(long user) {
        return db.queryForObject(
                "SELECT COUNT(*) FROM fd_cs_session WHERE user_id=? AND status='ACTIVE'",
                Integer.class,
                user);
    }

    public int countToday(long user) {
        return db.queryForObject(
                "SELECT COUNT(*) FROM fd_cs_session WHERE user_id=? AND created_at>=CURRENT_DATE()",
                Integer.class,
                user);
    }

    public LocalDateTime now() {
        return db.queryForObject("SELECT NOW(3)", LocalDateTime.class);
    }

    public List<CsSession> mine(long user) {
        return db.query(
                "SELECT * FROM fd_cs_session WHERE user_id=? ORDER BY status='CLOSED',"
                        + " last_active_at DESC,id DESC LIMIT 20",
                SESSION,
                user);
    }

    public List<CsSession> page(String status, long offset, int size) {
        if (status == null)
            return db.query(
                    "SELECT * FROM fd_cs_session ORDER BY last_active_at DESC,id DESC LIMIT ?"
                            + " OFFSET ?",
                    SESSION,
                    size,
                    offset);
        String order = "HANDOFF".equals(status) ? "handoff_at,id" : "last_active_at DESC,id DESC";
        return db.query(
                "SELECT * FROM fd_cs_session WHERE status=? ORDER BY "
                        + order
                        + " LIMIT ? OFFSET ?",
                SESSION,
                status,
                size,
                offset);
    }

    public long count(String status) {
        if (status == null)
            return db.queryForObject("SELECT COUNT(*) FROM fd_cs_session", Long.class);
        return db.queryForObject(
                "SELECT COUNT(*) FROM fd_cs_session WHERE status=?", Long.class, status);
    }

    public boolean change(long id, String from, String to, String reason, String note) {
        if ("HANDOFF".equals(to))
            return db.update(
                            "UPDATE fd_cs_session SET"
                                + " status='HANDOFF',handoff_reason=?,handoff_at=NOW(3),last_active_at=NOW(3),mcp_token_hash=NULL"
                                + " WHERE id=? AND status='ACTIVE'",
                            note,
                            id)
                    == 1;
        return db.update(
                        "UPDATE fd_cs_session SET"
                            + " status='CLOSED',close_reason=?,closed_at=NOW(3),last_active_at=NOW(3),mcp_token_hash=NULL"
                            + " WHERE id=? AND status=?",
                        reason,
                        id,
                        from)
                == 1;
    }

    public boolean claim(long id, int limit) {
        return db.update(
                        "UPDATE fd_cs_session SET"
                                + " turns=turns+1,turn_state='RUNNING',turn_started_at=NOW(3) WHERE"
                                + " id=? AND turn_state='IDLE' AND status='ACTIVE' AND turns<?",
                        id,
                        limit)
                == 1;
    }

    public boolean finish(long id, int turn) {
        return db.update(
                        "UPDATE fd_cs_session SET turn_state='IDLE',last_active_at=NOW(3) WHERE"
                                + " id=? AND turns=? AND turn_state='RUNNING'",
                        id,
                        turn)
                == 1;
    }

    public void message(
            long id,
            int turn,
            String role,
            String clientId,
            String text,
            String result,
            String error,
            String tools) {
        db.update(
                "INSERT INTO"
                    + " fd_cs_message(session_id,turn_no,role,client_message_id,content,result,error_code,tools)"
                    + " VALUES(?,?,?,?,?,?,?,?)",
                id,
                turn,
                role,
                clientId,
                text,
                result,
                error,
                tools);
    }

    public List<CsMessage> messages(long id) {
        return db.query("SELECT * FROM fd_cs_message WHERE session_id=? ORDER BY id", MESSAGE, id);
    }

    public Integer replay(long id, String clientId) {
        return db.queryForObject(
                "SELECT MAX(turn_no) FROM fd_cs_message WHERE session_id=? AND client_message_id=?",
                Integer.class,
                id,
                clientId);
    }

    public String blocked(long id) {
        return db.queryForObject(
                "SELECT MAX(t.blocked_reason) FROM fd_cs_turn_stat t JOIN fd_cs_session s ON"
                        + " s.dsh_session_id=t.dsh_session_id WHERE s.id=? AND t.kind='BLOCK' AND"
                        + " t.created_at>=s.turn_started_at",
                String.class,
                id);
    }

    public List<CsSession> interrupted(Duration age) {
        return db.query(
                "SELECT * FROM fd_cs_session WHERE turn_state='RUNNING' AND"
                        + " turn_started_at<=TIMESTAMPADD(SECOND,-?,NOW(3))",
                SESSION,
                age.toSeconds());
    }

    public void revokeAll() {
        db.update("UPDATE fd_cs_session SET mcp_token_hash=NULL WHERE mcp_token_hash IS NOT NULL");
    }

    public List<CsSession> stale(Duration age, boolean all) {
        return db.query(
                "SELECT * FROM fd_cs_session WHERE turn_state='IDLE' AND"
                        + " last_active_at<TIMESTAMPADD(SECOND,-?,NOW(3))"
                        + (all ? "" : " AND status='ACTIVE'"),
                SESSION,
                age.toSeconds());
    }

    public boolean closeIdle(long id, Duration age) {
        return db.update(
                        "UPDATE fd_cs_session SET status='CLOSED', close_reason='IDLE',"
                            + " closed_at=NOW(3),mcp_token_hash=NULL WHERE id=? AND status='ACTIVE'"
                            + " AND turn_state='IDLE' AND"
                            + " last_active_at<TIMESTAMPADD(SECOND,-?,NOW(3))",
                        id,
                        age.toSeconds())
                == 1;
    }

    public boolean claimPurge(long id, Duration age) {
        // Preserve last activity so a partial purge remains eligible on the next scan.
        return db.update(
                        "UPDATE fd_cs_session SET"
                            + " status='CLOSED',close_reason=COALESCE(close_reason,'IDLE'),closed_at=COALESCE(closed_at,NOW(3)),mcp_token_hash=NULL"
                            + " WHERE id=? AND turn_state='IDLE' AND"
                            + " last_active_at<TIMESTAMPADD(SECOND,-?,NOW(3))",
                        id,
                        age.toSeconds())
                == 1;
    }

    public void purge(CsSession s) {
        if (s.dshSessionId() != null) {
            deleteBatches("fd_cs_dsh_event", "session_id", s.dshSessionId());
            deleteBatches("fd_cs_turn_stat", "dsh_session_id", s.dshSessionId());
            db.update("DELETE FROM fd_cs_dsh_session WHERE session_id=?", s.dshSessionId());
        }
        deleteBatches("fd_cs_message", "session_id", s.id());
        deleteBatches("fd_cs_action", "session_id", s.id());
        db.update("DELETE FROM fd_cs_session WHERE id=?", s.id());
    }

    private void deleteBatches(String table, String column, Object value) {
        while (db.update("DELETE FROM " + table + " WHERE " + column + "=? LIMIT 500", value)
                == 500) {
            /* commit each batch */
        }
    }

    public List<CsAction> actions(long id) {
        return db.query(
                "SELECT * FROM fd_cs_action WHERE session_id=? ORDER BY created_at,action_no",
                ACTION,
                id);
    }

    public Optional<CsAction> action(String no) {
        return db.query("SELECT * FROM fd_cs_action WHERE action_no=?", ACTION, no).stream()
                .findFirst();
    }

    @org.springframework.transaction.annotation.Transactional
    public CsAction request(CsSession s, String orderNo, String no, Duration ttl) {
        var active =
                db.queryForList(
                        "SELECT id FROM fd_cs_session WHERE id=? AND status='ACTIVE' AND"
                                + " turn_state='RUNNING' AND turns=? FOR UPDATE",
                        Long.class,
                        s.id(),
                        s.turns());
        if (active.isEmpty())
            throw com.fairdrop.common.BizException.conflict("CS_NO_RUNNING_TURN", "当前没有提问");
        db.update(
                "UPDATE fd_cs_action SET status='EXPIRED' WHERE pending_key=CONCAT(?,':',?) AND"
                        + " status='PENDING' AND expires_at<=NOW(3)",
                s.id(),
                orderNo);
        db.update(
                """
                INSERT INTO fd_cs_action(action_no,session_id,user_id,turn_no,order_no,expires_at)
                VALUES(?,?,?,?,?,TIMESTAMPADD(SECOND,?,NOW(3)))
                ON DUPLICATE KEY UPDATE action_no=fd_cs_action.action_no
                """,
                no,
                s.id(),
                s.userId(),
                s.turns(),
                orderNo,
                ttl.toSeconds());
        return db.queryForObject(
                "SELECT * FROM fd_cs_action WHERE pending_key=CONCAT(?,':',?)",
                ACTION,
                s.id(),
                orderNo);
    }

    public boolean claimAction(CsAction a) {
        return db.update(
                        "UPDATE fd_cs_action SET status='CONFIRMING' WHERE action_no=? AND"
                                + " user_id=? AND status='PENDING' AND expires_at>NOW(3)",
                        a.actionNo(),
                        a.userId())
                == 1;
    }

    public void expire() {
        db.update(
                "UPDATE fd_cs_action SET status='EXPIRED' WHERE status='PENDING' AND"
                        + " expires_at<=NOW(3)");
    }

    public void expire(String no) {
        db.update(
                "UPDATE fd_cs_action SET status='EXPIRED' WHERE action_no=? AND status='PENDING'"
                        + " AND expires_at<=NOW(3)",
                no);
    }

    public boolean update(String no, String from, String to, String error) {
        return db.update(
                        "UPDATE fd_cs_action SET status=?,error_code=? WHERE action_no=? AND"
                                + " status=?",
                        to,
                        error,
                        no,
                        from)
                == 1;
    }

    public List<CsAction> stuckActions() {
        return db.query(
                "SELECT * FROM fd_cs_action WHERE status='CONFIRMING' AND"
                        + " updated_at<TIMESTAMPADD(MINUTE,-1,NOW(3))",
                ACTION);
    }
}
