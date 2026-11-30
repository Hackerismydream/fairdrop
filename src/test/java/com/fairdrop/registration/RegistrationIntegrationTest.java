package com.fairdrop.registration;

import static org.assertj.core.api.Assertions.assertThat;

import com.fairdrop.registration.broker.RegistrationBrokerConfig;
import com.fairdrop.support.Await;
import com.fairdrop.support.Toxiproxy;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.MessagePostProcessor;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * 登记链路 v1，默认的 BROKER_CONFIRM 模式。全部走真实的 HTTP、Redis、RabbitMQ（经 Toxiproxy）、MySQL。
 */
class RegistrationIntegrationTest extends RegistrationTestBase {

    @Autowired
    private RabbitTemplate rabbitTemplate;

    @Autowired
    private ObjectMapper mapper;

    // ---------- 一人一签 ----------

    @Test
    void sameUser_concurrentRequests_leaveExactlyOneRow() throws Exception {
        assertSameUserLeavesOneRow(16);
    }

    @Test
    @Tag("stress")
    void sameUser_200ConcurrentRequests_leaveExactlyOneRow() throws Exception {
        assertSameUserLeavesOneRow(200);
    }

    private void assertSameUserLeavesOneRow(int concurrency) throws Exception {
        TestDrop drop = openDrop();
        TestUser user = verifiedUser();

        AtomicLong published = new AtomicLong();
        MessagePostProcessor counter = message -> {
            try {
                if (mapper.readTree(message.getBody()).path("dropId").asLong() == drop.id()) {
                    published.incrementAndGet();
                }
            } catch (IOException e) {
                throw new AmqpException("无法读取登记消息", e);
            }
            return message;
        };
        rabbitTemplate.addBeforePublishPostProcessors(counter);
        List<RetryTrace> traces;
        try {
            traces = submitConcurrently(java.util.Collections.nCopies(concurrency, user), drop, concurrency);
        } finally {
            rabbitTemplate.removeBeforePublishPostProcessor(counter);
        }
        assertPublishedWithinCooldown(traces, published.get());
        List<Response> responses = traces.stream().map(RetryTrace::last).toList();

        Map<String, Long> byStatus = countByStatus(responses);
        // 只有一个请求拿到「新登记」。其余的去重位已存在：库里有行就是「已登记」；没有行时，
        // 抢到重发冷却的那个重发并等确认（REGISTERED），冷却期内的回 202 处理中。没有 4xx/5xx
        assertThat(responses).as("%s", byStatus).allMatch(r ->
                (r.status() == 200 && List.of("REGISTERED", "ALREADY_REGISTERED").contains(r.text("status")))
                        || (r.status() == 202 && "PROCESSING".equals(r.text("status"))));
        assertThat(byStatus.getOrDefault("200 REGISTERED", 0L)).as("%s", byStatus).isGreaterThanOrEqualTo(1);

        awaitDbCount(drop, 1);
        awaitMainQueueEmpty();
        assertThat(dbCount(drop)).isEqualTo(1);
        assertThat(gate.bitCount(drop.id())).isEqualTo(1);
    }

    @Test
    void distinctUsers_registerConcurrently_oneRowPerUser() throws Exception {
        assertDistinctUsersRegistered(50, 16);
    }

    @Test
    @Tag("stress")
    void thousandDistinctUsers_registerConcurrently_exactlyThousandRows() throws Exception {
        assertFirstBusyRate(assertDistinctUsersRegistered(1000, 200));
    }

    private List<RetryTrace> assertDistinctUsersRegistered(int userCount, int concurrency) throws Exception {
        TestDrop drop = openDrop();
        List<TestUser> users = verifiedUsers(userCount);

        List<RetryTrace> traces = submitConcurrently(users, drop, concurrency);
        assertThat(traces.stream().map(RetryTrace::last)).allMatch(r -> r.status() == 200);
        awaitDbCount(drop, userCount);
        awaitMainQueueEmpty();
        assertThat(gate.bitCount(drop.id())).isEqualTo(userCount);
        assertDistinctRegistrations(drop, traces);
        return traces;
    }

    // ---------- 登记窗口（Redis 时钟） ----------

    @Test
    void afterDeadline_registrationIsRejected_evenForSomeoneAlreadyRegistered() {
        TestDrop drop = dropClosingIn(Duration.ofSeconds(3));
        TestUser early = verifiedUser();
        TestUser late = verifiedUser();
        assertThat(register(early, drop).status()).isEqualTo(200);

        awaitRedisTimePast(drop.closesAt());

        Response rejected = register(late, drop);
        assertThat(rejected.status()).isEqualTo(409);
        assertThat(rejected.text("code")).isEqualTo("REGISTRATION_CLOSED");
        assertThat(gate.isMarked(drop.id(), late.id())).isFalse();
        // 截止后一律拒收：去重位已存在的人也不重发，开抽前检查才站得住
        assertThat(register(early, drop).text("code")).isEqualTo("REGISTRATION_CLOSED");

        awaitDbCount(drop, 1);
        assertThat(myRegistration(early, drop).text("status")).isEqualTo("REGISTERED");
        assertThat(myRegistration(late, drop).text("status")).isEqualTo("NOT_REGISTERED");
    }

    @Test
    void beforeOpening_registrationIsRejected() {
        LocalDateTime now = LocalDateTime.now(clock);
        TestDrop drop = createDrop(now.plusHours(1), now.plusHours(2));
        TestUser user = verifiedUser();

        Response r = register(user, drop);
        assertThat(r.status()).isEqualTo(409);
        assertThat(r.text("code")).isEqualTo("REGISTRATION_NOT_OPEN");
        assertThat(gate.isMarked(drop.id(), user.id())).isFalse();
    }

    // ---------- 确认失败 / 超时 → 202，恢复后重试能入库 ----------

    @Test
    void unroutableMessage_returns202_thenRetryAfterFixSucceeds() {
        TestDrop drop = openDrop();
        TestUser user = verifiedUser();
        Binding binding = RegistrationBrokerConfig.mainBinding(properties);
        // 先把发消息的连接建好：新建连接时 RabbitAdmin 会把拓扑重新声明一遍，刚解掉的绑定又回来了
        assertThat(register(verifiedUser(), drop).status()).isEqualTo(200);

        rabbitAdmin.removeBinding(binding);
        Response first;
        try {
            // 交换机还在、绑定没了：broker 退回消息，然后照样回 ack。只看 ack 的话这里会错报成功
            first = register(user, drop);
        } finally {
            rabbitAdmin.declareBinding(binding);
        }
        assertThat(first.status()).isEqualTo(202);
        assertThat(first.text("status")).isEqualTo("PROCESSING");
        assertThat(first.text("message")).isEqualTo("处理中，请稍后查看");
        // 去重位已经写了，消息却没进队列：这就是「去重位先于确认写入」的那个坑
        assertThat(gate.isMarked(drop.id(), user.id())).isTrue();
        assertThat(myRegistration(user, drop).text("status")).isEqualTo("PROCESSING");
        assertThat(registrationMapper.findOne(drop.id(), user.id())).isNull();

        // 同一用户过了重发冷却再重试：去重位已存在 → 查库没有 → 重发并等确认 → 成功
        sleepPastResendCooldown();
        Response retry = register(user, drop);
        assertThat(retry.status()).isEqualTo(200);
        assertThat(retry.text("status")).isEqualTo("REGISTERED");
        awaitRow(drop, user);
        assertThat(myRegistration(user, drop).text("status")).isEqualTo("REGISTERED");
    }

    @Test
    void brokerDisconnected_returns202_thenRetryAfterRecoverySucceeds() {
        TestDrop drop = openDrop();
        TestUser user = verifiedUser();

        Toxiproxy.disable(Toxiproxy.RABBITMQ_PROXY);
        Response first;
        try {
            first = register(user, drop);
        } finally {
            Toxiproxy.enable(Toxiproxy.RABBITMQ_PROXY);
        }
        assertThat(first.status()).isEqualTo(202);
        assertThat(first.text("status")).isEqualTo("PROCESSING");
        assertThat(dbCount(drop)).isZero();

        // 等消费者重新连上 broker（容器默认 5 秒重试一次）、过了重发冷却，再让用户重试
        Await.until(Duration.ofSeconds(30), "登记消费者重连", this::mainQueueConsumers, n -> n >= 1);
        sleepPastResendCooldown();
        Response retry = register(user, drop);
        assertThat(retry.status()).isEqualTo(200);
        assertThat(retry.text("status")).isEqualTo("REGISTERED");
        awaitDbCount(drop, 1);
    }

    @Test
    void confirmTimeout_returns202_andTheMessageMayStillLand() {
        TestDrop drop = openDrop();
        // 先成功登记一个人，把发消息的连接和通道建好；否则建连本身也要被延迟拖住
        assertThat(register(verifiedUser(), drop).status()).isEqualTo(200);
        TestUser user = verifiedUser();

        Toxiproxy.addDownstreamLatency(Toxiproxy.RABBITMQ_PROXY, "slow_confirm", 3000);
        Response first;
        try {
            // broker 早就落盘了，只是确认要 3 秒才回来，超过了 confirm-timeout（测试里 1.5 秒）
            first = register(user, drop);
        } finally {
            Toxiproxy.removeToxic(Toxiproxy.RABBITMQ_PROXY, "slow_confirm");
        }
        assertThat(first.status()).isEqualTo(202);
        assertThat(first.text("status")).isEqualTo("PROCESSING");

        // 超时不等于丢失：消息其实在队列里，消费者照样把它写进库。告诉用户「处理中」而不是「失败」，就是这个原因
        awaitDbCount(drop, 2);
        Response retry = register(user, drop);
        assertThat(retry.status()).isEqualTo(200);
        assertThat(retry.text("status")).isEqualTo("ALREADY_REGISTERED");
    }

    // ---------- 开抽前检查 ----------

    @Test
    void drawReadiness_isFalseWhileQueueNotDrained_trueAfterDrain() {
        TestUser admin = admin();
        List<TestUser> users = verifiedUsers(20);

        registrationListenerContainer.stop();
        TestDrop drop;
        try {
            Await.until(Duration.ofSeconds(30), "主队列没有消费者", this::mainQueueConsumers, n -> n == 0);
            drop = dropClosingIn(Duration.ofSeconds(4));
            for (TestUser u : users) {
                assertThat(register(u, drop).text("status")).isEqualTo("REGISTERED");
            }

            Response beforeDeadline = readiness(admin.token(), drop.id());
            assertThat(beforeDeadline.status()).isEqualTo(200);
            assertThat(beforeDeadline.body().get("ready").asBoolean()).isFalse();
            assertThat(beforeDeadline.body().get("deadlinePassed").asBoolean()).isFalse();

            awaitRedisTimePast(drop.closesAt().plus(properties.settleAfterClose()));
            Response notDrained = readiness(admin.token(), drop.id());
            assertThat(notDrained.body().get("deadlinePassed").asBoolean()).isTrue();
            assertThat(notDrained.body().get("settled").asBoolean()).isTrue();
            assertThat(notDrained.body().get("ready").asBoolean()).as("%s", notDrained).isFalse();
            assertThat(notDrained.body().at("/mainQueue/ready").asLong()).isGreaterThanOrEqualTo(20);
            assertThat(notDrained.body().get("dbRegistrations").asLong()).isZero();
            assertThat(notDrained.body().get("redisBitcount").asLong()).isEqualTo(20);
            assertThat(notDrained.body().get("reasons").toString()).contains("主队列");
        } finally {
            registrationListenerContainer.start();
        }

        Response drained = Await.until(Duration.ofSeconds(60), "开抽前检查变成 ready",
                () -> readiness(admin.token(), drop.id()), r -> r.body().get("ready").asBoolean());
        // ready 的那一刻，库里必须已经是全部 20 条
        assertThat(drained.body().get("dbRegistrations").asLong()).isEqualTo(20);
        assertThat(drained.body().at("/mainQueue/ready").asLong()).isZero();
        assertThat(drained.body().at("/mainQueue/unacked").asLong()).isZero();
        assertThat(drained.body().at("/deadLetterQueue/ready").asLong()).isZero();
        assertThat(drained.body().get("reasons")).isEmpty();
        assertThat(drained.body().get("ackMode").asText()).isEqualTo("BROKER_CONFIRM");
    }

    @Test
    void badMessages_goToDeadLetterQueue_andBlockTheDraw() {
        LocalDateTime now = LocalDateTime.now(clock);
        TestDrop closedLongAgo = createDrop(now.minusHours(2), now.minusHours(1));
        TestUser admin = admin();
        String dlq = properties.rabbit().deadLetterQueue();
        try {
            rabbitTemplate.send(properties.rabbit().exchange(), properties.rabbit().routingKey(),
                    MessageBuilder.withBody("not json".getBytes(StandardCharsets.UTF_8)).build());
            rabbitTemplate.send(properties.rabbit().exchange(), properties.rabbit().routingKey(),
                    MessageBuilder.withBody("{\"messageId\":\"x\",\"dropId\":0,\"userId\":1,\"skuId\":1,\"acceptedAtMs\":1}"
                            .getBytes(StandardCharsets.UTF_8)).build());
            Await.until(Duration.ofSeconds(30), "两条坏消息进死信队列", () -> liveReady(dlq), n -> n >= 2);

            Response r = readiness(admin.token(), closedLongAgo.id());
            assertThat(r.body().get("ready").asBoolean()).isFalse();
            assertThat(r.body().at("/deadLetterQueue/ready").asLong()).isGreaterThanOrEqualTo(2);
            assertThat(r.body().get("reasons").toString()).contains("死信队列");
        } finally {
            rabbitAdmin.purgeQueue(dlq, false);
        }
    }

    // ---------- 资格、参数、鉴权 ----------

    @Test
    void ineligibleUser_isRejected_beforeTakingTheDedupBit() {
        TestDrop drop = openDrop();
        TestUser user = unverifiedUser();

        Response r = register(user, drop);
        assertThat(r.status()).isEqualTo(403);
        assertThat(r.text("code")).isEqualTo("REAL_NAME_REQUIRED");
        assertThat(gate.isMarked(drop.id(), user.id())).isFalse();
    }

    @Test
    void skuOfAnotherDrop_isRejected() {
        TestDrop drop = openDrop();
        TestDrop other = openDrop();
        Response r = register(verifiedUser().token(), drop.id(), other.skuId());
        assertThat(r.status()).isEqualTo(400);
        assertThat(r.text("code")).isEqualTo("SKU_NOT_IN_DROP");
    }

    @Test
    void switchingSkuAfterRegistering_is409_namingTheChosenSku() {
        TestDrop drop = openDrop();
        long otherSku = addSku(drop);
        TestUser user = verifiedUser();
        assertThat(register(user, drop).status()).isEqualTo(200);

        Response changed = register(user, drop, otherSku);
        assertLockedTo(changed, drop.skuId(), "测试款");
        assertThat(changed.text("detail")).isEqualTo("你在这场发售已经选了「测试款」，登记后不能更换；登记状态请查看「我的登记」");
    }

    @Test
    void malformedBody_is400InvalidRequestBody_beforeTakingTheDedupBit() {
        TestDrop drop = openDrop();
        TestUser user = verifiedUser();
        // 小数不再被截成整数；类型不对、不是合法 JSON 也一样
        for (String body : new String[] {"{\"skuId\":" + drop.skuId() + ".5}", "{\"skuId\":\"abc\"}", "{\"skuId\":"}) {
            Response r = registerWithBody(user.token(), drop.id(), body);
            assertThat(r.status()).as("%s -> %s", body, r).isEqualTo(400);
            assertThat(r.text("code")).as(body).isEqualTo("INVALID_REQUEST_BODY");
        }
        assertThat(gate.isMarked(drop.id(), user.id())).isFalse();
        // 整数照常
        assertThat(registerWithBody(user.token(), drop.id(), "{\"skuId\":" + drop.skuId() + "}").status())
                .isEqualTo(200);
    }

    @Test
    void registration_requiresLogin_andReadiness_requiresAdmin() {
        TestDrop drop = openDrop();
        assertThat(register(null, drop.id(), drop.skuId()).status()).isEqualTo(401);
        assertThat(readiness(null, drop.id()).status()).isEqualTo(401);
        assertThat(readiness(verifiedUser().token(), drop.id()).status()).isEqualTo(403);
        assertThat(readiness(admin().token(), drop.id()).status()).isEqualTo(200);
    }

    @Test
    void myRegistration_followsTheDatabase() {
        TestDrop drop = openDrop();
        TestUser user = verifiedUser();
        assertThat(myRegistration(user, drop).text("status")).isEqualTo("NOT_REGISTERED");

        Response r = register(user, drop);
        assertThat(r.text("status")).isEqualTo("REGISTERED");
        awaitDbCount(drop, 1);

        Response mine = myRegistration(user, drop);
        assertThat(mine.text("status")).isEqualTo("REGISTERED");
        assertThat(mine.body().get("skuId").asLong()).isEqualTo(drop.skuId());
        assertThat(mine.text("acceptedAt")).isEqualTo(r.text("acceptedAt"));
        // 已登记的人再提交：去重位存在、库里有 → 已登记，不再发消息
        assertThat(register(user, drop).text("status")).isEqualTo("ALREADY_REGISTERED");
    }
}
