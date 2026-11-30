package com.fairdrop.cs.application;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fairdrop.common.BizException;
import com.fairdrop.cs.domain.*;
import com.fairdrop.payment.application.*;
import com.fairdrop.payment.domain.OrderStatus;
import com.fairdrop.support.IntegrationTestBase;

import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDateTime;
import java.util.concurrent.*;

class CsActionIntegrationTest extends IntegrationTestBase {
    static final long USER = 77002;
    static final String ORDER = "FDabcdefghijklmnop";
    @Autowired CsRepository repo;
    @Autowired CsProperties config;
    @Autowired JdbcTemplate db;
    final OrderLookup orders = mock(OrderLookup.class);
    final ForfeitService payment = mock(ForfeitService.class);
    CsActionService actions;
    String card;
    CsSession session;

    private OrderSummary order(OrderStatus status, String reason) {
        return new OrderSummary(
                ORDER,
                1,
                "公开发售",
                1,
                "样品",
                "DRAW",
                1,
                7900,
                status,
                LocalDateTime.now().plusHours(24),
                null,
                null,
                reason,
                null,
                LocalDateTime.now());
    }

    @BeforeEach
    void open() {
        actions = new CsActionService(repo, config, orders, payment);
        String no = CsIds.number("CS");
        repo.create(USER, no, null);
        repo.claim(repo.session(no).orElseThrow().id(), 20);
        session = repo.session(no).orElseThrow();
        when(orders.myOrder(USER, ORDER)).thenReturn(order(OrderStatus.PENDING_PAYMENT, null));
        card = actions.request(session, ORDER).actionNo();
    }

    @AfterEach
    void removeSession() {
        if (session != null) repo.purge(session);
    }

    void stale() {
        db.update(
                "UPDATE fd_cs_action SET updated_at=TIMESTAMPADD(MINUTE,-2,NOW(3)) WHERE"
                    + " action_no=?",
                card);
    }

    @Test
    void activeConfirmationIsSkippedByCompensationAndTheOwnerCanRepeatItsReceipt()
            throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var closed = order(OrderStatus.CLOSED, "FORFEIT");
        when(payment.forfeit(USER, ORDER))
                .thenAnswer(
                        inv -> {
                            entered.countDown();
                            if (!release.await(4, TimeUnit.SECONDS))
                                throw new IllegalStateException("fixture barrier expired");
                            when(orders.myOrder(USER, ORDER)).thenReturn(closed);
                            return closed;
                        });
        var submitted = CompletableFuture.supplyAsync(() -> actions.confirm(USER, card));
        try {
            assertThat(entered.await(4, TimeUnit.SECONDS)).isTrue();
            stale();
            actions.compensate();
            assertThat(repo.action(card).orElseThrow().status()).isEqualTo("CONFIRMING");
            assertThatThrownBy(() -> actions.confirm(USER, card))
                    .isInstanceOfSatisfying(
                            BizException.class,
                            e -> assertThat(e.code()).isEqualTo("CS_ACTION_IN_PROGRESS"));
        } finally {
            release.countDown();
        }
        assertThat(submitted.get(4, TimeUnit.SECONDS).status()).isEqualTo("DONE");
        assertThat(actions.confirm(USER, card).closeReason()).isEqualTo("FORFEIT");
        verify(payment, times(1)).forfeit(USER, ORDER);
    }

    @Test
    void aCompletedPaymentIsReadBackIfTheCardTransitionWasLost() {
        var closed = order(OrderStatus.CLOSED, "TIMEOUT");
        when(payment.forfeit(USER, ORDER))
                .thenAnswer(
                        inv -> {
                            repo.update(card, "CONFIRMING", "DONE", null);
                            when(orders.myOrder(USER, ORDER)).thenReturn(closed);
                            return closed;
                        });
        var receipt = actions.confirm(USER, card);
        assertThat(receipt.closeReason()).isEqualTo("TIMEOUT");
        assertThat(receipt.status()).isEqualTo("DONE");
        db.update("UPDATE fd_cs_action SET status='CONFIRMING' WHERE action_no=?", card);
        stale();
        actions.compensate();
        assertThat(actions.confirm(USER, card).closeReason()).isEqualTo("TIMEOUT");
        verify(payment, times(1)).forfeit(USER, ORDER);
    }

    @Test
    void expiredCancelledPaidAndUnavailableOrdersRetainTheirOwnOutcomes() {
        when(payment.forfeit(USER, ORDER))
                .thenThrow(new CannotGetJdbcConnectionException("fixture unavailable"))
                .thenThrow(BizException.conflict("ORDER_ALREADY_PAID", "已支付"));
        assertThatThrownBy(() -> actions.confirm(USER, card))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(503));
        assertThat(repo.action(card).orElseThrow().status()).isEqualTo("PENDING");
        assertThat(actions.cancel(USER, card).status()).isEqualTo("CANCELLED");
        assertThatThrownBy(() -> actions.confirm(USER, card))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo("CS_ACTION_CANCELLED"));
        card = actions.request(session, ORDER).actionNo();
        db.update(
                "UPDATE fd_cs_action SET expires_at=TIMESTAMPADD(SECOND,-1,NOW(3)) WHERE"
                    + " action_no=?",
                card);
        assertThatThrownBy(() -> actions.confirm(USER, card))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo("CS_ACTION_EXPIRED"));
        card = actions.request(session, ORDER).actionNo();
        assertThatThrownBy(() -> actions.confirm(USER, card))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo("ORDER_ALREADY_PAID"));
        assertThat(repo.action(card).orElseThrow().status()).isEqualTo("FAILED");
        verify(payment, times(2)).forfeit(USER, ORDER);
    }
}
