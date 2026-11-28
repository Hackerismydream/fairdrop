package com.fairdrop.support;

import com.fairdrop.registration.RegistrationProperties;
import jakarta.annotation.PostConstruct;
import java.util.ArrayList;
import java.util.List;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.context.annotation.Profile;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * 每个测试上下文启动时，把登记相关的中间件状态清干净，和「先删表再建表」配套：
 * <ul>
 *   <li>上一轮中途退出时可能留下了故障注入：MySQL 全局只读、RabbitMQ 内存告警（见 {@link MysqlAdmin}、
 *       {@link RabbitBroker}），先恢复；</li>
 *   <li>表重建后发售 id 从 1 重新开始，Redis 里上一轮留下的 reg:{1}:window 会冒充新发售的登记窗口，所以删掉 reg:*；</li>
 *   <li>上一轮中途退出时队列里可能还有消息，会被写进新建的空表，所以清空测试用的主队列和死信队列。</li>
 * </ul>
 * 在 Bean 初始化阶段执行，早于消费者启动（SmartLifecycle）和登记窗口预热（ApplicationRunner）。
 * 只动测试的 Redis db 1 和名字带 .test 的队列，不碰开发数据；恢复故障注入是实例级别的，但只是恢复成正常状态。
 *
 * <p>这是 src/test 下的普通 @Component，会被组件扫描进所有带 test profile 的测试上下文。
 */
@Component
@Profile("test")
public class RegistrationStateReset {

    private final StringRedisTemplate redis;
    private final AmqpAdmin rabbitAdmin;
    private final RegistrationProperties properties;

    public RegistrationStateReset(StringRedisTemplate redis, AmqpAdmin rabbitAdmin,
                                  RegistrationProperties properties) {
        this.redis = redis;
        this.rabbitAdmin = rabbitAdmin;
        this.properties = properties;
    }

    @PostConstruct
    void reset() {
        if (!properties.rabbit().queue().endsWith(".test")) {
            throw new IllegalStateException("测试上下文用的不是测试队列，拒绝清空: " + properties.rabbit().queue());
        }
        MysqlAdmin.setReadOnly(false);
        RabbitBroker.clearMemoryAlarm();
        List<String> keys = new ArrayList<>();
        try (Cursor<String> cursor = redis.scan(ScanOptions.scanOptions().match("reg:*").count(1000).build())) {
            cursor.forEachRemaining(keys::add);
        }
        if (!keys.isEmpty()) {
            redis.delete(keys);
        }
        // purgeQueue 会先建连，建连时 RabbitAdmin 把交换机、队列、绑定都声明好
        rabbitAdmin.purgeQueue(properties.rabbit().queue(), false);
        rabbitAdmin.purgeQueue(properties.rabbit().deadLetterQueue(), false);
    }
}
