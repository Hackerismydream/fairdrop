package com.fairdrop.registration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;

import com.fairdrop.user.UserService;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

class RegistrationDependencyFailureIntegrationTest extends LostGateReplyTestBase {
    @MockitoSpyBean UserService users;

    @Test
    void gateTimeoutBeforeExecutionCanBeRetried() {
        TestUser user = verifiedUser();
        TestDrop drop = openDrop();
        doThrow(timeout()).doCallRealMethod().when(registrationGate).tryAccept(any(), anyLong(), anyLong(), any());
        Response first = register(user, drop);
        assertThat(first.status()).isEqualTo(503);
        assertThat(first.text("code")).isEqualTo("SERVICE_BUSY");
        assertThat(first.retryAfter()).isEqualTo("1");
        assertThat(gate.isMarked(drop.id(), user.id())).isFalse();
        assertThat(register(user, drop).status()).isEqualTo(200);
        awaitRow(drop, user);
    }

    @Test
    void lostReplyWithinCooldownNeedsAnotherSubmission() {
        checkLostReply(false, 503, 202, 200);
    }

    @Test
    void lateRedisReplyIsRetriedAfterTheDefaultTestCooldown() {
        checkLostReply(true, 503, 200);
    }

    @Test
    void jdbcPoolFailureAndLockConflictHaveDifferentResponses() {
        TestUser user = verifiedUser();
        TestDrop drop = openDrop();
        doThrow(new CannotGetJdbcConnectionException("pool"))
                .doThrow(new CannotAcquireLockException("lock")).when(users).require(user.id());
        Response pool = register(user, drop);
        assertThat(pool.status()).isEqualTo(503);
        assertThat(pool.retryAfter()).isEqualTo("1");
        assertThat(pool.text("code")).isEqualTo("SERVICE_BUSY");
        Response lock = register(user, drop);
        assertThat(lock.status()).isEqualTo(500);
        assertThat(lock.text("code")).isEqualTo("INTERNAL_ERROR");
    }
}
