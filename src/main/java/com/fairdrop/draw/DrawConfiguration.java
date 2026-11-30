package com.fairdrop.draw;

import com.fairdrop.drop.Drop;
import com.fairdrop.drop.DropQueryService;
import com.fairdrop.drop.PublishingDrop;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

@Service
public class DrawConfiguration {
    private final JdbcClient db;
    private final DropQueryService drops;
    private final BeaconSource source;
    private final DrawProperties properties;

    public DrawConfiguration(
            JdbcClient db, DropQueryService drops, BeaconSource source, DrawProperties properties) {
        this.db = db;
        this.drops = drops;
        this.source = source;
        this.properties = properties;
    }

    public DropConfigSnapshot preview(PublishingDrop drop) {
        return DropConfigSnapshot.of(drop, source.chain(), properties.commitLead().toMillis());
    }

    /** 按当前配置计算现在发布会得到的快照。 */
    public DropConfigSnapshot preview(long dropId) {
        return preview(drops.publishingView(dropId));
    }

    DropConfigSnapshot pin(PublishingDrop drop) {
        return save(preview(drop));
    }

    /** bench 和 dev 在插入已发布种子的同一事务内调用。 */
    public void pinPublished(long dropId) {
        if (stored(dropId).isPresent()) throw new IllegalStateException("发售已经固定过快照");
        pin(drops.publishingView(dropId));
    }

    private DropConfigSnapshot save(DropConfigSnapshot snapshot) {
        String json = snapshot.canonicalJson();
        db.sql("UPDATE fd_drop SET config_snapshot=?, config_hash=?, draw_freeze_at=? WHERE id=?")
                .params(
                        json,
                        DrawAlgorithm.hash(json),
                        LocalDateTime.ofInstant(snapshot.freezeAt(), DropConfigSnapshot.OFFSET),
                        snapshot.dropId())
                .update();
        return snapshot;
    }

    record Stored(String configSnapshot, String configHash) {
        DropConfigSnapshot snapshot() {
            if (!DrawAlgorithm.hash(configSnapshot).equals(configHash)) {
                throw new IllegalStateException("发售快照与发布时的哈希不一致");
            }
            var snapshot = DropConfigSnapshot.parse(configSnapshot);
            if (!configSnapshot.equals(snapshot.canonicalJson())) {
                throw new IllegalStateException("无法按发布时的格式读取发售快照");
            }
            return snapshot;
        }
    }

    java.util.Optional<Stored> stored(long id) {
        return db.sql(
                        "SELECT config_snapshot,config_hash FROM fd_drop WHERE id=? AND config_hash"
                            + " IS NOT NULL")
                .param(id)
                .query(Stored.class)
                .optional();
    }

    DropConfigSnapshot load(Drop drop) {
        return stored(drop.getId())
                .map(Stored::snapshot)
                .orElseGet(
                        () -> {
                            var previous =
                                    db.sql(
                                                    "SELECT config_snapshot FROM fd_drop WHERE id=?"
                                                        + " AND config_snapshot IS NOT NULL")
                                            .param(drop.getId())
                                            .query(String.class)
                                            .optional()
                                            .map(DropConfigSnapshot::parse);
                            var view = drops.publishingView(drop);
                            // bench 提前截止只改变窗口，保留发布时已固定的链参数与提前量。
                            return previous.map(
                                            old ->
                                                    save(
                                                            DropConfigSnapshot.of(
                                                                    view,
                                                                    old.beacon().chain(),
                                                                    old.commitLeadMillis())))
                                    .orElseGet(() -> pin(view));
                        });
    }
}
