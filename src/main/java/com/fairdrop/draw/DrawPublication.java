package com.fairdrop.draw;

import com.fairdrop.common.BizException;
import com.fairdrop.drop.DropQueryService;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import com.fasterxml.jackson.annotation.JsonAnyGetter;
import java.util.TreeMap;

@Service
public class DrawPublication {
    private final JdbcClient db;
    private final DropQueryService drops;
    private final DrawRoster roster;
    private final DrawConfiguration configurations;

    private final List<PublicationSection> sections;

    DrawPublication(
            JdbcClient db,
            DropQueryService drops,
            DrawRoster roster,
            DrawConfiguration configurations, List<PublicationSection> sections) {
        this.sections = sections;
        this.db = db;
        this.drops = drops;
        this.roster = roster;
        this.configurations = configurations;
    }

    public record Document(
            String status,
            String configSnapshot,
            String configHash,
            String freezeAt,
            DrawCommitment commitment,
            boolean waitingForRandomness,
            String randomness,
            String seed,
            String signature,
            String seededAt,
            String drawnAt,
            String publishedAt,
            Map<String, Long> winnersByBucket, Cancellation cancellation,
            @JsonAnyGetter Map<String, Object> sections) {}

    public record Cancellation(String record) {}

    record State(
            String status,
            String algorithmVersion,
            String listHash,
            String exclusionHash,
            String configHash,
            int entryCount,
            int excludedCount,
            long beaconRound,
            boolean lateCommit,
            LocalDateTime frozenAt,
            LocalDateTime committedAt,
            String beaconValue,
            String seed,
            String beaconSignature,
            LocalDateTime seededAt,
            LocalDateTime drawnAt,
            LocalDateTime publishedAt) {}

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Document document(long id) {
        var cancellation = visibleCancellation(id);
        // 老发售第一次访问时也要定下配置。多个读者或 runner 同时来时只固定一次。
        var snapshot =
                configurations
                        .stored(id)
                        .map(DrawConfiguration.Stored::snapshot)
                        .orElseGet(() -> configurations.load(roster.lock(id)));
        String json = snapshot.canonicalJson();
        String hash = DrawAlgorithm.hash(json);
        String freezeAt = DropConfigSnapshot.time(snapshot.freezeAt());
        var found =
                db.sql("""
                        SELECT status,algorithm_version,list_hash,exclusion_hash,config_hash,entry_count,excluded_count,beacon_round,
                        late_commit,frozen_at,committed_at,beacon_value,seed,beacon_signature,seeded_at,drawn_at,published_at
                        FROM fd_draw WHERE drop_id=? AND round_no=1
                        """)
                        .param(id)
                        .query(State.class)
                        .optional();
        Map<String,Object> extra = new TreeMap<>();
        for (var section : sections) {
            section.content(id).ifPresent(value -> extra.put(section.name(), value));
        }
        if (found.isEmpty()) {
            return new Document(
                    "PENDING", json, hash, freezeAt, null, false, null, null, null, null, null,
                    null, null, null, extra);
        }
        State s = found.get();
        var commitment =
                new DrawCommitment(
                        s.algorithmVersion,
                        id,
                        1,
                        s.configHash,
                        s.listHash,
                        s.exclusionHash,
                        s.entryCount,
                        s.excludedCount,
                        snapshot.beacon().round(),
                        s.beaconRound,
                        s.lateCommit,
                        time(s.frozenAt),
                        time(s.committedAt));
        if (cancellation != null) {
            return new Document("CANCELLED", json, hash, freezeAt, commitment, false, null, null, null,
                    null, null, null, null, cancellation, extra);
        }
        Map<String, Long> winners = null;
        if (s.status.equals("PUBLISHED")) {
            var counts = new TreeMap<String, Long>();
            snapshot.skus().forEach(sku -> counts.put("sku:" + sku.id(), 0L));
            db.sql(
                            "SELECT bucket_key,COUNT(*) FROM fd_draw_result WHERE drop_id=? AND"
                                + " round_no=1 AND won=1 GROUP BY bucket_key")
                    .param(id)
                    .query((rs, n) -> counts.put(rs.getString(1), rs.getLong(2)))
                    .list();
            winners = counts;
        }
        return new Document(
                s.status,
                json,
                hash,
                freezeAt,
                commitment,
                s.status.equals("COMMITTED"),
                s.beaconValue,
                s.seed,
                s.beaconSignature,
                time(s.seededAt),
                time(s.drawnAt),
                time(s.publishedAt),
                winners, null, extra);
    }

    private static String time(LocalDateTime t) {
        return t == null ? null : DropConfigSnapshot.time(t);
    }

    private Cancellation visibleCancellation(long id) {
        var drop = drops.requireInActiveSkin(id);
        return switch (drop.getStatus()) {
            case DRAFT -> throw BizException.notFound("DROP_NOT_FOUND", "发售不存在");
            case CANCELLED -> db.sql("SELECT record_json FROM fd_draw_cancellation WHERE drop_id=?")
                    .param(id).query(String.class).optional().map(Cancellation::new)
                    .orElseThrow(() -> BizException.notFound("DROP_NOT_FOUND", "发售不存在"));
            default -> null;
        };
    }

    private void requireFile(long id, boolean results) {
        visibleCancellation(id);
        var status =
                db.sql("SELECT status FROM fd_draw WHERE drop_id=? AND round_no=1")
                        .param(id)
                        .query(String.class)
                        .optional();
        if (status.isEmpty() || (results && !status.get().equals("PUBLISHED")))
            throw BizException.conflict("DRAW_FILE_UNAVAILABLE", "这份公示文件还未公布");
    }

    public String entries(long id) {
        requireFile(id, false);
        return csv(
                id,
                "SELECT entry_ref,bucket_key,seats FROM fd_draw_entry WHERE drop_id=? AND"
                    + " round_no=1 ORDER BY entry_ref");
    }

    public String exclusions(long id) {
        requireFile(id, false);
        return csv(
                id,
                "SELECT entry_ref,reason_code FROM fd_draw_exclusion WHERE drop_id=? ORDER BY"
                    + " entry_ref");
    }

    public String results(long id) {
        requireFile(id, true);
        return csv(
                id,
                """
                        SELECT bucket_key,bucket_rank,entry_ref,score,IF(won,'true','false') FROM fd_draw_result
                        WHERE drop_id=? AND round_no=1 ORDER BY bucket_key,bucket_rank
                        """);
    }

    private String csv(long id, String sql) {
        return db.sql(sql)
                .param(id)
                .query(
                        rs -> {
                            var out = new StringBuilder();
                            int columns = rs.getMetaData().getColumnCount();
                            while (rs.next()) {
                                for (int i = 1; i <= columns; i++) {
                                    if (i > 1) out.append(',');
                                    out.append(rs.getString(i));
                                }
                                out.append('\n');
                            }
                            return out.toString();
                        });
    }
}
