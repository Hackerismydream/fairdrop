package com.fairdrop.moderation;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fairdrop.moderation.application.*;
import com.fairdrop.moderation.domain.*;
import com.fairdrop.moderation.interfaces.PostModerationListener;
import com.fairdrop.support.*;
import com.fairdrop.user.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.Channel;

import org.junit.jupiter.api.*;
import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.AbstractDataSource;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

@DirtiesContext
@Import(ModerationTransportIntegrationTest.DatabaseRoute.class)
@TestPropertySource(
        properties = {
            "spring.data.redis.port=16379",
            "fairdrop.moderation.relay.interval=1h",
            "fairdrop.moderation.lead.sync-interval=1h",
            "fairdrop.moderation.rabbit.queue=moderation.transport.test",
            "fairdrop.moderation.rabbit.exchange=moderation.transport.test",
            "fairdrop.moderation.rabbit.dead-letter-queue=moderation.transport.dlq.test",
            "fairdrop.moderation.rabbit.dead-letter-exchange=moderation.transport.dlx.test"
        })
class ModerationTransportIntegrationTest extends ModerationTestBase {
    @Autowired ModerationProperties config;
    @Autowired JdbcClient db;
    @Autowired AmqpAdmin amqp;
    @Autowired RabbitTemplate rabbit;
    @Autowired ConsumerControl control;
    @Autowired PostDispatchService relay;
    @Autowired PostRepository posts;

    @Autowired
    @Qualifier("moderationListenerContainer")
    SimpleMessageListenerContainer container;

    @Autowired RoutingDataSource route;
    @Autowired java.time.Clock clock;

    // TestStateReset and seed operations still use the ordinary test database. During the fault
    // the shared proxy is borrowed under the compose lock; Redis for this context uses its direct
    // port.
    static class RoutingDataSource extends AbstractDataSource {
        volatile boolean proxy;
        volatile CountDownLatch failed;

        public Connection getConnection() throws SQLException {
            return getConnection("fairdrop", "fairdrop");
        }

        public Connection getConnection(String user, String password) throws SQLException {
            try {
                return DriverManager.getConnection(
                        "jdbc:mysql://127.0.0.1:"
                                + (proxy ? 26379 : 13306)
                                + "/fairdrop_test?connectTimeout=500&socketTimeout=2000",
                        user,
                        password);
            } catch (SQLException e) {
                if (proxy && failed != null) failed.countDown();
                throw e;
            }
        }
    }

    @TestConfiguration
    static class DatabaseRoute {
        @Bean
        RoutingDataSource dataSource() {
            return new RoutingDataSource();
        }
    }

    long queued() {
        var now = java.time.LocalDateTime.now(clock).minusSeconds(1);
        var key = new org.springframework.jdbc.support.GeneratedKeyHolder();
        db.sql(
                        """
INSERT INTO fd_post(drop_id,kind,author_id,content,content_sha256,client_request_id,publish_policy,status,
    rule_version,rule_verdict,next_dispatch_at,created_at,updated_at)
VALUES(1,'POST',1,'代抽 私我',SHA2('代抽 私我',256),UUID(),'PRE','QUEUED_HIDDEN','v1','BLOCK',?,?,?)
""")
                .params(now, now, now)
                .update(key);
        return key.getKey().longValue();
    }

    @Test
    void unboundRelayRetriesAndPausedConsumersKeepBacklog() {
        var q = config.rabbit();
        Binding binding =
                new Binding(
                        q.queue(),
                        Binding.DestinationType.QUEUE,
                        q.exchange(),
                        q.routingKey(),
                        null);
        control.apply(0, 2);
        long id = queued();
        try {
            amqp.removeBinding(binding);
            relay.dispatchDue();
            var failed = posts.get(id).orElseThrow();
            assertThat(failed.status().queued()).isTrue();
            assertThat(failed.dispatchCount()).isZero();
            assertThat(failed.nextDispatchAt()).isAfter(failed.createdAt());
        } finally {
            amqp.declareBinding(binding);
        }
        db.sql("UPDATE fd_post SET next_dispatch_at=? WHERE id=?")
                .params(java.time.LocalDateTime.now(clock).minusSeconds(1), id)
                .update();
        relay.schedule();
        Await.until(
                Duration.ofSeconds(5),
                "等转发确认",
                () -> posts.get(id).orElseThrow(),
                p -> p.dispatchCount() == 1);
        assertThat(posts.get(id).orElseThrow().nextDispatchAt()).isNull();
        assertThat(amqp.getQueueInfo(q.queue()).getMessageCount()).isOne();
        control.apply(1, 2);
        Await.until(
                Duration.ofSeconds(10),
                "单消费者审完",
                () -> posts.get(id).orElseThrow(),
                p -> p.status() == PostStatus.REMOVED);
        assertThat(container.getActiveConsumerCount()).isOne();
        control.apply(4, 20);
        Await.until(
                Duration.ofSeconds(10), "恢复四个消费者", container::getActiveConsumerCount, n -> n == 4);
    }

    @Test
    void readOnlyWriteIsRetriedBeforeAcknowledgement() throws Exception {
        var service = mock(ModerationService.class);
        var channel = mock(Channel.class);
        when(channel.isOpen()).thenReturn(true);
        var readOnly =
                new UncategorizedSQLException(
                        "write", "UPDATE", new SQLException("read only", "HY000", 1290));
        when(service.moderate(7))
                .thenThrow(readOnly)
                .thenReturn(ModerationService.Result.CONCLUDED);
        var listener =
                new PostModerationListener(
                        new ObjectMapper(), mock(RateGate.class), service, config);
        var msg = new Message("{\"postId\":7}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        msg.getMessageProperties().setDeliveryTag(23);
        listener.onMessage(msg, channel);
        verify(service, times(2)).moderate(7);
        verify(channel).basicAck(23, false);
        verify(channel, never()).basicNack(anyLong(), anyBoolean(), anyBoolean());
    }

    @Test
    void malformedMessagesDeadLetterAndMysqlOutageRetries() throws Exception {
        var r = config.rabbit();
        rabbit.send(r.exchange(), r.routingKey(), new Message("bad".getBytes()));
        Await.until(
                Duration.ofSeconds(10),
                "格式错误的消息进死信",
                () -> amqp.getQueueInfo(r.deadLetterQueue()).getMessageCount(),
                n -> n >= 1);
        amqp.purgeQueue(r.deadLetterQueue(), false);
        long id = queued();
        Toxiproxy.pointTo(Toxiproxy.REDIS_APP_PROXY, "mysql:3306");
        try {
            route.proxy = true;
            assertThat(db.sql("SELECT 1").query(Integer.class).single()).isOne();
            Toxiproxy.disable(Toxiproxy.REDIS_APP_PROXY);
            route.failed = new CountDownLatch(1);
            rabbit.send(
                    r.exchange(),
                    r.routingKey(),
                    new Message(("{\"postId\":" + id + "}").getBytes()));
            assertThat(route.failed.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(amqp.getQueueInfo(r.deadLetterQueue()).getMessageCount()).isZero();
            Toxiproxy.enable(Toxiproxy.REDIS_APP_PROXY);
            Await.until(
                    Duration.ofSeconds(12),
                    "库恢复后审完",
                    () -> posts.get(id).orElseThrow(),
                    p -> p.status() == PostStatus.REMOVED);
            assertThat(amqp.getQueueInfo(r.deadLetterQueue()).getMessageCount()).isZero();
        } finally {
            route.proxy = false;
            Toxiproxy.restoreRedisApp();
        }
    }
}
