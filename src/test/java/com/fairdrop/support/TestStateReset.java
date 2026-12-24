package com.fairdrop.support;

import com.fairdrop.registration.RegistrationProperties;
import com.fairdrop.registration.readiness.RabbitQueueProbe;
import com.fairdrop.payment.infrastructure.BackfillQueueConfig;
import com.fairdrop.payment.infrastructure.mock.MockPaymentChannel;
import jakarta.annotation.PostConstruct;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * 每个测试上下文启动时，把测试碰过的共享中间件恢复干净，和「先删表再建表」配套：
 * <ul>
 *   <li>上一轮中途退出时可能留下了故障注入：Toxiproxy 的代理被禁用、带着毒性，redis-app 指到了从节点
 *       （slow 测试的切主），MySQL 全局只读，RabbitMQ 内存告警（见 {@link Toxiproxy}、{@link MysqlAdmin}、
 *       {@link RabbitBroker}），先恢复；</li>
 *   <li>表重建后 id 从 1 重新开始，Redis db 1 里上一轮留下的 key 会冒充新数据（比如 reg:{1}:window 冒充新发售的
 *       登记窗口），所以按 {@link #REDIS_PREFIXES} 删掉；</li>
 *   <li>上一轮中途退出时队列里可能还有消息，会被写进新建的空表，所以清空测试用的主队列和死信队列。
 *       登记队列每个上下文各有一套（见 application-test.yml），清空时顺带声明出来。</li>
 * </ul>
 * 在 Bean 初始化阶段执行，早于消费者启动（SmartLifecycle）和登记窗口预热（ApplicationRunner）。
 * 只删测试的 Redis db 1、清名字带 .test 的队列，不碰开发数据；恢复故障注入是实例级别的，但只是恢复成正常状态。
 *
 * <p>这是 src/test 下的普通 @Component，会被组件扫描进所有带 test profile 的测试上下文。
 */
@Component
@Profile("test")
public class TestStateReset {

    /**
     * 测试上下文启动时要清掉的 Redis key 前缀（db 1）。新模块在 Redis 里存了按 id 编号的数据，就把自己的前缀加进来。
     * 登录 token（login:）、验证码（login:code: 这类）不在里面：手机号每次随机，不会撞上。
     */
    public static final List<String> REDIS_PREFIXES = List.of(
            "drop-page:", "pickup:", "fcfs:", "reg:");     // 登记：窗口、去重位、首次受理记录、重发冷却、对照组的 Stream

    private final com.fairdrop.moderation.application.ModerationProperties moderation;
    private final MockPaymentChannel mock;
    private final BackfillQueueConfig backfill;
    private final StringRedisTemplate redis;
    private final AmqpAdmin rabbitAdmin;
    private final RegistrationProperties properties;
    private final RabbitQueueProbe queues;

    public TestStateReset(StringRedisTemplate redis, AmqpAdmin rabbitAdmin, RegistrationProperties properties,
            com.fairdrop.moderation.application.ModerationProperties moderation,
                          MockPaymentChannel mock, BackfillQueueConfig backfill, RabbitQueueProbe queues) {
        this.moderation = moderation;
        this.backfill = backfill;
        this.mock=mock;
        this.redis = redis;
        this.rabbitAdmin = rabbitAdmin;
        this.properties = properties;
        this.queues = queues;
    }

    @PostConstruct
    void reset() {
        if (!backfill.queue().endsWith(".test")) throw new IllegalStateException("拒绝清空非测试递补队列");
        if (!properties.rabbit().queue().endsWith(".test")) {
            throw new IllegalStateException("测试上下文用的不是测试队列，拒绝清空: " + properties.rabbit().queue());
        }
        // 先恢复代理：redis-app 要是还指着别处，下面清 Redis 就清错了地方
        Toxiproxy.resetAll();
        Toxiproxy.restoreRedisApp();
        MysqlAdmin.setReadOnly(false);
        RabbitBroker.clearMemoryAlarm();
        for (String prefix : REDIS_PREFIXES) {
            deleteByPrefix(prefix);
        }
        // purgeQueue 会先建连，建连时 RabbitAdmin 把交换机、队列、绑定都声明好
        for(String queue:List.of(moderation.rabbit().queue(),moderation.rabbit().deadLetterQueue())){
            if(!queue.endsWith(".test"))throw new IllegalStateException("拒绝清空非测试队列");
            rabbitAdmin.purgeQueue(queue,false);
        }
        mock.reset();
        rabbitAdmin.purgeQueue("fairdrop.fcfs-order.test", false);
        rabbitAdmin.purgeQueue("fairdrop.fcfs-order.dlq.test", false);
        rabbitAdmin.purgeQueue(backfill.queue(), false);
        rabbitAdmin.purgeQueue(backfill.dlq(), false);
        rabbitAdmin.purgeQueue(properties.rabbit().queue(), false);
        rabbitAdmin.purgeQueue(properties.rabbit().deadLetterQueue(), false);
    }

    /**
     * 开抽前检查要读管理 API 的队列统计。登记队列是这个上下文新声明的，过几秒才有第一次采样，在那之前检查一律不通过，
     * 所以等有了统计再开始跑测试。队列里只有这个上下文自己的消息，之后读到的数和别的测试类无关。
     */
    @EventListener(ApplicationReadyEvent.class)
    void awaitQueueStatistics() {
        for (String queue : List.of(properties.rabbit().queue(), properties.rabbit().deadLetterQueue())) {
            Await.until(Duration.ofSeconds(30), "管理 API 有队列 " + queue + " 的统计",
                    () -> queues.depth(queue), depth -> depth.error() == null);
        }
    }

    private void deleteByPrefix(String prefix) {
        List<String> keys = new ArrayList<>();
        try (Cursor<String> cursor = redis.scan(ScanOptions.scanOptions().match(prefix + "*").count(1000).build())) {
            cursor.forEachRemaining(keys::add);
        }
        if (!keys.isEmpty()) {
            redis.delete(keys);
        }
    }
}
