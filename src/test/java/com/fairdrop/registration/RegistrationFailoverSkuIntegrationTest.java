package com.fairdrop.registration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Redis 切主丢了去重位和首次受理记录之后，这个人换一个款式提交（BROKER_CONFIRM）。
 *
 * <p>要守住的只有一条：<b>不能回 200 告诉用户款式 X，库里最终却是款式 Y。</b>库里的一行写进去就不会再变
 * （(drop_id, user_id) 唯一索引，重复的不更新），所以「最终款式」就是库里那一行的 sku_id。
 *
 * <p>测试里不真的切主：直接把新主上会少掉的东西删掉（去重位、首次受理记录、重发冷却），再把登记窗口里记的
 * Redis 进程身份改成另一个（见 {@link RegistrationTestBase#loseOnFailover}）。真实切主时，窗口早在开放前就
 * 复制到了从节点，记的是旧主的 run_id，而执行脚本的是新主。
 *
 * <p>这个类只用修复前就有的接口和 Redis key，换回修复前的 src/main 也能编译、能跑（3 个都失败）。
 * 核对模式的退出、预热等见 {@link RegistrationVerifyModeIntegrationTest}。
 */
class RegistrationFailoverSkuIntegrationTest extends RegistrationTestBase {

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
    void lostOnFailover_switchingSkuAfterTheFirstLanded_isNotSuccess_andTheResubmitIs409WithTheLandedSku() {
        TestDrop drop = openDrop();
        long otherSku = addSku(drop);
        TestUser user = verifiedUser();

        Response first = register(user, drop);
        assertThat(first.status()).isEqualTo(200);
        awaitRow(drop, user);
        loseOnFailover(drop, user);
        // 新主上没有他的位，这次被当成新登记：不查库、不说成功
        Response switched = register(user, drop, otherSku);
        // 再提交一次：去重位在了，查库，按库里的 A 回 409
        Response again = register(user, drop, otherSku);
        awaitMainQueueEmpty();

        assertNoSuccessWithAnotherSku(List.of(first, switched, again), drop, user);
        assertThat(switched.status()).as("%s", switched).isEqualTo(202);
        assertThat(switched.body().has("skuId")).isFalse();
        assertThat(again.status()).as("%s", again).isEqualTo(409);
        assertThat(again.text("code")).isEqualTo("REGISTRATION_SKU_LOCKED");
        assertThat(again.text("detail")).contains("款式 " + drop.skuId());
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
}
