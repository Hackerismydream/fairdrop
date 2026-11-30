package com.fairdrop.payment.infrastructure;

import com.fairdrop.payment.domain.*;

import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

@Component
public class RabbitEventBroker implements EventBroker {
    private final RabbitTemplate rabbit;
    private final AmqpAdmin admin;
    private final BackfillQueueConfig queues;

    public RabbitEventBroker(RabbitTemplate rabbit, AmqpAdmin admin, BackfillQueueConfig queues) {
        this.rabbit = rabbit;
        this.admin = admin;
        this.queues = queues;
    }

    public void publish(OutboxEvent event) {
        var correlation = new CorrelationData();
        var msg =
                MessageBuilder.withBody(event.payload().getBytes(StandardCharsets.UTF_8))
                        .setDeliveryMode(MessageDeliveryMode.PERSISTENT)
                        .setContentType(MessageProperties.CONTENT_TYPE_JSON)
                        .setMessageId(Long.toString(event.id()))
                        .build();
        rabbit.send(queues.exchange(), "backfill", msg, correlation);
        try {
            if (!correlation.getFuture().get(5, TimeUnit.SECONDS).isAck()
                    || correlation.getReturned() != null)
                throw new IllegalStateException("递补消息未确认或被退回");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } catch (java.util.concurrent.ExecutionException
                | java.util.concurrent.TimeoutException e) {
            throw new IllegalStateException(e);
        }
    }

    public int deadLetters() {
        var info = admin.getQueueInfo(queues.dlq());
        if (info == null) throw new IllegalStateException("找不到递补死信队列");
        return info.getMessageCount();
    }
}
