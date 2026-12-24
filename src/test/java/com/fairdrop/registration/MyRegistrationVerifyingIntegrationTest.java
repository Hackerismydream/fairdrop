package com.fairdrop.registration;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * GET /registrations/me 的 verifying 字段：前端靠它把核对模式下的 PROCESSING、NOT_REGISTERED 说清楚，
 * 不用去猜提示文字。库里有行时总是 false。
 */
class MyRegistrationVerifyingIntegrationTest extends RegistrationTestBase {

    @Test
    void normalMode_verifyingIsFalse_forEveryStatus() {
        TestDrop drop = openDrop();
        TestUser user = verifiedUser();

        Response before = myRegistration(user, drop);
        assertThat(before.text("status")).isEqualTo("NOT_REGISTERED");
        assertThat(before.body().get("verifying").asBoolean()).isFalse();

        stopConsumer();
        try {
            assertThat(register(user, drop).status()).isEqualTo(200);
            Response queued = myRegistration(user, drop);
            assertThat(queued.text("status")).isEqualTo("PROCESSING");
            assertThat(queued.body().get("verifying").asBoolean()).isFalse();
            assertThat(queued.body().get("skuId").asLong()).isEqualTo(drop.skuId());
        } finally {
            startConsumer();
        }
        awaitRow(drop, user);
        Response landed = myRegistration(user, drop);
        assertThat(landed.text("status")).isEqualTo("REGISTERED");
        assertThat(landed.body().get("verifying").asBoolean()).isFalse();
    }

    @Test
    void verifyMode_processingAndNotRegistered_carryVerifyingTrue_andNoSku() {
        TestDrop drop = openedBeforeRedisStart();
        TestUser marked = verifiedUser();
        TestUser absent = verifiedUser();

        stopConsumer();
        try {
            assertThat(register(marked, drop).status()).isEqualTo(200);
            // 模拟切主：窗口记的进程换成旧主，下一次登记脚本发现换了进程，进核对模式
            markWindowFromAnotherRedis(drop);
            assertThat(register(verifiedUser(), drop).status()).isEqualTo(202);
            assertThat(gate.isVerifying(drop.id())).isTrue();

            Response processing = myRegistration(marked, drop);
            assertThat(processing.text("status")).isEqualTo("PROCESSING");
            assertThat(processing.body().get("verifying").asBoolean()).isTrue();
            assertThat(processing.body().has("skuId")).isFalse();

            Response notRegistered = myRegistration(absent, drop);
            assertThat(notRegistered.text("status")).isEqualTo("NOT_REGISTERED");
            assertThat(notRegistered.body().get("verifying").asBoolean()).isTrue();
            assertThat(notRegistered.text("message")).contains("正在核对");
        } finally {
            startConsumer();
        }

        // 落库之后按库回答：有行就是最终结果，verifying 是 false
        awaitRow(drop, marked);
        Response landed = myRegistration(marked, drop);
        assertThat(landed.text("status")).isEqualTo("REGISTERED");
        assertThat(landed.body().get("verifying").asBoolean()).isFalse();
    }
}
