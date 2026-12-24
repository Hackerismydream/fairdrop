package com.fairdrop.registration;

import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * 按 fairdrop.registration.ack-mode 决定登记接口用哪个 Controller：SYNC_DB 用
 * {@link com.fairdrop.registration.syncdb.SyncDbRegistrationController}，另外两种用 {@link RegistrationController}。
 * 两个 Controller 的路由一样，同一时间只能注册一个。
 *
 * <p>配置值按 Spring Boot 绑定枚举的规则读（SYNC_DB、sync-db、sync_db 都算），和 {@link RegistrationProperties}
 * 读到的是同一个值。不用 @ConditionalOnProperty：它按字符串比较，换一种写法时两个 Controller 可能都注册，或者都不注册。
 */
public final class AckModeConditions {

    private AckModeConditions() {
    }

    static AckMode configured(Environment environment) {
        return Binder.get(environment).bind("fairdrop.registration.ack-mode", AckMode.class)
                .orElse(AckMode.BROKER_CONFIRM);
    }

    /** ack-mode 是 SYNC_DB。 */
    public static class SyncDb implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return configured(context.getEnvironment()) == AckMode.SYNC_DB;
        }
    }

    /** ack-mode 是 BROKER_CONFIRM 或 REDIS_STREAM。 */
    public static class NotSyncDb implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return configured(context.getEnvironment()) != AckMode.SYNC_DB;
        }
    }
}
