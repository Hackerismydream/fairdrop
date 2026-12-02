package com.fairdrop.cache.interfaces;

import com.fairdrop.cache.application.PageStorage;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.connection.RedisConnectionFactory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PageSubscriptionStartupTest {
    @Test
    void contextStartsWhenRedisCannotConnect() {
        var redis = mock(RedisConnectionFactory.class);
        when(redis.getConnection()).thenThrow(new RedisConnectionFailureException("offline"));
        try (var app = new AnnotationConfigApplicationContext()) {
            app.registerBean(RedisConnectionFactory.class, () -> redis);
            app.registerBean(PageStorage.class, () -> mock(PageStorage.class));
            app.register(PageInvalidations.class);
            app.refresh();
            assertThat(app.isActive()).isTrue();
        }
    }
}
