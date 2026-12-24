package com.fairdrop.registration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.mock.env.MockEnvironment;

/** 两个登记 Controller 按 ack-mode 二选一：怎么写这个配置值，都正好有一个注册。 */
class AckModeConditionsTest {

    @Test
    void relaxedSpellings_bindTheSameWayAsTheProperties() {
        assertThat(AckModeConditions.configured(env("SYNC_DB"))).isEqualTo(AckMode.SYNC_DB);
        assertThat(AckModeConditions.configured(env("sync-db"))).isEqualTo(AckMode.SYNC_DB);
        assertThat(AckModeConditions.configured(env("sync_db"))).isEqualTo(AckMode.SYNC_DB);
        assertThat(AckModeConditions.configured(env("REDIS_STREAM"))).isEqualTo(AckMode.REDIS_STREAM);
        assertThat(AckModeConditions.configured(new MockEnvironment())).isEqualTo(AckMode.BROKER_CONFIRM);
    }

    @Test
    void exactlyOneControllerMatches() {
        for (String value : new String[] {"SYNC_DB", "sync-db", "BROKER_CONFIRM", "redis-stream"}) {
            ConditionContext context = mock(ConditionContext.class);
            when(context.getEnvironment()).thenReturn(env(value));
            boolean syncDb = new AckModeConditions.SyncDb().matches(context, null);
            boolean other = new AckModeConditions.NotSyncDb().matches(context, null);
            assertThat(syncDb).as(value).isNotEqualTo(other);
            assertThat(syncDb).as(value).isEqualTo(value.toUpperCase().replace('-', '_').equals("SYNC_DB"));
        }
    }

    private static MockEnvironment env(String ackMode) {
        return new MockEnvironment().withProperty("fairdrop.registration.ack-mode", ackMode);
    }
}
