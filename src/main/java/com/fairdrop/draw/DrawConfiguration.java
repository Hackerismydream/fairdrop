package com.fairdrop.draw;

import com.fairdrop.drop.Drop;
import com.fairdrop.drop.DropSku;
import com.fairdrop.drop.DropSkuMapper;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

@Service
public class DrawConfiguration {
    private final JdbcClient db;
    private final DropSkuMapper skus;
    private final BeaconSource source;
    private final DrawProperties properties;

    public DrawConfiguration(
            JdbcClient db, DropSkuMapper skus, BeaconSource source, DrawProperties properties) {
        this.db = db;
        this.skus = skus;
        this.source = source;
        this.properties = properties;
    }

    /** 调用方持有发售行锁，发布与快照一起提交。 */
    public DropConfigSnapshot pin(Drop drop, List<DropSku> dropSkus) {
        return save(
                DropConfigSnapshot.of(
                        drop, dropSkus, source.chain(), properties.commitLead().toMillis()));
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
                            var dropSkus = skus.selectByDropId(drop.getId());
                            // bench 提前截止只改变窗口，保留发布时已固定的链参数与提前量。
                            return previous.map(
                                            old ->
                                                    save(
                                                            DropConfigSnapshot.of(
                                                                    drop,
                                                                    dropSkus,
                                                                    old.beacon().chain(),
                                                                    old.commitLeadMillis())))
                                    .orElseGet(() -> pin(drop, dropSkus));
                        });
    }
}
