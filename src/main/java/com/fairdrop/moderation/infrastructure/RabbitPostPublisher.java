package com.fairdrop.moderation.infrastructure;

import com.fairdrop.moderation.application.ModerationProperties;
import com.fairdrop.moderation.domain.PostPublisher;

import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CompletableFuture;

@Component
public class RabbitPostPublisher implements PostPublisher {
    private final RabbitTemplate rabbit;
    private final ModerationProperties config;
    private final int copies;

    public RabbitPostPublisher(
            RabbitTemplate rabbit,
            ModerationProperties config,
            ObjectProvider<BenchExtraCopies> extra) {
        this.rabbit = rabbit;
        this.config = config;
        var bench = extra.getIfAvailable();
        this.copies = bench == null ? 0 : bench.count();
    }

    public CompletableFuture<Boolean> send(long id, int dispatch, long deadlineNanos) {
        var properties = new MessageProperties();
        properties.setMessageId("post:" + id + ":" + dispatch);
        properties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        properties.setContentType("application/json");
        var message =
                new Message(
                        ("{\"postId\":" + id + "}").getBytes(StandardCharsets.UTF_8), properties);
        var futures = new ArrayList<CompletableFuture<Boolean>>();
        for (int i = 0; i <= copies; i++) {
            var confirm = new CorrelationData();
            boolean published = Boolean.TRUE.equals(rabbit.execute(channel -> {
                if (System.nanoTime() - deadlineNanos >= 0) return false;
                rabbit.doSend(channel, config.rabbit().exchange(), config.rabbit().routingKey(),
                        message, rabbit.isMandatoryFor(message), confirm);
                return true;
            }));
            if (!published) return CompletableFuture.completedFuture(false);
            futures.add(
                    confirm.getFuture().thenApply(c -> c.isAck() && confirm.getReturned() == null));
        }
        return CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new))
                .thenApply(v -> futures.stream().allMatch(CompletableFuture::join));
    }
}
