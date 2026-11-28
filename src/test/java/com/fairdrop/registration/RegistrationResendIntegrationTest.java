package com.fairdrop.registration;

import static org.assertj.core.api.Assertions.assertThat;

import com.fairdrop.registration.broker.RegistrationBrokerConfig;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Binding;

/**
 * 去重位已经在、库里还没有行的那段时间（BROKER_CONFIRM）：
 * <ul>
 *   <li>款式和受理时间以第一次受理为准。重发用第一次的，换款式一律 409，不回 200；</li>
 *   <li>重发有冷却：一个冷却期（confirm-timeout）里同一个人最多发一条消息，冷却期内再提交回 202。</li>
 * </ul>
 * 这几个测试都要在「库里还没有行」时提交，所以要么先停掉消费者，要么让第一次的消息根本进不了队列。
 */
class RegistrationResendIntegrationTest extends RegistrationTestBase {

    // ---------- 款式和受理时间以第一次受理为准 ----------

    @Test
    void changingSkuWhileTheFirstIsStillQueued_is409_andTheListKeepsTheFirstSkuAndTime() {
        TestDrop drop = openDrop();
        long otherSku = addSku(drop);
        TestUser user = verifiedUser();

        stopConsumer();
        Response first;
        Response changed;
        try {
            // 第一次：broker 确认了，消息在队列里排着，库里还没有行
            first = register(user, drop);
            assertThat(first.status()).isEqualTo(200);
            assertThat(first.text("status")).isEqualTo("REGISTERED");
            changed = register(user, drop, otherSku);
        } finally {
            startConsumer();
        }
        assertThat(changed.status()).as("%s", changed).isEqualTo(409);
        assertThat(changed.text("code")).isEqualTo("REGISTRATION_SKU_LOCKED");
        assertThat(changed.text("detail")).contains(String.valueOf(drop.skuId()));

        awaitDbCount(drop, 1);
        awaitMainQueueEmpty();
        Registration row = registrationMapper.findOne(drop.id(), user.id());
        assertThat(row.getSkuId()).isEqualTo(drop.skuId());
        assertThat(row.getAcceptedAt()).isEqualTo(LocalDateTime.parse(first.text("acceptedAt")));
        Response mine = myRegistration(user, drop);
        assertThat(mine.text("status")).isEqualTo("REGISTERED");
        assertThat(mine.body().get("skuId").asLong()).isEqualTo(drop.skuId());

        // 库里已经有行了：换款式还是 409，和没落库时一个规则
        Response changedAgain = register(user, drop, otherSku);
        assertThat(changedAgain.status()).isEqualTo(409);
        assertThat(changedAgain.text("code")).isEqualTo("REGISTRATION_SKU_LOCKED");
    }

    @Test
    void changingSkuAfterA202_is409_resubmittingTheFirstSkuLandsWithTheFirstAcceptedTime() {
        TestDrop drop = openDrop();
        long otherSku = addSku(drop);
        TestUser user = verifiedUser();
        Binding binding = RegistrationBrokerConfig.mainBinding(properties);
        // 先把发消息的连接建好：新建连接时 RabbitAdmin 会把拓扑重新声明一遍，刚解掉的绑定又回来了
        assertThat(register(verifiedUser(), drop).status()).isEqualTo(200);

        rabbitAdmin.removeBinding(binding);
        Response first;
        try {
            // 不可路由：消息被退回，根本没进队列
            first = register(user, drop);
        } finally {
            rabbitAdmin.declareBinding(binding);
        }
        assertThat(first.status()).isEqualTo(202);

        Response changed = register(user, drop, otherSku);
        assertThat(changed.status()).as("%s", changed).isEqualTo(409);
        assertThat(changed.text("code")).isEqualTo("REGISTRATION_SKU_LOCKED");
        // 「处理中」也显示第一次受理的款式和时间
        Response processing = myRegistration(user, drop);
        assertThat(processing.text("status")).isEqualTo("PROCESSING");
        assertThat(processing.body().get("skuId").asLong()).isEqualTo(drop.skuId());
        assertThat(processing.text("acceptedAt")).isEqualTo(first.text("acceptedAt"));

        // 按原来的款式再提交（等过第一次登记开始的重发冷却）：重发用的是第一次受理的时间，不是这次的
        sleepPastResendCooldown();
        Response retry = register(user, drop);
        assertThat(retry.status()).as("%s", retry).isEqualTo(200);
        assertThat(retry.text("status")).isEqualTo("REGISTERED");
        assertThat(retry.body().get("skuId").asLong()).isEqualTo(drop.skuId());
        assertThat(retry.text("acceptedAt")).isEqualTo(first.text("acceptedAt"));

        Registration row = awaitRow(drop, user);
        assertThat(row.getSkuId()).isEqualTo(drop.skuId());
        assertThat(row.getAcceptedAt()).isEqualTo(LocalDateTime.parse(first.text("acceptedAt")));
    }

    // ---------- 重发冷却 ----------

    @Test
    void retriesWithinTheCooldown_get202WithoutPublishing_afterTheCooldownOneResend() {
        TestDrop drop = openDrop();
        TestUser user = verifiedUser();

        stopConsumer();
        try {
            long before = mainQueueReady();
            Response first = register(user, drop);
            assertThat(first.text("status")).isEqualTo("REGISTERED");

            // 冷却期内：库里没行，也不重发，回 202
            Response cooling = register(user, drop);
            assertThat(cooling.status()).as("%s", cooling).isEqualTo(202);
            assertThat(cooling.text("status")).isEqualTo("PROCESSING");
            assertThat(cooling.text("acceptedAt")).isEqualTo(first.text("acceptedAt"));
            assertThat(mainQueueReady() - before).isEqualTo(1);

            // 冷却期过了：重发一条，等到确认就是 200
            sleepPastResendCooldown();
            Response resent = register(user, drop);
            assertThat(resent.status()).as("%s", resent).isEqualTo(200);
            assertThat(resent.text("status")).isEqualTo("REGISTERED");
            assertThat(mainQueueReady() - before).isEqualTo(2);
        } finally {
            startConsumer();
        }
        awaitDbCount(drop, 1);
        awaitMainQueueEmpty();
        assertThat(dbCount(drop)).isEqualTo(1);
        // 库里有行之后，不论冷却与否都先查库：已登记
        assertThat(register(user, drop).text("status")).isEqualTo("ALREADY_REGISTERED");
    }

    @Test
    void burstFromOneUserWhileTheQueueIsBacklogged_publishesAtMostOneMessagePerCooldown() throws Exception {
        TestDrop drop = openDrop();
        TestUser user = verifiedUser();
        long cooldownMs = properties.confirmTimeout().toMillis();

        stopConsumer();
        List<Response> responses;
        long published;
        long elapsedMs;
        try {
            long before = mainQueueReady();
            List<Callable<Response>> tasks = new ArrayList<>();
            for (int i = 0; i < 200; i++) {
                tasks.add(() -> register(user, drop));
            }
            long start = System.nanoTime();
            responses = concurrently(200, tasks);
            elapsedMs = (System.nanoTime() - start) / 1_000_000;
            published = mainQueueReady() - before;
        } finally {
            startConsumer();
        }

        Map<String, Long> byStatus = countByStatus(responses);
        assertThat(responses).as("%s", byStatus).allMatch(r ->
                (r.status() == 200 && "REGISTERED".equals(r.text("status")))
                        || (r.status() == 202 && "PROCESSING".equals(r.text("status"))));
        assertThat(byStatus.getOrDefault("200 REGISTERED", 0L)).as("%s", byStatus).isGreaterThanOrEqualTo(1);
        // 这一波持续了几个冷却期，最多就发几条（第一次登记本身也占一个冷却期）
        long cooldownWindows = elapsedMs / cooldownMs + 1;
        assertThat(published).as("200 个请求用时 %dms，冷却期 %dms，%s", elapsedMs, cooldownMs, byStatus)
                .isBetween(1L, cooldownWindows);

        awaitDbCount(drop, 1);
        awaitMainQueueEmpty();
        assertThat(dbCount(drop)).isEqualTo(1);
    }
}
