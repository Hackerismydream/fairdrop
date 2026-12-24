package com.fairdrop.registration;

import static org.assertj.core.api.Assertions.assertThat;

import com.fairdrop.registration.broker.BrokerConfirmPublisher;
import com.fairdrop.support.Await;
import com.fairdrop.support.RabbitBroker;
import com.fairdrop.support.Toxiproxy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * 发消息这一步出问题时（BROKER_CONFIRM），登记接口的表现：
 * <ul>
 *   <li>不论发送卡在哪里（建连、握手、连接被 broker 阻塞），用户都在 confirm-timeout 左右拿到 202，请求线程不被占住；</li>
 *   <li>超过「受理时刻 + confirm-timeout」才回来的确认不算成功；这时还没写进 socket 的消息干脆不发；</li>
 *   <li>broker 阻塞了发消息的连接时直接回 202，不再往这条连接里写。</li>
 * </ul>
 */
class PublisherFaultIntegrationTest extends RegistrationTestBase {

    @Autowired
    private BrokerConfirmPublisher publisher;

    @Test
    void handshakeHangs_concurrentRegistrationsAll202WithinTheConfirmTimeout_otherEndpointsStayFast()
            throws Exception {
        TestDrop drop = openDrop();
        List<TestUser> users = verifiedUsers(5);
        TestUser bystander = verifiedUser();
        long budgetMs = properties.confirmTimeout().toMillis() + 1000;

        // 先禁用代理断开现有连接，再加 timeout 毒性（broker 发回来的数据全部扣住），再启用。
        // 之后新建连接时 TCP 能连上，但等不到 connection.start，要等 amqp-client 的握手超时
        List<Timed> results;
        try {
            Toxiproxy.disable(Toxiproxy.RABBITMQ_PROXY);
            Toxiproxy.addTimeout(Toxiproxy.RABBITMQ_PROXY, "hang", 0);
            Toxiproxy.enable(Toxiproxy.RABBITMQ_PROXY);
            List<Callable<Timed>> tasks = new ArrayList<>();
            for (TestUser u : users) {
                tasks.add(() -> timed(() -> register(u, drop)));
            }
            // 不碰 MQ 的接口同时也在被调用
            tasks.add(() -> timed(() -> myRegistration(bystander, drop)));
            results = concurrently(tasks.size(), tasks);
        } finally {
            Toxiproxy.removeToxic(Toxiproxy.RABBITMQ_PROXY, "hang");
            Toxiproxy.enable(Toxiproxy.RABBITMQ_PROXY);
        }

        for (Timed t : results.subList(0, users.size())) {
            assertThat(t.response().status()).as("%s", t).isEqualTo(202);
            assertThat(t.elapsedMs()).as("%s", t).isLessThan(budgetMs);
        }
        Timed me = results.get(users.size());
        assertThat(me.response().status()).isEqualTo(200);
        assertThat(me.elapsedMs()).as("%s", me).isLessThan(1000);

        // 恢复后：消费者重连，同一个用户重试能成功落库
        Await.until(Duration.ofSeconds(60), "登记消费者重连", this::mainQueueConsumers, n -> n >= 1);
        TestUser retrying = users.get(0);
        Response retry = Await.until(Duration.ofSeconds(60), "重试拿到 200",
                () -> register(retrying, drop), r -> r.status() == 200);
        assertThat(List.of("REGISTERED", "ALREADY_REGISTERED")).contains(retry.text("status"));
        Await.until(Duration.ofSeconds(60), "重试的用户落库",
                () -> registrationMapper.findOne(drop.id(), retrying.id()), r -> r != null);
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void slowReconnect_aConfirmArrivingAfterAcceptedPlusTimeout_is202_andTheLateMessageIsNotSent(CapturedOutput output) {
        TestDrop drop = openDrop();
        TestUser user = verifiedUser();
        long budgetMs = properties.confirmTimeout().toMillis() + 1000;

        // 断开现有连接，再让 broker 发回来的每个帧都晚 600ms。重新建连要等 connection.start、tune、open-ok、
        // channel.open-ok、confirm.select-ok 好几个来回，光这几个来回就超过测试里 1.5 秒的确认超时。
        // 改之前：发送在请求线程上做完才开始计确认超时，确认随后就到，这次请求 10 秒多之后回了 200
        Timed first;
        try {
            Toxiproxy.disable(Toxiproxy.RABBITMQ_PROXY);
            Toxiproxy.addDownstreamLatency(Toxiproxy.RABBITMQ_PROXY, "slow_handshake", 600);
            Toxiproxy.enable(Toxiproxy.RABBITMQ_PROXY);
            first = timed(() -> register(user, drop));
        } finally {
            Toxiproxy.removeToxic(Toxiproxy.RABBITMQ_PROXY, "slow_handshake");
            Toxiproxy.enable(Toxiproxy.RABBITMQ_PROXY);
        }
        assertThat(first.response().status()).as("%s", first).isEqualTo(202);
        assertThat(first.elapsedMs()).as("%s", first).isLessThan(budgetMs);

        // 池里的线程建好连接时已经过了截止时刻，这条消息没有发：排空之后库里也没有这个人
        Await.until(Duration.ofSeconds(60), "登记消费者重连", this::mainQueueConsumers, n -> n >= 1);
        awaitMainQueueEmpty();
        assertThat(registrationMapper.findOne(drop.id(), user.id())).isNull();
        assertThat(output.getAll().lines().filter(line -> line.contains("登记确认超时 dropId=" + drop.id()
                + " userId=" + user.id() + " messageId="))).singleElement().asString()
                .matches(".* messageId=[0-9a-f-]+ queueWaitMs=[0-9]+ channelMs=[0-9]+"
                        + " publishMs=- confirmWaitMs=- stage=channel");

        Response retry = register(user, drop);
        assertThat(retry.status()).as("%s", retry).isEqualTo(200);
        awaitDbCount(drop, 1);
    }

    @Test
    void brokerBlocksPublishers_registrationGets202Immediately_andNothingIsWrittenIntoTheBlockedConnection() {
        TestDrop drop = openDrop();
        TestUser first = verifiedUser();
        TestUser second = verifiedUser();
        // 先登记一个人，把发消息的连接建好
        assertThat(register(verifiedUser(), drop).status()).isEqualTo(200);

        RabbitBroker.raiseMemoryAlarm();
        Timed r1;
        Timed r2;
        try {
            // 告警之后第一次发消息，broker 阻塞这条连接并发 connection.blocked 通知
            r1 = timed(() -> register(first, drop));
            Await.until(Duration.ofSeconds(10), "收到 connection.blocked", publisher::isBlocked, b -> b);
            r2 = timed(() -> register(second, drop));
        } finally {
            RabbitBroker.clearMemoryAlarm();
        }
        Await.until(Duration.ofSeconds(30), "收到 connection.unblocked", publisher::isBlocked, b -> !b);
        assertThat(r1.response().status()).as("%s", r1).isEqualTo(202);
        assertThat(r2.response().status()).as("%s", r2).isEqualTo(202);
        assertThat(r2.elapsedMs()).as("收到阻塞通知之后不再等确认：%s", r2).isLessThan(500);

        // 解除告警后，第二个人的消息不会冒出来（根本没发）
        awaitMainQueueEmpty();
        assertThat(registrationMapper.findOne(drop.id(), second.id())).isNull();

        sleepPastResendCooldown();
        Response retry = register(second, drop);
        assertThat(retry.status()).as("%s", retry).isEqualTo(200);
        Await.until(Duration.ofSeconds(60), "第二个人重试后落库",
                () -> registrationMapper.findOne(drop.id(), second.id()), r -> r != null);
    }
}
