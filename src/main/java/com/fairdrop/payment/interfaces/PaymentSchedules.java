package com.fairdrop.payment.interfaces;

import com.fairdrop.payment.application.*;

import jakarta.annotation.PreDestroy;

import org.slf4j.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

@Component
@ConditionalOnProperty(name = "fairdrop.payment.schedules.enabled", matchIfMissing = true)
public class PaymentSchedules {
    private static final Logger log = LoggerFactory.getLogger(PaymentSchedules.class);
    private final ExecutorService pool;
    private final OrderIssuingService issuer;
    private final PaymentRecoveryService recovery;
    private final OutboxRelayService relay;
    private final AtomicBoolean issuing = new AtomicBoolean(),
            closing = new AtomicBoolean(),
            sending = new AtomicBoolean(),
            refunding = new AtomicBoolean(),
            querying = new AtomicBoolean();

    PaymentSchedules(
            OrderIssuingService issuer,
            PaymentRecoveryService recovery,
            OutboxRelayService relay,
            @Value("${fairdrop.payment.schedules.threads:5}") int threads) {
        this.issuer = issuer;
        this.recovery = recovery;
        this.relay = relay;
        var seq = new AtomicInteger();
        this.pool =
                Executors.newFixedThreadPool(
                        threads,
                        r -> {
                            var t = new Thread(r, "payment-" + seq.incrementAndGet());
                            t.setDaemon(true);
                            return t;
                        });
    }

    private void submit(AtomicBoolean running, Runnable task) {
        if (!running.compareAndSet(false, true)) return;
        try {
            pool.execute(
                    () -> {
                        try {
                            task.run();
                        } catch (RuntimeException e) {
                            log.error("支付定时任务失败", e);
                        } finally {
                            running.set(false);
                        }
                    });
        } catch (RejectedExecutionException e) {
            running.set(false);
            log.warn("支付线程池已关闭", e);
        }
    }

    @Scheduled(fixedDelayString = "${fairdrop.payment.issue-interval:2s}")
    public void issue() {
        submit(issuing, issuer::issueOnce);
    }

    @Scheduled(fixedDelayString = "${fairdrop.payment.close-interval:1s}")
    public void close() {
        submit(closing, recovery::closeOnce);
    }

    @Scheduled(fixedDelayString = "${fairdrop.payment.relay-interval:200ms}")
    public void relay() {
        submit(sending, relay::relayOnce);
    }

    @Scheduled(fixedDelayString = "${fairdrop.payment.refund-interval:1s}")
    public void refund() {
        submit(refunding, recovery::refundOnce);
    }

    @Scheduled(fixedDelayString = "${fairdrop.payment.query-interval:10s}")
    public void query() {
        submit(querying, recovery::queryOnce);
    }

    @PreDestroy
    void stop() throws InterruptedException {
        pool.shutdown();
        if (!pool.awaitTermination(10, TimeUnit.SECONDS)) pool.shutdownNow();
    }
}
