package com.fairdrop.draw;

import com.fairdrop.common.BizException;
import com.fairdrop.drop.CancelHook;
import com.fairdrop.drop.CancellingDrop;

import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Map;

@Component
@Order(100)
class DrawCancelHook implements CancelHook {
    private static final DateTimeFormatter HMS =
            DateTimeFormatter.ofPattern("HH:mm:ss").withZone(DropConfigSnapshot.OFFSET);
    private final Clock clock;
    private final DrawProperties properties;
    private final CommitLog log;
    private final JdbcClient db;

    DrawCancelHook(Clock clock, DrawProperties properties, CommitLog log, JdbcClient db) {
        this.clock = clock;
        this.properties = properties;
        this.log = log;
        this.db = db;
    }

    record Round(String status, long beaconRound, long beaconGenesis, int beaconPeriodS) {}

    public void onCancelling(CancellingDrop drop) {
        var row =
                db.sql(
                                """
SELECT status,beacon_round,beacon_genesis,beacon_period_s FROM fd_draw
WHERE drop_id=? AND round_no=1 FOR UPDATE
""")
                        .param(drop.id())
                        .query(Round.class)
                        .optional();
        if (row.isEmpty()) return;
        var round = row.get();
        Instant produced =
                Instant.ofEpochSecond(
                        round.beaconGenesis() + (round.beaconRound() - 1) * round.beaconPeriodS());
        Instant deadline = produced.minus(properties.cancelGuard());
        if (!round.status().equals("COMMITTED")) throw closed(round, produced, deadline);
        if (drop.reason() == null)
            throw BizException.badRequest("CANCEL_REASON_REQUIRED", "名单已经公开承诺，取消要填原因，原因会写进公示日志");
        // 最后一个可能要等待的锁。读时钟后只追加记录和更新已锁住的行。
        log.lock(drop.skin());
        Instant at = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        if (!at.isBefore(deadline)) throw closed(round, produced, deadline);
        String record =
                DrawJson.canonical(
                        Map.of(
                                "type",
                                "cancel",
                                "cancelVersion",
                                1,
                                "dropId",
                                drop.id(),
                                "beaconRound",
                                round.beaconRound(),
                                "commitmentSha256",
                                log.commitment(drop.skin(), drop.id()).drawJsonSha256(),
                                "reason",
                                drop.reason(),
                                "cancelledAt",
                                DrawJson.time(at)));
        db.sql("INSERT INTO fd_draw_cancellation(drop_id,record_json,created_at) VALUES (?,?,?)")
                .params(drop.id(), record, LocalDateTime.ofInstant(at, DropConfigSnapshot.OFFSET))
                .update();
        log.appendCancellation(drop.skin(), drop.id(), record, at);
    }

    private BizException closed(Round round, Instant produced, Instant deadline) {
        return BizException.conflict(
                "DRAW_CANCEL_CLOSED",
                "第 "
                        + round.beaconRound()
                        + " 轮随机数 "
                        + HMS.format(produced)
                        + " 产生，取消截止到 "
                        + HMS.format(deadline)
                        + "。过了截止不能取消，抽签照常公布");
    }
}
