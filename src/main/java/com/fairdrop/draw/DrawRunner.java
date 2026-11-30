package com.fairdrop.draw;

import com.fairdrop.drop.DropChangeNotifier;
import com.fairdrop.drop.DropQueryService;
import com.fairdrop.drop.DropStateService;
import com.fairdrop.drop.DropStatus;
import com.fairdrop.skin.QuotaBucketing.SkuQuota;
import com.fairdrop.skin.SkinRegistry;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.HashSet;
import java.util.UUID;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class DrawRunner {
    private static final Logger log = LoggerFactory.getLogger(DrawRunner.class);
    private static final Logger timing = LoggerFactory.getLogger("com.fairdrop.draw.timing");
    private final DropQueryService drops;
    private final DropStateService dropState;
    private final Clock clock;
    private final DrawProperties properties;
    private final JdbcClient db;
    private final DrawBatchMapper batches;
    private final TransactionTemplate tx;
    private final DrawRoster roster;
    private final Beacons beacons;
    private final SkinRegistry skins;
    private final DropChangeNotifier notifier;

    // 每次从上一轮扫描中首次耗尽中继的信标轮次之后开始，到末尾再从头扫描。
    // 只有真实失败才移动游标，退避期内空转多少个 tick 都不影响下一轮的机会。
    private volatile long resumeAfterRound;

    private final Set<Long> unknownChains = ConcurrentHashMap.newKeySet();

    DrawRunner(
            JdbcClient db,
            DrawBatchMapper batches,
            TransactionTemplate tx,
            DrawRoster roster,
            Beacons beacons,
            SkinRegistry skins,
            DropChangeNotifier notifier,
            DropQueryService drops,
            DropStateService dropState,
            Clock clock,
            DrawProperties properties) {
        this.clock = clock;
        this.properties = properties;
        this.db = db;
        this.batches = batches;
        this.tx = tx;
        this.roster = roster;
        this.beacons = beacons;
        this.skins = skins;
        this.notifier = notifier;
        this.drops = drops;
        this.dropState = dropState;
    }

    record Work(long id, long dropId, int roundNo, String status) {}

    record Input(String configSnapshot, long beaconRound, String seed) {}

    // 公示时间与信标共用应用时钟；租约仍用数据库时钟协调多实例。
    private LocalDateTime drawTime() {
        return LocalDateTime.ofInstant(clock.instant(), DropConfigSnapshot.OFFSET)
                .truncatedTo(ChronoUnit.MILLIS);
    }

    List<Long> dueIds() {
        var now = drawTime();
        var ids = drops.publishedClosedIds(now);
        if (ids.isEmpty()) return List.of();
        return db.sql("""
                SELECT d.id FROM fd_drop d WHERE d.id IN (:ids)
                AND (d.draw_freeze_at IS NULL OR d.draw_freeze_at<=:cutoff)
                AND NOT EXISTS (SELECT 1 FROM fd_draw x WHERE x.drop_id=d.id AND x.round_no=1)
                """)
                .param("ids", ids)
                .param("cutoff", now.plus(properties.freezeMargin()))
                .query(Long.class).list();
    }

    List<Work> pending() {
        var candidates = db.sql("""
                SELECT id,drop_id,round_no,status FROM fd_draw
                WHERE (status IN ('COMMITTED','SEEDED','DRAWN') OR (status='PUBLISHED' AND notified_at IS NULL))
                AND (lease_until IS NULL OR lease_until<NOW(3))
                ORDER BY (beacon_round <= :afterRound), beacon_round, id
                """)
                .param("afterRound", resumeAfterRound)
                .query(Work.class).list();
        var statuses = drops.statusesInActiveSkin(candidates.stream().map(Work::dropId).distinct().toList());
        return candidates.stream().filter(work -> {
            var status = statuses.get(work.dropId);
            return status != null && (status == DropStatus.PUBLISHED || work.status.equals("PUBLISHED"));
        }).toList();
    }

    public void tick() {
        for (long id : dueIds()) {
            try {
                roster.freeze(id, true);
            } catch (RuntimeException e) {
                log.warn("冻结失败，稍后重试 dropId={}", id, e);
            }
        }
        Set<BeaconSource.Chain> unavailable = new HashSet<>();
        for (Work row : pending()) {
            try {
                advance(row, unavailable);
            } catch (RuntimeException e) {
                log.warn("推进抽签失败，稍后重试 drawId={} status={}", row.id, row.status, e);
            }
        }
    }

    boolean claim(Work row, String owner) {
        return db.sql("""
                UPDATE fd_draw SET runner_id=?,lease_until=NOW(3)+INTERVAL 30 SECOND
                WHERE id=? AND status=? AND notified_at IS NULL AND (lease_until IS NULL OR lease_until<NOW(3))
                """)
                        .params(owner, row.id, row.status)
                        .update()
                == 1;
    }

    void advance(Work row) {
        advance(row, new HashSet<>());
    }

    private void advance(Work row, Set<BeaconSource.Chain> unavailable) {
        String owner = UUID.randomUUID().toString();
        if (!claim(row, owner)) return;
        try {
            if (row.status.equals("COMMITTED")) {
                seed(row, owner, unavailable);
                return;
            }
            boolean published =
                    row.status.equals("PUBLISHED")
                            || Boolean.TRUE.equals(tx.execute(s -> step(row, owner)));
            if (published) {
                // 如果实例停在提交与通知之间，下一次扫描补送。接收方可按 dropId 重复失效缓存。
                notifier.drawn(row.dropId);
                db.sql(
                                "UPDATE fd_draw SET notified_at=NOW(3) WHERE id=? AND"
                                    + " status='PUBLISHED' AND runner_id=?")
                        .params(row.id, owner)
                        .update();
            }
        } finally {
            db.sql("UPDATE fd_draw SET runner_id=NULL,lease_until=NULL WHERE id=? AND runner_id=?")
                    .params(row.id, owner)
                    .update();
        }
    }

    private void seed(Work row, String owner, Set<BeaconSource.Chain> unavailable) {
        var input = db.sql("""
                SELECT d.config_snapshot,x.beacon_round,x.seed FROM fd_draw x JOIN fd_drop d ON d.id=x.drop_id
                WHERE x.id=? AND x.status='COMMITTED' AND x.runner_id=? AND x.lease_until>=NOW(3)
                """).params(row.id, owner).query(Input.class).optional();
        if (input.isEmpty()) return;
        var chain = DropConfigSnapshot.parse(input.get().configSnapshot()).beacon().chain();
        long round = input.get().beaconRound();
        if (unavailable.contains(chain)) return;
        var source = beacons.forChain(chain);
        if (source.isEmpty()) {
            if (unknownChains.add(row.dropId)) log.error("找不到已承诺的信标 dropId={} chain={}", row.dropId, chain);
            return;
        }
        if (clock.instant().isBefore(chain.time(round))) return;
        var attempt = source.get().attempt(chain, round);
        if (attempt.relaysExhausted()) {
            if (unavailable.isEmpty()) resumeAfterRound = round;
            unavailable.add(chain);
        }
        if (attempt.value().isEmpty()) return;
        var seed = attempt.value().get();
        if (!seed.randomness().matches("[0-9a-f]{64}")) throw new IllegalStateException("随机数格式不符");
        tx.executeWithoutResult(s -> {
            if (roster.lock(row.dropId).getStatus() != DropStatus.PUBLISHED) return;
            // 条件 UPDATE 同时锁抽签行并重新核对认领者与租约。
            db.sql("""
                    UPDATE fd_draw SET status='SEEDED',beacon_value=?,seed=?,beacon_signature=?,seeded_at=?
                    WHERE id=? AND status='COMMITTED' AND runner_id=? AND lease_until>=NOW(3)
                    """).param(seed.randomness()).param(seed.randomness()).param(seed.signature())
                    .param(drawTime()).param(row.id).param(owner).update();
        });
    }

    private boolean step(Work w, String owner) {
        // 先锁发售，再锁抽签，与取消和冻结的顺序相同。认领者暂停后回来也必须重新核对租约。
        var drop = roster.lock(w.dropId);
        if (drop.getStatus() != DropStatus.PUBLISHED) return false;
        var input =
                db.sql("""
                        SELECT d.config_snapshot,x.beacon_round,x.seed FROM fd_draw x JOIN fd_drop d ON d.id=x.drop_id
                        WHERE x.id=? AND x.status=? AND x.runner_id=? AND x.lease_until>=NOW(3) FOR UPDATE
                        """)
                        .params(w.id, w.status, owner)
                        .query(Input.class)
                        .optional();
        if (input.isEmpty()) return false;
        var snapshot = DropConfigSnapshot.parse(input.get().configSnapshot);
        switch (w.status) {
            case "SEEDED" -> {
                var entries =
                        db.sql(
                                        "SELECT user_id,entry_ref,bucket_key,seats FROM"
                                            + " fd_draw_entry WHERE drop_id=? AND round_no=?")
                                .params(w.dropId, w.roundNo)
                                .query(DrawAlgorithm.Entry.class)
                                .list();
                var quotas = snapshot.skus().stream().map(s -> new SkuQuota(s.id(), s.quota())).toList();
                long started = System.nanoTime();
                var results =
                        DrawAlgorithm.rank(
                                w.dropId,
                                input.get().seed,
                                entries,
                                key -> skins.quotaBucketing().quotaOf(quotas, key));
                long ranked = System.nanoTime();
                for (int i = 0; i < results.size(); i += DrawBatchMapper.BATCH_SIZE) {
                    var batch =
                            results.subList(
                                    i, Math.min(i + DrawBatchMapper.BATCH_SIZE, results.size()));
                    batches.insertResults(w.dropId, w.roundNo, batch);
                }
                db.sql(
                                "UPDATE fd_draw SET status='DRAWN',drawn_at=? WHERE id=? AND"
                                    + " status='SEEDED'")
                        .params(drawTime(), w.id)
                        .update();
                timing.debug("results drop={} rankNanos={} writeNanos={}", w.dropId, ranked - started,
                        System.nanoTime() - ranked);
            }
            case "DRAWN" -> {
                db.sql(
                                "UPDATE fd_draw SET status='PUBLISHED',published_at=? WHERE"
                                    + " id=? AND status='DRAWN'")
                        .params(drawTime(), w.id)
                        .update();
                if (!dropState.markDrawn(w.dropId)) throw new IllegalStateException("公布时发售状态已变");
                return true;
            }
            default -> throw new IllegalStateException("未知抽签状态 " + w.status);
        }
        return false;
    }
}
