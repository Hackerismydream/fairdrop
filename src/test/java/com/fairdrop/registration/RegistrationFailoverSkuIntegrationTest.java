package com.fairdrop.registration;

import static org.assertj.core.api.Assertions.assertThat;

import com.fairdrop.support.Await;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Redis 切主丢了去重位和首次受理记录之后，这个人换一个款式提交（BROKER_CONFIRM）。
 *
 * <p>要守住的只有一条：<b>不能回 200 告诉用户款式 X，库里最终却是款式 Y。</b>库里的一行写进去就不会再变
 * （(drop_id, user_id) 唯一索引，重复的不更新），所以「最终款式」就是库里那一行的 sku_id。
 *
 * <p>测试里不真的切主：直接把新主上会少掉的东西删掉（去重位、首次受理记录、重发冷却），再把登记窗口里记的
 * Redis 进程身份改成另一个。真实切主时，窗口早在开放前就复制到了从节点，记的是旧主的 run_id，
 * 而执行脚本的是新主。
 */
class RegistrationFailoverSkuIntegrationTest extends RegistrationTestBase {

    /** 旧主的 run_id：40 位十六进制，和真实的格式一样，但不会是测试用的这个 Redis。 */
    static final String OLD_MASTER_RUN_ID = "0123456789abcdef0123456789abcdef01234567";

    @Autowired
    RegistrationVerifyRecovery recovery;

    @Test
    void lostOnFailover_switchingSkuWhileTheFirstIsStillQueued_neverTells200WithTheOtherSku() {
        TestDrop drop = openDrop();
        long otherSku = addSku(drop);
        TestUser user = verifiedUser();
        List<Response> told = new ArrayList<>();

        stopConsumer();
        try {
            // 第一次选 A：broker 确认了，消息在队列里排着，库里还没有行
            Response first = register(user, drop);
            assertThat(first.status()).isEqualTo(200);
            told.add(first);
            loseOnFailover(drop, user);
            // 新主上没有他的去重位：这次被当成新登记
            told.add(register(user, drop, otherSku));
            // 过了重发冷却再提交一次：这回去重位在（上一次刚写的）、库里没行，走重发
            sleepPastResendCooldown();
            told.add(register(user, drop, otherSku));
        } finally {
            startConsumer();
        }

        Registration row = awaitRow(drop, user);
        awaitMainQueueEmpty();
        // A 先进的队列，唯一索引留下的是先落库的 A
        assertThat(row.getSkuId()).isEqualTo(drop.skuId());
        assertNoSuccessWithAnotherSku(told, drop, user);
        assertThat(told.get(1).status()).as("%s", told.get(1)).isEqualTo(202);
        assertThat(told.get(2).status()).as("%s", told.get(2)).isEqualTo(202);

        // 落库之后：「我的登记」是 A；再提交 B 是 409，提示里是库里的 A；提交 A 是「已登记」
        Response mine = myRegistration(user, drop);
        assertThat(mine.text("status")).isEqualTo("REGISTERED");
        assertThat(mine.body().get("skuId").asLong()).isEqualTo(drop.skuId());
        Response switchedAgain = register(user, drop, otherSku);
        assertThat(switchedAgain.status()).as("%s", switchedAgain).isEqualTo(409);
        assertThat(switchedAgain.text("code")).isEqualTo("REGISTRATION_SKU_LOCKED");
        assertThat(switchedAgain.text("detail")).contains("款式 " + drop.skuId());
        Response sameAsDb = register(user, drop);
        assertThat(sameAsDb.status()).as("%s", sameAsDb).isEqualTo(200);
        assertThat(sameAsDb.text("status")).isEqualTo("ALREADY_REGISTERED");
        assertThat(sameAsDb.body().get("skuId").asLong()).isEqualTo(drop.skuId());
    }

    @Test
    void lostOnFailover_switchingSkuAfterTheFirstLanded_is409WithTheLandedSku() {
        TestDrop drop = openDrop();
        long otherSku = addSku(drop);
        TestUser user = verifiedUser();

        Response first = register(user, drop);
        assertThat(first.status()).isEqualTo(200);
        awaitRow(drop, user);
        loseOnFailover(drop, user);
        Response switched = register(user, drop, otherSku);
        awaitMainQueueEmpty();

        assertNoSuccessWithAnotherSku(List.of(first, switched), drop, user);
        assertThat(switched.status()).as("%s", switched).isEqualTo(409);
        assertThat(switched.text("code")).isEqualTo("REGISTRATION_SKU_LOCKED");
        assertThat(switched.text("detail")).contains("款式 " + drop.skuId());
        Response mine = myRegistration(user, drop);
        assertThat(mine.text("status")).isEqualTo("REGISTERED");
        assertThat(mine.body().get("skuId").asLong()).isEqualTo(drop.skuId());
    }

    @Test
    void verifyMode_aNewUserIsToldProcessing_notSuccess_andTheRowDecides() {
        TestDrop drop = openDrop();
        assertThat(register(verifiedUser(), drop).status()).isEqualTo(200);
        markWindowFromAnotherRedis(drop);
        TestUser user = verifiedUser();

        // 这个节点可能缺了别人的记录，它说「新登记」不算数：消息照发，但不说成功
        Response first = register(user, drop);
        assertThat(first.status()).as("%s", first).isEqualTo(202);
        assertThat(first.text("status")).isEqualTo("PROCESSING");
        assertThat(first.text("message")).contains("我的登记");
        assertThat(first.body().has("skuId")).as("核对模式下的 202 不回显款式：%s", first).isFalse();

        Registration row = awaitRow(drop, user);
        assertThat(row.getSkuId()).isEqualTo(drop.skuId());
        assertThat(myRegistration(user, drop).text("status")).isEqualTo("REGISTERED");
        // 再提交一次：按库里的行回答
        Response again = register(user, drop);
        assertThat(again.status()).isEqualTo(200);
        assertThat(again.text("status")).isEqualTo("ALREADY_REGISTERED");
        assertThat(again.body().get("skuId").asLong()).isEqualTo(drop.skuId());
    }

    @Test
    void verifyMode_leavesOnlyAfterSettleAndDrain_thenAnswersFromTheRebuiltRecords() {
        TestDrop drop = openDrop();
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
        assertThat(switched.status()).as("%s", switched).isEqualTo(409);
        assertThat(switched.text("detail")).contains("款式 " + drop.skuId());
        Response newcomer = register(verifiedUser(), drop);
        assertThat(newcomer.status()).as("%s", newcomer).isEqualTo(200);
        assertThat(newcomer.text("status")).isEqualTo("REGISTERED");
        assertThat(newcomer.body().get("skuId").asLong()).isEqualTo(drop.skuId());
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
        TestDrop drop = openDrop();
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

    // ---------- 工具 ----------

    /** 凡是 200 的响应，回显的款式都必须是库里最终的款式。 */
    private void assertNoSuccessWithAnotherSku(List<Response> responses, TestDrop drop, TestUser user) {
        Registration row = registrationMapper.findOne(drop.id(), user.id());
        assertThat(row).as("库里应该有这个人的登记").isNotNull();
        for (Response r : responses) {
            if (r.status() == 200) {
                assertThat(r.body().get("skuId").asLong())
                        .as("回了 200 %s，库里却是款式 %d", r, row.getSkuId())
                        .isEqualTo(row.getSkuId());
            }
        }
    }

    /**
     * 新主上会少掉的东西：这个人的去重位、首次受理记录、重发冷却。登记窗口是开放前复制过来的，
     * 记着旧主的进程身份。
     */
    private void loseOnFailover(TestDrop drop, TestUser user) {
        redis.opsForValue().setBit(RegistrationKeys.bitmap(drop.id()), user.id(), false);
        redis.opsForHash().delete(RegistrationKeys.firstAccept(drop.id()), Long.toString(user.id()));
        redis.delete(RegistrationKeys.resendCooldown(drop.id(), user.id()));
        markWindowFromAnotherRedis(drop);
    }

    private void markWindowFromAnotherRedis(TestDrop drop) {
        redis.opsForHash().put(RegistrationKeys.window(drop.id()), "runId", OLD_MASTER_RUN_ID);
    }
}
