package com.fairdrop.payment.infrastructure;

import com.fairdrop.payment.application.PaymentFaults;

import org.springframework.amqp.core.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;

@Configuration
public class BackfillQueueConfig {
    private final String queue;

    public BackfillQueueConfig(
            @Value("${fairdrop.payment.rabbit.queue:fairdrop.backfill}") String queue) {
        this.queue = queue;
    }

    public String queue() {
        return queue;
    }

    public String dlq() {
        return queue.replace("backfill", "backfill.dlq");
    }

    public String exchange() {
        return queue.replace("backfill", "payment");
    }

    @Bean
    Declarables backfillTopology() {
        var exchange = new DirectExchange(exchange());
        var dead = new DirectExchange(dlq());
        var main =
                QueueBuilder.durable(queue)
                        .deadLetterExchange(dlq())
                        .deadLetterRoutingKey("backfill")
                        .build();
        var rejected = QueueBuilder.durable(dlq()).build();
        return new Declarables(
                exchange,
                dead,
                main,
                rejected,
                BindingBuilder.bind(main).to(exchange).with("backfill"),
                BindingBuilder.bind(rejected).to(dead).with("backfill"));
    }

    @Bean
    @Profile("!bench")
    PaymentFaults paymentFaults() {
        return new PaymentFaults() {};
    }
}
