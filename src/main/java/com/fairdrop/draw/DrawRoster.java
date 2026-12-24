package com.fairdrop.draw;

import com.fairdrop.common.BizException;
import com.fairdrop.drop.Drop;
import com.fairdrop.drop.DropStateService;
import com.fairdrop.drop.DropStatus;
import com.fairdrop.registration.readiness.DrawReadinessService;
import com.fairdrop.skin.QuotaBucketing.BucketingInput;
import com.fairdrop.skin.SkinRegistry;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import javax.crypto.Mac;

@Service
public class DrawRoster {
    private static final Logger timing = LoggerFactory.getLogger("com.fairdrop.draw.timing");
    private final JdbcClient db;
    private final DrawExclusionQuery exclusionQuery;
    private final JdbcTemplate batches;
    private final DrawBatchMapper inserts;
    private final DropStateService drops;
    private final DrawReadinessService readiness;
    private final EntrySource registrations;
    private final DrawConfiguration configurations;
    private final DrawProperties properties;
    private final SkinRegistry skins;
    private final Clock clock;
    private final CommitLog log;

    DrawRoster(
            JdbcClient db,
            DrawExclusionQuery exclusionQuery,
            JdbcTemplate batches,
            DrawBatchMapper inserts,
            DropStateService drops,
            DrawReadinessService readiness,
            EntrySource registrations,
            DrawConfiguration configurations,
            DrawProperties properties,
            SkinRegistry skins,
            Clock clock,
            CommitLog log) {
        this.db = db;
        this.exclusionQuery = exclusionQuery;
        this.batches = batches;
        this.inserts = inserts;
        this.drops = drops;
        this.readiness = readiness;
        this.registrations = registrations;
        this.configurations = configurations;
        this.properties = properties;
        this.skins = skins;
        this.clock = clock;
        this.log = log;
    }

    Drop lock(long id) {
        Drop drop = drops.lockForUpdate(id);
        if (drop == null || !skins.activeSkin().equals(drop.getSkin())) {
            throw BizException.notFound("DROP_NOT_FOUND", "发售不存在");
        }
        return drop;
    }

    /** 提前截止和清除哈希一起提交，与冻结按同一把发售行锁排队。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public boolean closeForBench(long dropId, LocalDateTime closesAt) {
        if (drops.lockForUpdate(dropId) == null || frozen(dropId)) return false;
        if (!drops.shortenCloseForBench(dropId, closesAt)) return false;
        db.sql("UPDATE fd_drop SET config_hash=NULL WHERE id=?").param(dropId).update();
        return true;
    }

    boolean frozen(long id) {
        return exclusionQuery.isFrozen(id);
    }

    private void requireEditable(long id) {
        Drop drop = lock(id);
        if (frozen(id)) throw BizException.conflict("DRAW_FROZEN", "名单已冻结");
        if (drop.getStatus() == DropStatus.CANCELLED || drop.getStatus() == DropStatus.DRAWN)
            throw BizException.conflict("DRAW_NOT_OPEN", "当前发售状态不能修改剔除名单");
    }

    public enum Reason {
        MULTI_ACCOUNT,
        RATE_ABUSE,
        MANUAL,
        SCALPER_LEAD;

        @com.fasterxml.jackson.annotation.JsonCreator
        public static Reason parse(String code) {
            return valueOf(code);
        }
    }

    public record Exclusion(long userId, Reason reasonCode, String note, long decidedBy) {}

    private record Excluded(long userId, String ref, Reason reason) {}

    public List<Exclusion> exclusions(long id) {
        return db.sql(
                        "SELECT user_id,reason_code,note,decided_by FROM fd_draw_exclusion WHERE"
                            + " drop_id=? ORDER BY user_id")
                .param(id)
                .query(Exclusion.class)
                .list();
    }

    @Transactional
    public void exclude(long id, Exclusion e) {
        requireEditable(id);
        try {
            db.sql(
                            "INSERT INTO"
                                + " fd_draw_exclusion(drop_id,user_id,reason_code,note,decided_by)"
                                + " VALUES (?,?,?,?,?)")
                    .param(id)
                    .param(e.userId)
                    .param(e.reasonCode.name())
                    .param(e.note)
                    .param(e.decidedBy)
                    .update();
        } catch (DuplicateKeyException duplicate) {
            throw BizException.conflict("DRAW_ALREADY_EXCLUDED", "用户已在剔除名单中");
        }
    }

    @Transactional
    public void removeManual(long id, long userId) {
        requireEditable(id);
        if ("SCALPER_LEAD".equals(exclusionQuery.exclusionReasons(id, List.of(userId)).get(userId)))
            throw BizException.conflict("EXCLUSION_FROM_LEAD", "这条剔除来自黄牛线索复核，请到线索页撤销");
        deleteExclusion(id, userId);
    }

    @Transactional
    public void remove(long id, long userId) {
        requireEditable(id);
        deleteExclusion(id, userId);
    }

    private void deleteExclusion(long id, long userId) {
        db.sql("DELETE FROM fd_draw_exclusion WHERE drop_id=? AND user_id=?")
                .params(id, userId)
                .update();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void freeze(long id, boolean automatic) {
        Drop drop = lock(id);
        if (drop.getStatus() == DropStatus.DRAWN && frozen(id)) return;
        if (drop.getStatus() != DropStatus.PUBLISHED)
            throw BizException.conflict("DRAW_NOT_OPEN", "只有已发布的发售可以开抽");
        if (frozen(id)) return;
        var snapshot = configurations.load(drop);
        if (automatic && clock.instant().isBefore(snapshot.freezeAt().minus(properties.freezeMargin()))) return;
        var check = readiness.check(id);
        if (!check.ready()) {
            if (automatic) return;
            throw BizException.conflict("DRAW_NOT_READY", "开抽前检查未通过")
                    .with("reasons", check.reasons());
        }

        long started = System.nanoTime();
        Mac mac = DrawAlgorithm.hmac(DrawAlgorithm.bytes(properties.entryPepper()));
        Set<Long> excludedIds = new HashSet<>();
        Set<String> refs = new HashSet<>();
        List<Excluded> excluded = new ArrayList<>();
        for (Exclusion e : exclusions(id)) {
            String ref = uniqueRef(mac, id, e.userId, refs);
            excluded.add(new Excluded(e.userId, ref, e.reasonCode));
            excludedIds.add(e.userId);
        }
        List<DrawAlgorithm.Entry> entries = new ArrayList<>();
        registrations.read(
                id,
                r -> {
                    if (!excludedIds.contains(r.userId())) {
                        String bucket =
                                skins.quotaBucketing()
                                        .bucketOf(new BucketingInput(id, r.userId(), r.skuId()));
                        entries.add(
                                new DrawAlgorithm.Entry(
                                        r.userId(),
                                        uniqueRef(mac, id, r.userId(), refs),
                                        bucket,
                                        1));
                    }
                });
        long cursorFinished = System.nanoTime();
        timing.debug("roster-read drop={} nanos={}", id, cursorFinished - started);
        entries.sort(Comparator.comparing(DrawAlgorithm.Entry::entryRef));
        excluded.sort(Comparator.comparing(Excluded::ref));
        var listCsv = new StringBuilder();
        var excludedCsv = new StringBuilder();
        entries.forEach(e -> listCsv.append(e.csv()));
        excluded.forEach(e -> excludedCsv.append(e.ref).append(',').append(e.reason).append('\n'));
        String listHash = DrawAlgorithm.hash(listCsv.toString());
        String exclusionHash = DrawAlgorithm.hash(excludedCsv.toString());
        String configHash = DrawAlgorithm.hash(snapshot.canonicalJson());
        for (int i = 0; i < entries.size(); i += DrawBatchMapper.BATCH_SIZE) {
            inserts.insertEntries(
                    id,
                    1,
                    entries.subList(i, Math.min(i + DrawBatchMapper.BATCH_SIZE, entries.size())));
        }
        batches.batchUpdate(
                "UPDATE fd_draw_exclusion SET entry_ref=? WHERE drop_id=? AND user_id=?",
                excluded,
                1000,
                (s, e) -> {
                    s.setString(1, e.ref);
                    s.setLong(2, id);
                    s.setLong(3, e.userId);
                });

        timing.debug("roster-written drop={} nanos={}", id, System.nanoTime() - cursorFinished);

        Instant frozen = clock.instant();
        var head = log.lock(drop.getSkin());
        Instant at = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        var chain = snapshot.beacon().chain();
        long original = snapshot.beacon().round();
        long round =
                Math.max(
                        original, chain.roundAtOrAfter(at.plusMillis(snapshot.commitLeadMillis())));
        LocalDateTime committed = LocalDateTime.ofInstant(at, DropConfigSnapshot.OFFSET);
        var c =
                new DrawCommitment(
                        "v1",
                        id,
                        1,
                        configHash,
                        listHash,
                        exclusionHash,
                        entries.size(),
                        excluded.size(),
                        original,
                        round,
                        round != original,
                        DropConfigSnapshot.time(frozen),
                        DropConfigSnapshot.time(at));
        db.sql("""
                INSERT INTO fd_draw(drop_id,status,entry_count,excluded_count,list_hash,exclusion_hash,config_hash,
                  beacon,beacon_chain,beacon_genesis,beacon_period_s,beacon_round,late_commit,frozen_at,committed_at)
                VALUES (?,'COMMITTED',?,?,?,?,?,?,?,?,?,?,?,?,?)
                """)
                .params(
                        id,
                        c.entryCount(),
                        c.excludedCount(),
                        listHash,
                        exclusionHash,
                        configHash,
                        chain.source(),
                        chain.chainHash(),
                        chain.genesis(),
                        chain.period(),
                        round,
                        c.lateCommit(),
                        LocalDateTime.ofInstant(
                                frozen.truncatedTo(ChronoUnit.MILLIS), DropConfigSnapshot.OFFSET),
                        committed)
                .update();
        log.append(drop.getSkin(), head, c, committed);
        timing.debug("freeze drop={} automatic={} nanos={}", id, automatic, System.nanoTime() - started);
    }

    private static String uniqueRef(Mac mac, long id, long userId, Set<String> refs) {
        String ref = DrawAlgorithm.entryRef(mac, id, userId);
        if (!refs.add(ref)) throw BizException.conflict("DRAW_REF_COLLISION", "匿名编号冲突，冻结已回滚");
        return ref;
    }
}
