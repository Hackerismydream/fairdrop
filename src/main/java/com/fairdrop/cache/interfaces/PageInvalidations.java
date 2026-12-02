package com.fairdrop.cache.interfaces;

import com.fairdrop.cache.application.PageStorage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

@ConditionalOnProperty(name = "fairdrop.cache.enabled", matchIfMissing = true)
@Component("pageSubscription")
class PageInvalidations extends RedisMessageListenerContainer {
    private static final Logger log = LoggerFactory.getLogger(PageInvalidations.class);
    private final ScheduledExecutorService starter = Executors.newSingleThreadScheduledExecutor(r -> {
        var thread = new Thread(r, "page-subscription-start");
        thread.setDaemon(true);
        return thread;
    });

    PageInvalidations(RedisConnectionFactory factory, PageStorage storage,
                      @Value("${spring.data.redis.database:0}") int db) {
        setConnectionFactory(factory);
        addMessageListener((message, pattern) -> storage.evictLocal(Long.parseLong(
                new String(message.getBody(), StandardCharsets.US_ASCII))),
                new ChannelTopic("drop-page:changes:" + db));
    }

    @Override
    public boolean isAutoStartup() {
        return false;
    }

    @EventListener(ApplicationReadyEvent.class)
    void connectAfterReady() {
        starter.execute(this::connect);
    }

    private synchronized void connect() {
        if (starter.isShutdown()) return;
        try {
            start();
            log.info("发售页缓存订阅已建立");
        } catch (RuntimeException unavailable) {
            // 首次订阅失败后容器仍标记为 running。重置后才能再次 start；
            // 已建立订阅的网络恢复由 Spring Data Redis 负责。
            stop();
            log.warn("发售页缓存订阅未建立，稍后重试：{}", unavailable.getClass().getSimpleName());
            starter.schedule(this::connect, 2, TimeUnit.SECONDS);
        }
    }

    @Override
    public synchronized void destroy() throws Exception {
        starter.shutdownNow();
        super.destroy();
    }
}
