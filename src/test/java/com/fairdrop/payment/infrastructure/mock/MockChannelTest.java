package com.fairdrop.payment.infrastructure.mock;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fairdrop.payment.application.OrderSummary;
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
            var channel = new MockPaymentChannel(sender, clock, Optional.empty());
            channel.create("p", 1, 2, 500, Instant.now().plusSeconds(20));
            String txn = channel.succeed("p", 2, false, 100, 1, null, false);
            assertThat(channel.query("p")).isEqualTo(PaymentChannel.Unpaid.PENDING);
            assertThat(delivered.await(8, TimeUnit.SECONDS)).isTrue();
            assertThat(((PaymentChannel.Receipt) channel.query("p")).channelTxnId()).isEqualTo(txn);
            var r = new Refund(1, "r", "p", txn, 500, 0);
            assertThat(channel.refund(r)).isTrue();
            assertThat(channel.refund(r)).isTrue();
            assertThat(channel.ledger(1).get("refunds"))
                    .isEqualTo(List.of(new MockPaymentChannel.RefundEntry("r", "p", 500, 2, 0)));
            assertThat(channel.ledger(1).get("callbackRetries")).isEqualTo(1);
            channel.reset();
            assertThat(channel.query("p")).isEqualTo(PaymentChannel.Unpaid.UNKNOWN);
        } finally {
            server.stop(0);
            sender.stop();
        }
    }

    @Test
    void defaultProfileHasChannelAndNoCashierOrBenchApi() {
        new org.springframework.boot.test.context.runner.ApplicationContextRunner()
                .withBean(OrderRepository.class, () -> mock(OrderRepository.class))
                .withBean(MockCallbackSender.class, () -> mock(MockCallbackSender.class))
                .withUserConfiguration(
                        MockPaymentChannel.class,
                        MockCashierController.class,
                        BenchPaymentController.class)
                .run(
                        c -> {
                            assertThat(c).hasSingleBean(PaymentChannel.class);
                            assertThat(c)
                                    .doesNotHaveBean(MockCashierController.class)
                                    .doesNotHaveBean(BenchPaymentController.class);
                        });
    }
}
