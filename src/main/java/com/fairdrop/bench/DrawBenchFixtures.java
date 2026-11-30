package com.fairdrop.bench;

import com.fairdrop.common.BizException;
import com.fairdrop.draw.DrawProperties;
import com.fairdrop.drop.AdminDropService;
import com.fairdrop.drop.DropForm;
import com.fairdrop.registration.RegistrationProperties;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@Profile("dev & bench")
class DrawBenchFixtures {
    private final JdbcClient db;
    private final AdminDropService drops;
    private final RegistrationProperties registration;
    private final DrawProperties draw;
    private final Clock clock;
    private final TransactionTemplate transactions;

    DrawBenchFixtures(JdbcClient db, AdminDropService drops, RegistrationProperties registration,
                     DrawProperties draw, Clock clock, TransactionTemplate transactions) {
        this.db = db;
        this.drops = drops;
        this.registration = registration;
        this.draw = draw;
        this.clock = clock;
        this.transactions = transactions;
    }

    record Fixture(long dropId, int registrations, long freezeMarginMillis) {}

    Fixture create(int users) {
        if (users < 2 || users > 100_000) {
            throw BizException.badRequest("BENCH_USERS_INVALID", "抽签压测人数范围为 2 到 100000");
        }
        if (!"fairdrop_bench".equals(db.sql("SELECT DATABASE()").query(String.class).single())) {
            throw BizException.conflict("BENCH_DB_REQUIRED", "抽签造数只允许使用 fairdrop_bench");
        }

        Fixture fixture = transactions.execute(status -> prepare(users));
        drops.publish(fixture.dropId());
        return fixture;
    }

    private Fixture prepare(int users) {
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDateTime close = now.plusSeconds(30 + 5L * ((users + 9_999) / 10_000));
        LocalDateTime drawAt = close.plus(registration.settleAfterClose())
                .plus(draw.commitLead()).plus(draw.freezeMargin()).plusSeconds(15);
        var drop = drops.createDraft(new DropForm("可复算抽签压测", now.minusMinutes(1), close, drawAt,
                30, List.of(new DropForm.SkuForm("压测款 A", 1000), new DropForm.SkuForm("压测款 B", 100))));
        // 序号决定款式。用户主键可能被其他发售穿插，不能假定它与压测序号相同。
        int inserted = db.sql("""
                INSERT INTO fd_registration(drop_id,user_id,sku_id,accepted_at)
                SELECT ?,id,IF(MOD(CAST(RIGHT(phone,8) AS UNSIGNED),2)=1,?,?),?
                FROM fd_user WHERE phone BETWEEN ? AND ? AND role='USER' AND real_name_hash IS NOT NULL
                """)
                .params(drop.id(), drop.skus().get(0).id(), drop.skus().get(1).id(), now,
                        BenchSeeder.phone(1), BenchSeeder.phone(users))
                .update();
        if (inserted != users) {
            throw BizException.conflict("BENCH_USERS_NOT_READY", "已准备的实名压测用户不足");
        }
        return new Fixture(drop.id(), inserted, draw.freezeMargin().toMillis());
    }
}
