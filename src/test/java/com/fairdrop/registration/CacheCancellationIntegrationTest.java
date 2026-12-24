package com.fairdrop.registration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fairdrop.common.BizException;
import com.fairdrop.drop.AdminDropService;
import com.fairdrop.drop.DropForm;
import com.fairdrop.drop.DropQueryService;
import com.fairdrop.drop.DropStatus;
import com.fairdrop.registration.syncdb.SyncDbRegistrationService;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.concurrent.*;

class CacheCancellationIntegrationTest extends RegistrationTestBase {
    @Autowired AdminDropService admin;
    @Autowired DropQueryService pages;
    @Autowired TransactionTemplate tx;
    @Autowired SyncDbRegistrationService sync;

    @Autowired
    @Qualifier("pageSubscription")
    RedisMessageListenerContainer subscription;

    @Test
    void rolledBackPublicationDoesNotWarmEitherCache() {
        var now = java.time.LocalDateTime.now(clock);
        var draft =
                admin.createDraft(
                        new DropForm(
                                "cache rollback",
                                now,
                                now.plusHours(1),
                                now.plusHours(2),
                                5,
                                java.util.List.of(new DropForm.SkuForm("smoke", 1))));
        tx.executeWithoutResult(
                status -> {
                    admin.publish(draft.id());
                    status.setRollbackOnly();
                });
        assertThat(redis.hasKey("drop-page:v1:" + draft.id())).isFalse();
        assertThatThrownBy(() -> pages.viewVisible(draft.id())).isInstanceOf(BizException.class);
    }

    @Test
    void stalePageCannotAdmitRegistrationsDuringCancellationOrAfterListenerReconnect()
            throws Exception {
        var drop = openDrop();
        var users = verifiedUsers(2);
        assertThat(pages.viewVisible(drop.id()).status()).isEqualTo(DropStatus.PUBLISHED);
        subscription.stop();
        var pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch started = new CountDownLatch(2);
            var futures =
                    tx.execute(
                            status -> {
                                // 模拟另一实例正在提交取消。当前实例已断开订阅，仍持有 PUBLISHED 页面。
                                assertThat(dropMapper.cancel(drop.id())).isOne();
                                var broker =
                                        pool.submit(
                                                () -> {
                                                    started.countDown();
                                                    return register(users.get(0), drop).status();
                                                });
                                var database =
                                        pool.submit(
                                                () -> {
                                                    started.countDown();
                                                    try {
                                                        sync.register(
                                                                users.get(1).id(),
                                                                drop.id(),
                                                                drop.skuId());
                                                        return 200;
                                                    } catch (BizException e) {
                                                        return e.status().value();
                                                    }
                                                });
                                try {
                                    assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
                                } catch (InterruptedException e) {
                                    Thread.currentThread().interrupt();
                                    throw new AssertionError(e);
                                }
                                return java.util.List.of(broker, database);
                            });
            for (var f : futures) assertThat(f.get(15, TimeUnit.SECONDS)).isEqualTo(404);
            assertThat(dbCount(drop)).isZero();
        } finally {
            pool.shutdownNow();
            subscription.start();
        }
        assertThat(subscription.isListening()).isTrue();
        assertThatThrownBy(() -> pages.viewVisible(drop.id())).isInstanceOf(BizException.class);
    }
}
