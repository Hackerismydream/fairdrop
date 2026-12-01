package com.fairdrop.fcfs.infrastructure;

import com.fairdrop.fcfs.domain.*;
import com.fasterxml.jackson.databind.ObjectMapper;

import jakarta.annotation.PreDestroy;

import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;

import java.util.concurrent.*;

@Configuration
public class RabbitOrders implements OrderMessages {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(RabbitOrders.class);
    private final ObjectMapper json;
    private final RabbitTemplate rabbit;
    private final AmqpAdmin admin;
    private final String queue, exchange, dlq;
    private final ThreadPoolExecutor pool;

    RabbitOrders(
            ObjectMapper json,
            RabbitTemplate rabbit,
            AmqpAdmin admin,
            @Value("${fairdrop.fcfs.rabbit.queue:fairdrop.fcfs-order}") String queue,
            @Value("${fairdrop.fcfs.publisher.threads:8}") int threads,
            @Value("${fairdrop.fcfs.publisher.queue-capacity:256}") int capacity) {
        this.json = json;
        this.rabbit = rabbit;
        this.admin = admin;
        this.queue = queue;
        String suffix =
                queue.startsWith("fairdrop.fcfs-order")
                        ? queue.substring("fairdrop.fcfs-order".length())
                        : "." + queue;
        exchange = "fairdrop.fcfs" + suffix;
        dlq = "fairdrop.fcfs-order.dlq" + suffix;
        pool =
                new ThreadPoolExecutor(
                        threads,
                        threads,
                        0L,
                        TimeUnit.MILLISECONDS,
                        new ArrayBlockingQueue<>(capacity),
                        r -> new Thread(r, "fcfs-publisher"));
    }

    @Bean
    Declarables fcfsTopology() {
        var main = new DirectExchange(exchange);
        var dead = new DirectExchange(dlq);
        var q =
                QueueBuilder.durable(queue)
                        .deadLetterExchange(dlq)
                        .deadLetterRoutingKey("order")
                        .build();
        var rejected = QueueBuilder.durable(dlq).build();
        return new Declarables(
                main,
                dead,
                q,
                rejected,
                BindingBuilder.bind(q).to(main).with("order"),
                BindingBuilder.bind(rejected).to(dead).with("order"));
    }

    public CompletableFuture<Boolean> publish(Reservation r) {
        var confirmed = new CompletableFuture<Boolean>();
        try {
            pool.execute(
                    () -> {
                        try {
                            var cd = new CorrelationData();
                            var msg =
                                    MessageBuilder.withBody(json.writeValueAsBytes(r))
                                            .setContentType(MessageProperties.CONTENT_TYPE_JSON)
                                            .setMessageId(r.orderNo())
                                            .setDeliveryMode(MessageDeliveryMode.PERSISTENT)
                                            .build();
                            rabbit.send(exchange, "order", msg, cd);
                            cd.getFuture().whenComplete((ack, error) -> {
                                boolean accepted = error == null && ack.isAck();
                                boolean returned = cd.getReturned() != null;
                                if (log.isDebugEnabled()) {
                                    log.debug("FCFS_BROKER_CONFIRM {} {} {} {} {} {} {}",
                                            r.saleId(), r.userId(), r.orderNo(), cd.getId(), queue, accepted, returned);
                                }
                                confirmed.complete(accepted && !returned);
                            });
                        } catch (Exception e) {
                            confirmed.completeExceptionally(e);
                        }
                    });
        } catch (RejectedExecutionException e) {
            confirmed.complete(false);
        }
        return confirmed;
    }

    public Integer deadLetters() {
        try {
            var info = admin.getQueueInfo(dlq);
            return info == null ? null : info.getMessageCount();
        } catch (org.springframework.amqp.AmqpException unavailable) {
            org.slf4j.LoggerFactory.getLogger(RabbitOrders.class)
                    .warn("无法读取死信队列 {}", dlq, unavailable);
            return null;
        }
    }

    @PreDestroy
    void stop() {
        pool.shutdownNow();
    }
}
