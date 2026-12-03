package com.fairdrop.payment.infrastructure.mock;

import com.fairdrop.payment.domain.PaymentChannel;
import com.fasterxml.jackson.databind.ObjectMapper;

import jakarta.annotation.PreDestroy;

import org.springframework.context.annotation.Profile;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.context.WebServerInitializedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

@Profile("dev | test | bench")
@Component
public class MockCallbackSender {
    private final ScheduledThreadPoolExecutor timer =
            new ScheduledThreadPoolExecutor(
                    1,
                    r -> {
                        var t = new Thread(r, "mock-payment-callback");
                        t.setDaemon(true);
                        return t;
                    });
    private final HttpClient client =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final MockSignature signature;
    private final ObjectMapper json;
    private volatile String base;

    MockCallbackSender(
            MockSignature signature,
            ObjectMapper json,
            @Value("${fairdrop.payment.mock.callback-base-url:}") String base) {
        this.signature = signature;
        this.json = json;
        this.base = base;
        timer.setRemoveOnCancelPolicy(true);
    }

    @EventListener
    void port(WebServerInitializedEvent e) {
        if (base.isBlank()) base = "http://127.0.0.1:" + e.getWebServer().getPort();
    }

    void schedule(Runnable task, long delay) {
        timer.schedule(task, Math.max(0, delay), TimeUnit.MILLISECONDS);
    }

    void send(
            PaymentChannel.Receipt receipt,
            BooleanSupplier active,
            Runnable retried,
            Runnable done) {
        try {
            byte[] body = json.writeValueAsBytes(receipt);
            var request =
                    HttpRequest.newBuilder(URI.create(base + "/api/payments/callbacks/mock"))
                            .timeout(Duration.ofSeconds(8))
                            .header("Content-Type", "application/json")
                            .header("X-Mock-Signature", signature.sign(body))
                            .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                            .build();
            attempt(request, 0, active, retried, done);
        } catch (Exception e) {
            done.run();
            throw new IllegalStateException(e);
        }
    }

    private void attempt(
            HttpRequest req, int retry, BooleanSupplier active, Runnable retried, Runnable done) {
        if (!active.getAsBoolean()) return;
        client.sendAsync(req, HttpResponse.BodyHandlers.discarding())
                .whenComplete(
                        (reply, error) -> {
                            if (!active.getAsBoolean()) return;
                            if ((error != null || reply.statusCode() != 200) && retry < 5) {
                                retried.run();
                                schedule(
                                        () -> attempt(req, retry + 1, active, retried, done),
                                        1000L << retry);
                            } else done.run();
                        });
    }

    void clearQueue() {
        timer.getQueue().clear();
    }

    @PreDestroy
    void stop() {
        timer.shutdownNow();
    }
}
