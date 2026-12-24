package com.fairdrop.payment.infrastructure.mock;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fairdrop.payment.application.OrderSummary;
import com.fairdrop.payment.interfaces.MockPaymentController;
import com.fairdrop.payment.domain.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

class MockChannelTest {
    @Test
    void retriesSameSignedBodyAfterServerErrorAndRefundsOnlyOnce() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var signature = new MockSignature("");
        var sender =
                new MockCallbackSender(
                        signature,
                        new ObjectMapper().findAndRegisterModules(),
                        "http://127.0.0.1:" + server.getAddress().getPort());
        var delivered = new CountDownLatch(2);
        var calls = new AtomicInteger();
        server.createContext(
                "/api/payments/callbacks/mock",
                exchange -> {
                    byte[] bytes = exchange.getRequestBody().readAllBytes();
                    boolean valid =
                            signature.verifies(
                                    bytes,
                                    exchange.getRequestHeaders().getFirst("X-Mock-Signature"));
                    exchange.sendResponseHeaders(
                            !valid ? 401 : calls.incrementAndGet() == 1 ? 500 : 200, -1);
                    exchange.close();
                    if (valid) delivered.countDown();
                });
        server.start();
        try {
            var clock = mock(OrderRepository.class);
            when(clock.now()).thenAnswer(c -> LocalDateTime.now(OrderSummary.OFFSET));
            var faults = mock(BenchFaults.class);
            when(faults.refundFault(1L)).thenReturn(BenchFaults.RefundFault.AFTER);
            var channel = new MockPaymentChannel(sender, clock, Optional.of(faults));
            channel.create("p", 1, 2, 500, Instant.now().plusSeconds(20));
            String txn = channel.succeed("p", 2, false, 100, 1, null, false);
            assertThat(channel.query("p")).isEqualTo(PaymentChannel.Unpaid.PENDING);
            assertThat(delivered.await(8, TimeUnit.SECONDS)).isTrue();
            assertThat(((PaymentChannel.Receipt) channel.query("p")).channelTxnId()).isEqualTo(txn);
            var r = new Refund(1, "r", "p", txn, 500, 0);
            assertThat(channel.refund(r)).isFalse();
            assertThat(channel.refund(r)).isTrue();
            assertThatThrownBy(() -> channel.refund(new Refund(1, "r", "p", txn, 1, 0)))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> channel.refund(new Refund(1, "r", "p", "wrong", 500, 0)))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> channel.refund(new Refund(2, "other", "unknown", txn, 500, 0)))
                    .isInstanceOf(IllegalArgumentException.class);
            channel.create("p2", 2, 2, 500, Instant.now().plusSeconds(20));
            String otherTxn = channel.succeed("p2", 2, false, 0, 0, null, false);
            org.awaitility.Awaitility.await()
                    .until(() -> channel.query("p2") instanceof PaymentChannel.Receipt);
            assertThatThrownBy(() -> channel.refund(new Refund(2, "r", "p2", otherTxn, 500, 0)))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThat(channel.ledger(2).get("refunds")).isEqualTo(List.of());
            assertThat(channel.ledger(1).get("refunds"))
                    .isEqualTo(
                            List.of(new MockPaymentChannel.RefundEntry("r", "p", txn, 500, 2, 1)));
            assertThat(channel.ledger(1).get("callbackRetries")).isEqualTo(1);
            channel.reset();
            assertThat(channel.query("p")).isEqualTo(PaymentChannel.Unpaid.UNKNOWN);
        } finally {
            server.stop(0);
            sender.stop();
        }
    }

    @Test
    void interleavedFaultsRemainWithTheOriginatingDrop() {
        var faults = new BenchFaults();
        faults.reset(new BenchFaults.Rates(1, 1, 2, 1));
        assertThatThrownBy(() -> faults.afterCloseUpdate(10))
                .isInstanceOf(IllegalStateException.class);
        faults.onExtraCopy(11);
        assertThatThrownBy(() -> faults.afterRelayConfirm(10))
                .isInstanceOf(IllegalStateException.class);
        var refund = faults.refundFault(10);
        var oldDrop = faults.view(10L);
        var currentDrop = faults.view(11L);
        assertThat(oldDrop.get("counts"))
                .isEqualTo(
                        Map.of(
                                "closeAfterUpdate",
                                1L,
                                "relayAfterConfirm",
                                1L,
                                "extraCopies",
                                0L,
                                "refundFailedSkipped",
                                refund == BenchFaults.RefundFault.SKIP ? 1L : 0L,
                                "refundFailedAfterExecute",
                                refund == BenchFaults.RefundFault.AFTER ? 1L : 0L));
        assertThat(currentDrop.get("counts"))
                .isEqualTo(
                        Map.of(
                                "closeAfterUpdate",
                                0L,
                                "relayAfterConfirm",
                                0L,
                                "extraCopies",
                                1L,
                                "refundFailedSkipped",
                                0L,
                                "refundFailedAfterExecute",
                                0L));
    }

    @Test
    void prodHasNoMockPaymentOrBenchApi() {
        new org.springframework.boot.test.context.runner.ApplicationContextRunner()
                .withPropertyValues("spring.profiles.active=prod")
                .withUserConfiguration(
                        MockPaymentChannel.class,
                        MockCashierController.class,
                        MockCallbackSender.class, MockSignature.class,
                        MockPaymentController.class,
                        BenchPaymentController.class)
                .run(
                        c -> {
                            assertThat(c).doesNotHaveBean(MockPaymentChannel.class)
                                    .doesNotHaveBean(MockCallbackSender.class)
                                    .doesNotHaveBean(MockPaymentController.class);
                            assertThat(c)
                                    .doesNotHaveBean(MockCashierController.class)
                                    .doesNotHaveBean(BenchPaymentController.class);
                        });
    }
}
