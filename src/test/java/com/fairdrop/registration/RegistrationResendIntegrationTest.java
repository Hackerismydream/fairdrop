package com.fairdrop.registration;

import static org.assertj.core.api.Assertions.assertThat;

import com.fairdrop.registration.broker.RegistrationBrokerConfig;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Binding;

/**
 * 去重位已经在、库里还没有行的那段时间（BROKER_CONFIRM）：款式和受理时间以第一次受理为准。
 * 重发用第一次的，换款式一律 409，不回 200。
 *
 * <p>这几个测试都要在「库里还没有行」时提交，所以要么先停掉消费者，要么让第一次的消息根本进不了队列。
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

        // 按原来的款式再提交：重发用的是第一次受理的时间，不是这次的
        Response retry = register(user, drop);
        assertThat(retry.status()).as("%s", retry).isEqualTo(200);
        assertThat(retry.text("status")).isEqualTo("REGISTERED");
        assertThat(retry.body().get("skuId").asLong()).isEqualTo(drop.skuId());
        assertThat(retry.text("acceptedAt")).isEqualTo(first.text("acceptedAt"));

        Registration row = awaitRow(drop, user);
        assertThat(row.getSkuId()).isEqualTo(drop.skuId());
        assertThat(row.getAcceptedAt()).isEqualTo(LocalDateTime.parse(first.text("acceptedAt")));
    }
}
