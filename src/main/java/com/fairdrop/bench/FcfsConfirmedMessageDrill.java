package com.fairdrop.bench;

import com.fairdrop.fcfs.domain.Ledger;
import com.fairdrop.fcfs.domain.OrderMessages;
import com.fairdrop.fcfs.domain.Reservation;
import com.fasterxml.jackson.databind.ObjectMapper;

import jakarta.annotation.PreDestroy;

import org.springframework.amqp.rabbit.listener.AbstractMessageListenerContainer;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

/** 在本轮私有 JVM 中，只安排一个真实投递与库存确认之间的退出点。 */
@Component
@Primary
@Profile("dev & bench")
@ConditionalOnProperty(name = "fairdrop.bench.fcfs-confirm-directory")
class FcfsConfirmedMessageDrill implements OrderMessages {
    private final OrderMessages broker;
    private final ObjectMapper json;
    private final Ledger ledger;
    private final Path directory;
    private final boolean recovering;
    private final AtomicReference<Reservation> selected = new AtomicReference<>();
    private final CountDownLatch shutdown = new CountDownLatch(1);

    FcfsConfirmedMessageDrill(
            @Qualifier("rabbitOrders") OrderMessages broker,
            ObjectMapper json,
            Ledger ledger,
            @Value("${fairdrop.bench.fcfs-confirm-directory}") Path directory,
            @Value("${fairdrop.bench.fcfs-recover-delivery:false}") boolean recovering)
            throws IOException {
        this.broker = broker;
        this.json = json;
        this.ledger = ledger;
        this.directory = directory;
        this.recovering = recovering;
        if (recovering) {
            selected.set(json.readValue(directory.resolve("confirmed.json").toFile(), Confirmed.class).order());
        } else if (Files.exists(directory.resolve("confirmed.json"))) {
            throw new IllegalStateException("本轮已留存消息确认凭据");
        }
    }

    record Confirmed(Reservation order, long confirmedMs) {}
    record Delivery(String messageId, String queue, boolean redelivered, long receivedMs,
                    long releasedMs, boolean compensated) {}

    @Override
    public CompletableFuture<Boolean> publish(Reservation order) {
        // 和客户端的断连不重试组相同。先选中再发消息，避免消费者先认领此单。
        boolean witness = !recovering && order.userId() % 10 == 3 && selected.compareAndSet(null, order);
        var actual = broker.publish(order);
        if (witness && Boolean.TRUE.equals(actual.completeOnTimeout(false, 3, TimeUnit.SECONDS).join())) {
            write("confirmed.json", new Confirmed(order, System.currentTimeMillis()));
            awaitShutdown();
        }
        return actual;
    }

    @EventListener(ApplicationReadyEvent.class)
    void observeDelivery(ApplicationReadyEvent event) {
        var listeners = event.getApplicationContext().getBean(RabbitListenerEndpointRegistry.class);
        var container = (AbstractMessageListenerContainer) listeners.getListenerContainer("fcfs-orders");
        container.addAfterReceivePostProcessors(message -> {
            var order = selected.get();
            var properties = message.getMessageProperties();
            if (order == null || !order.orderNo().equals(properties.getMessageId())) return message;
            if (recovering) {
                long received = System.currentTimeMillis();
                boolean compensated = awaitCompensation(order.orderNo());
                write("delivery.json", new Delivery(properties.getMessageId(), properties.getConsumerQueue(),
                        Boolean.TRUE.equals(properties.getRedelivered()), received, System.currentTimeMillis(), compensated));
            } else {
                // 此批仍正常处理其他消息。只有这次真实 delivery 保持 unacked，随本 JVM 的连接关闭回到原队列。
                awaitShutdown();
            }
            return message;
        });
    }

    private boolean awaitCompensation(String orderNo) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(25);
        do {
            if ("DONE".equals(ledger.compensationStatus(orderNo))) return true;
        } while (System.nanoTime() < deadline && !waitForShutdown(100));
        return false;
    }

    private boolean waitForShutdown(long millis) {
        try {
            return shutdown.await(millis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return true;
        }
    }

    private void awaitShutdown() {
        waitForShutdown(25_000);
    }

    private void write(String name, Object data) {
        try {
            Path tmp = Files.createTempFile(directory, "fcfs-message-", ".tmp");
            json.writeValue(tmp.toFile(), data);
            Files.move(tmp, directory.resolve(name), StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public Integer deadLetters() {
        return broker.deadLetters();
    }

    @PreDestroy
    void stop() {
        shutdown.countDown();
    }
}
