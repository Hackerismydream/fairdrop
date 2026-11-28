package com.fairdrop.registration;

import static org.assertj.core.api.Assertions.assertThat;

import com.fairdrop.registration.stream.StreamRegistrationConsumer;
import com.fairdrop.support.Await;
import com.fairdrop.support.MysqlAdmin;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

/**
 * 对照组 REDIS_STREAM：Lua 里 XADD，脚本返回就算成功，消费组批量读 Stream 写库。
 *
 * <p>单独一个上下文，用自己的 Stream 和消费组：别的上下文的 Stream 消费者读的是另一个 key，
 * 这里停掉消费者时，不会有别人替它把消息消费掉。跑完就关掉（@DirtiesContext）。
 */
@TestPropertySource(properties = {
        "fairdrop.registration.ack-mode=REDIS_STREAM",
        "fairdrop.registration.stream.key=reg:stream:ack-mode-test",
        "fairdrop.registration.stream.group=fairdrop-registration-ack-mode-test",
        "fairdrop.registration.stream.dead-letter-key=reg:stream:ack-mode-test:dead"
})
@DirtiesContext
class RedisStreamAckModeIntegrationTest extends RegistrationTestBase {

    @Autowired
    private StreamRegistrationConsumer streamConsumer;

    @Test
    void registrationSucceedsAsSoonAsRedisAccepts_andLandsViaTheStream() throws Exception {
        TestDrop drop = openDrop();
        List<TestUser> users = verifiedUsers(50);
        List<Callable<Response>> tasks = new ArrayList<>();
        for (TestUser u : users) {
            tasks.add(() -> register(u, drop));
        }
        List<Response> responses = concurrently(50, tasks);
        assertThat(responses).allMatch(r -> r.status() == 200 && "REGISTERED".equals(r.text("status")));

        awaitDbCount(drop, 50);
        assertThat(dbCount(drop)).isEqualTo(50);
        // 对照组保持原版做法：去重位已存在就直接回「已登记」，不查库也不重发
        assertThat(register(users.get(0), drop).text("status")).isEqualTo("ALREADY_REGISTERED");
    }

    @Test
    void alreadyRegistered_echoesTheFirstSkuAndTime_andChangingSkuIs409() {
        TestDrop drop = openDrop();
        long otherSku = addSku(drop);
        TestUser user = verifiedUser();

        Response first = register(user, drop);
        assertThat(first.text("status")).isEqualTo("REGISTERED");
        sleep(50);

        // 对照组不查库：去重位在就回「已登记」，但款式和受理时间用第一次受理时记下的，不回显这次请求的
        Response again = register(user, drop);
        assertThat(again.text("status")).isEqualTo("ALREADY_REGISTERED");
        assertThat(again.body().get("skuId").asLong()).isEqualTo(drop.skuId());
        assertThat(again.text("acceptedAt")).isEqualTo(first.text("acceptedAt"));

        Response changed = register(user, drop, otherSku);
        assertThat(changed.status()).as("%s", changed).isEqualTo(409);
        assertThat(changed.text("code")).isEqualTo("REGISTRATION_SKU_LOCKED");

        awaitDbCount(drop, 1);
        assertThat(registrationMapper.findOne(drop.id(), user.id()).getSkuId()).isEqualTo(drop.skuId());
    }

    @Test
    void readOnlyDatabase_registrationsStayPending_notInTheDeadLetterStream_thenLand() {
        TestDrop drop = openDrop();
        List<TestUser> users = verifiedUsers(3);
        String deadKey = properties.stream().deadLetterKey();
        long deadBefore = streamLength(deadKey);

        MysqlAdmin.setReadOnly(true);
        try {
            for (TestUser u : users) {
                assertThat(register(u, drop).text("status")).isEqualTo("REGISTERED");
            }
            // 改之前：整批重试 3 次再逐条写，不到 1 秒全部写进死信 Stream
            sleep(3000);
            assertThat(streamLength(deadKey) - deadBefore).as("死信 Stream").isZero();
            assertThat(dbCount(drop)).isZero();
        } finally {
            MysqlAdmin.setReadOnly(false);
        }

        awaitDbCount(drop, users.size());
        assertThat(streamLength(deadKey) - deadBefore).as("死信 Stream").isZero();
    }

    private long streamLength(String key) {
        Long n = redis.opsForStream().size(key);
        return n == null ? 0 : n;
    }

    @Test
    void drawReadiness_watchesStreamPendingAndUndelivered() {
        TestDrop drop = dropClosingIn(Duration.ofSeconds(3));
        TestUser admin = admin();
        List<TestUser> users = verifiedUsers(5);

        streamConsumer.stop();
        try {
            for (TestUser u : users) {
                assertThat(register(u, drop).text("status")).isEqualTo("REGISTERED");
            }
            awaitRedisTimePast(drop.closesAt().plus(properties.settleAfterClose()));

            Response notDrained = readiness(admin.token(), drop.id());
            assertThat(notDrained.body().get("ackMode").asText()).isEqualTo("REDIS_STREAM");
            assertThat(notDrained.body().get("ready").asBoolean()).as("%s", notDrained).isFalse();
            assertThat(notDrained.body().at("/stream/undelivered").asLong()).isEqualTo(5);
            assertThat(notDrained.body().get("dbRegistrations").asLong()).isZero();
            assertThat(notDrained.body().get("reasons").toString()).contains("Stream");
        } finally {
            streamConsumer.start();
        }

        Response drained = Await.until(Duration.ofSeconds(60), "开抽前检查变成 ready",
                () -> readiness(admin.token(), drop.id()), r -> r.body().get("ready").asBoolean());
        assertThat(drained.body().get("dbRegistrations").asLong()).isEqualTo(5);
        assertThat(drained.body().at("/stream/pending").asLong()).isZero();
        assertThat(drained.body().at("/stream/undelivered").asLong()).isZero();
        assertThat(drained.body().at("/stream/deadLetterLength").asLong()).isZero();
    }
}
