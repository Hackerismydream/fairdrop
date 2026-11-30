package com.fairdrop.payment;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fairdrop.draw.DrawRunner;
import com.fairdrop.payment.application.OutboxRelayService;
import com.fairdrop.payment.interfaces.PaymentSchedules;
import com.fairdrop.support.IntegrationTestBase;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

@DirtiesContext
@TestPropertySource(
        properties = {
            "fairdrop.draw.scheduled=true",
            "fairdrop.payment.schedules.enabled=true",
            "fairdrop.payment.relay-interval=25ms"
        })
class PaymentSchedulingTest extends IntegrationTestBase {
    @Autowired ApplicationContext context;
    @Autowired PaymentSchedules schedules;
    @MockitoSpyBean OutboxRelayService relay;
    @MockitoSpyBean DrawRunner draw;

    @Test
    void oneActiveRelayUsesPrivatePoolAndDrawUsesBootScheduler() throws Exception {
        assertThat(context.getBeanNamesForType(TaskScheduler.class))
                .containsExactly("taskScheduler");
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var thread = new AtomicReference<String>();
        var drawThread = new CompletableFuture<String>();
        var rounds = new AtomicInteger();
        doAnswer(
                        call -> {
                            drawThread.complete(Thread.currentThread().getName());
                            return null;
                        })
                .when(draw)
                .tick();
        doAnswer(
                        call -> {
                            rounds.incrementAndGet();
                            thread.set(Thread.currentThread().getName());
                            entered.countDown();
                            if (!release.await(10, TimeUnit.SECONDS))
                                throw new AssertionError("没有放开转发");
                            return null;
                        })
                .when(relay)
                .relayOnce();
        try {
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            for (int i = 0; i < 8; i++) schedules.relay();
            assertThat(drawThread.get(5, TimeUnit.SECONDS)).startsWith("scheduling-");
            assertThat(thread.get()).startsWith("payment-");
            assertThat(rounds.get()).isOne();
        } finally {
            release.countDown();
        }
    }
}
