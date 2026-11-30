package com.fairdrop.draw;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;

@Repository
public class CommitLog {
    private final JdbcClient db;

    CommitLog(JdbcClient db) {
        this.db = db;
    }

    record Head(long lastSeq, String lastHash) {}

    public record Line(
            long seq,
            String skin,
            long dropId,
            int roundNo,
            String drawJsonSha256,
            String prevHash,
            String entryHash,
            String createdAt) {}

    Head lock(String skin) {
        db.sql(
                        "INSERT INTO fd_draw_log_head(skin,last_hash) VALUES (?,?) ON DUPLICATE KEY"
                            + " UPDATE skin=skin")
                .params(skin, "0".repeat(64))
                .update();
        return db.sql("SELECT last_seq,last_hash FROM fd_draw_log_head WHERE skin=? FOR UPDATE")
                .param(skin)
                .query(Head.class)
                .single();
    }

    void append(String skin, Head head, DrawCommitment c, LocalDateTime at) {
        long seq = head.lastSeq + 1;
        String digest = DrawAlgorithm.hash(DropConfigSnapshot.json(c));
        String hash =
                DrawAlgorithm.hash(
                        String.join(
                                "\n",
                                head.lastHash,
                                skin,
                                Long.toString(seq),
                                Long.toString(c.dropId()),
                                Integer.toString(c.roundNo()),
                                digest,
                                c.committedAt()));
        db.sql("""
                INSERT INTO fd_draw_commit_log(skin,seq,drop_id,round_no,draw_json_sha256,prev_hash,entry_hash,created_at)
                VALUES (?,?,?,?,?,?,?,?)
                """)
                .params(skin, seq, c.dropId(), c.roundNo(), digest, head.lastHash, hash, at)
                .update();
        db.sql("UPDATE fd_draw_log_head SET last_seq=?,last_hash=? WHERE skin=?")
                .params(seq, hash, skin)
                .update();
    }

    public List<Line> after(String skin, long seq) {
        return db.sql("""
                SELECT seq,skin,drop_id,round_no,draw_json_sha256,prev_hash,entry_hash,created_at
                FROM fd_draw_commit_log WHERE skin=? AND seq>? ORDER BY seq LIMIT 500
                """)
                .params(skin, seq)
                .query(
                        (rs, n) ->
                                new Line(
                                        rs.getLong(1),
                                        rs.getString(2),
                                        rs.getLong(3),
                                        rs.getInt(4),
                                        rs.getString(5),
                                        rs.getString(6),
                                        rs.getString(7),
                                        DropConfigSnapshot.time(
                                                rs.getObject(8, LocalDateTime.class))))
                .list();
    }
}
