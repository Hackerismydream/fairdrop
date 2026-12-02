package com.fairdrop.cache.interfaces;

import com.fairdrop.cache.application.PageStorage;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.*;

import java.nio.charset.StandardCharsets;

@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
        name = "fairdrop.cache.enabled",
        matchIfMissing = true)
@Configuration
class PageInvalidations {
    @Bean
    RedisMessageListenerContainer pageSubscription(
            RedisConnectionFactory factory,
            PageStorage storage,
            @Value("${spring.data.redis.database:0}") int db) {
        var container = new RedisMessageListenerContainer();
        container.setConnectionFactory(factory);
        container.addMessageListener(
                (message, pattern) -> {
                    long id =
                            Long.parseLong(
                                    new String(message.getBody(), StandardCharsets.US_ASCII));
                    storage.evictLocal(id);
                },
                new ChannelTopic("drop-page:changes:" + db));
        return container;
    }
}
