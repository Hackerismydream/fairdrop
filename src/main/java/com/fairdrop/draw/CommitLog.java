package com.fairdrop.draw;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;

@Repository
public class CommitLog {
    private final JdbcClient db;
    private final DrawConfiguration configurations;

    CommitLog(JdbcClient db, DrawConfiguration configurations) {
        this.db = db;
        this.configurations = configurations;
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
        append(skin, head, c.dropId(), c.roundNo(), DrawJson.canonical(c), at);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void appendAnchor(String skin, long dropId, String anchorJson, Instant at) {
        JsonNode a = DrawJson.parse(anchorJson, JsonNode.class);
        requireIdentity(a, "announcement", "anchorVersion", dropId, "publishedAt", at);
        JsonNode override = a.path("overrideSha256");
        String verdict = a.path("verdict").asText();
        if (!(override.isNull() && verdict.equals("CONSISTENT")
                || override.isTextual() && override.asText().matches("[0-9a-f]{64}")
                    && List.of("INCONSISTENT", "UNDETERMINED").contains(verdict))) {
            throw new IllegalArgumentException("公告结论和放行记录不符");
        }
        var pinned = configurations.stored(dropId)
                .orElseThrow(() -> new IllegalArgumentException("发售还未固定配置"));
        if (!pinned.configHash().equals(a.path("configHash").textValue()))
            throw new IllegalArgumentException("公告的配置哈希不符");
        String pinnedSkin = pinned.snapshot().skin();
        // 外壳原文参与日志哈希，不能按数据库的大小写不敏感排序规则判断相等。
        if (!pinnedSkin.equals(skin)) throw new IllegalArgumentException("公告与发售的外壳不符");
        append(pinnedSkin, lock(pinnedSkin), dropId, 0, anchorJson, local(at));
    }

    record CommitmentLine(String drawJsonSha256, LocalDateTime createdAt) {}

    CommitmentLine commitment(String skin, long id) {
        return db.sql("SELECT draw_json_sha256, created_at FROM fd_draw_commit_log WHERE skin=? AND drop_id=? AND round_no=1")
                .params(skin, id).query(CommitmentLine.class).single();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    void appendCancellation(String skin, long dropId, String recordJson, Instant at) {
        JsonNode record = DrawJson.parse(recordJson, JsonNode.class);
        requireIdentity(record, "cancel", "cancelVersion", dropId, "cancelledAt", at);
        var c = commitment(skin, dropId);
        if (!c.drawJsonSha256().equals(record.path("commitmentSha256").textValue())
                || local(at).isBefore(c.createdAt())) throw new IllegalArgumentException("取消记录与承诺不符");
        append(skin, lock(skin), dropId, -1, recordJson, local(at));
    }

    private static void requireIdentity(JsonNode row, String type, String version, long id, String time, Instant at) {
        if (row == null || !type.equals(row.path("type").textValue())
                || !row.path(version).isIntegralNumber() || !row.path(version).bigIntegerValue().equals(java.math.BigInteger.ONE)
                || !row.path("dropId").isIntegralNumber() || !row.path("dropId").canConvertToLong()
                || row.path("dropId").longValue() != id || !DrawJson.time(at).equals(row.path(time).textValue()))
            throw new IllegalArgumentException("公示记录的类型、版本、发售或时间不符");
    }

    private static LocalDateTime local(Instant at) {
        return LocalDateTime.ofInstant(at.truncatedTo(ChronoUnit.MILLIS), DropConfigSnapshot.OFFSET);
    }

    private void append(String skin, Head head, long dropId, int roundNo, String raw, LocalDateTime at) {
        long seq = head.lastSeq + 1;
        String digest = DrawAlgorithm.hash(raw);
        String hash =
                DrawAlgorithm.hash(
                        String.join(
                                "\n",
                                head.lastHash,
                                skin,
                                Long.toString(seq),
                                Long.toString(dropId),
                                Integer.toString(roundNo),
                                digest,
                                DropConfigSnapshot.time(at)));
        db.sql("""
                INSERT INTO fd_draw_commit_log(skin,seq,drop_id,round_no,draw_json_sha256,prev_hash,entry_hash,created_at)
                VALUES (?,?,?,?,?,?,?,?)
                """)
                .params(skin, seq, dropId, roundNo, digest, head.lastHash, hash, at)
                .update();
        db.sql("UPDATE fd_draw_log_head SET last_seq=?,last_hash=? WHERE skin=?")
                .params(seq, hash, skin)
                .update();
    }

    public List<Line> after(String skin, long seq) {
        return after(skin, seq, null);
    }

    public List<Line> after(String skin, long seq, Long dropId) {
        var query = db.sql("""
                SELECT seq,skin,drop_id,round_no,draw_json_sha256,prev_hash,entry_hash,created_at
                FROM fd_draw_commit_log WHERE skin=:skin AND seq>:seq
                """ + (dropId == null ? "" : " AND drop_id=:drop") + " ORDER BY seq LIMIT 500")
                .param("skin", skin).param("seq", seq);
        if (dropId != null) query.param("drop", dropId);
        return query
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
