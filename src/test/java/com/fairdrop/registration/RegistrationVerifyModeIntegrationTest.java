package com.fairdrop.registration;

import static org.assertj.core.api.Assertions.assertThat;

import com.fairdrop.support.Await;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * 核对模式（BROKER_CONFIRM）的进入和退出：退出要等静置期过了、队列排空，再按库重建；窗口不在、库里有登记时，
 * 预热直接从核对模式开始；退出脚本只在「当前进程记的、同一个 verifySince」时才退出。
 * 「切主丢位后换款式不回 200」本身见 {@link RegistrationFailoverSkuIntegrationTest}。
 */
class RegistrationVerifyModeIntegrationTest extends RegistrationTestBase {

    @Autowired
    RegistrationVerifyRecovery recovery;

    @Test
    void verifyMode_leavesOnlyAfterSettleAndDrain_thenAnswersFromTheRebuiltRecords() {
        TestDrop drop = openedBeforeRedisStart();
        long otherSku = addSku(drop);
        TestUser user = verifiedUser();

        stopConsumer();
        try {
            assertThat(register(user, drop).status()).isEqualTo(200);
            loseOnFailover(drop, user);
            assertThat(register(user, drop, otherSku).status()).isEqualTo(202);
            assertThat(gate.isVerifying(drop.id())).isTrue();
            // 新主上这个人的首次受理记录现在是切主之后才记的 B
            assertThat(gate.firstAccept(drop.id(), user.id()).skuId()).isEqualTo(otherSku);

            // 过了静置期，但 A、B 都还在队列里：不能退出
            sleep(properties.settleAfterClose().toMillis() + 500);
            recovery.recoverOnce();
            assertThat(gate.isVerifying(drop.id())).as("队列没排空就退出了核对模式").isTrue();
            assertThat(gate.firstAccept(drop.id(), user.id()).skuId()).isEqualTo(otherSku);
        } finally {
            startConsumer();
        }

        Registration row = awaitRow(drop, user);
        assertThat(row.getSkuId()).isEqualTo(drop.skuId());
        awaitMainQueueEmpty();
        // 管理 API 的 unacked 有几秒采样延迟，排空之后多试几轮
        Await.until(Duration.ofSeconds(30), "发售 " + drop.id() + " 退出核对模式", () -> {
            recovery.recoverOnce();
            return gate.isVerifying(drop.id());
        }, verifying -> !verifying);

        // 按库重建：首次受理记录改回库里的 A，窗口认下当前进程
        RegistrationGate.FirstAccept first = gate.firstAccept(drop.id(), user.id());
        assertThat(first.skuId()).isEqualTo(drop.skuId());
        assertThat(first.acceptedAtMs()).isEqualTo(gate.toEpochMillis(row.getAcceptedAt()));
        assertThat(redis.opsForHash().get(RegistrationKeys.window(drop.id()), "runId"))
                .isEqualTo(gate.currentRunId());
        // 退出之后又按 Redis 回答：换款式是 409、点名 A；新来的人确认后就是 200 和他的款式
        Response switched = register(user, drop, otherSku);
        assertLockedTo(switched, drop.skuId(), "测试款");
        Response newcomer = register(verifiedUser(), drop);
        assertThat(newcomer.status()).as("%s", newcomer).isEqualTo(200);
        assertThat(newcomer.text("status")).isEqualTo("REGISTERED");
        assertThat(newcomer.body().get("skuId").asLong()).isEqualTo(drop.skuId());
    }

    @Test
    void verifyMode_switchingSkuBeforeTheRowLands_is409WithoutNamingASku() {
        TestDrop drop = openedBeforeRedisStart();
        long otherSku = addSku(drop);
        TestUser user = verifiedUser();
        markWindowFromAnotherRedis(drop);

        stopConsumer();
        try {
            assertThat(register(user, drop).status()).isEqualTo(202);
            assertThat(gate.isVerifying(drop.id())).isTrue();
            // 库里还没有行：Redis 记的首次款式可能不是最终落库的那个，409 不点名款式
            Response switched = register(user, drop, otherSku);
            assertThat(switched.status()).as("%s", switched).isEqualTo(409);
            assertThat(switched.text("code")).isEqualTo("REGISTRATION_SKU_LOCKED");
            assertThat(switched.text("detail")).contains("最终款式以「我的登记」为准").doesNotContain("测试款");
            assertThat(switched.body().has("skuId")).as("%s", switched).isFalse();
            assertThat(switched.body().has("skuName")).isFalse();
        } finally {
            startConsumer();
        }
        // 落库以后：按库里的行点名
        awaitRow(drop, user);
        assertLockedTo(register(user, drop, otherSku), drop.skuId(), "测试款");
    }

    @Test
    void warm_windowMissingWhileRowsExist_startsInVerifyMode() {
        TestDrop drop = openDrop();
        TestUser landed = verifiedUser();
        assertThat(register(landed, drop).status()).isEqualTo(200);
        awaitRow(drop, landed);
        // 新主上连登记窗口都没有（切主时还没复制过去），库里却已经有登记
        redis.delete(RegistrationKeys.window(drop.id()));

        Response newcomer = register(verifiedUser(), drop);
        assertThat(newcomer.status()).as("%s", newcomer).isEqualTo(202);
        assertThat(newcomer.body().has("skuId")).isFalse();
        assertThat(gate.isVerifying(drop.id())).isTrue();
        Response again = register(landed, drop);
        assertThat(again.status()).isEqualTo(200);
        assertThat(again.text("status")).isEqualTo("ALREADY_REGISTERED");
    }

    @Test
    void leave_refusedUnlessTheCurrentProcessStampedTheSameVerifySince() {
        TestDrop drop = openedBeforeRedisStart();
        markWindowFromAnotherRedis(drop);
        assertThat(register(verifiedUser(), drop).status()).isEqualTo(202);
        String me = gate.currentRunId();
        String since = gate.verifyState(drop.id()).verifySince();

        // 又换了一次进程，新进程上还没执行过登记脚本：窗口记的不是它，verifySince 也还是上一个进程记的
        markWindowFromAnotherRedis(drop);
        assertThat(gate.verifyState(drop.id()).stampedByCurrentProcess()).isFalse();
        assertThat(gate.leaveVerify(drop.id(), since, me)).isFalse();

        // 下一次登记把进入时间重记成现在，静置期从这次换进程算起
        sleep(5);
        assertThat(register(verifiedUser(), drop).status()).isEqualTo(202);
        RegistrationGate.VerifyState state = gate.verifyState(drop.id());
        assertThat(state.stampedByCurrentProcess()).isTrue();
        assertThat(state.verifySinceMs()).isGreaterThan(Long.parseLong(since));
        assertThat(gate.leaveVerify(drop.id(), since, me)).as("拿旧的 verifySince 退出").isFalse();
        assertThat(gate.leaveVerify(drop.id(), state.verifySince(), OLD_MASTER_RUN_ID)).as("检查期间换了进程").isFalse();
        assertThat(gate.leaveVerify(drop.id(), state.verifySince(), me)).isTrue();
        assertThat(gate.isVerifying(drop.id())).isFalse();
    }
}
