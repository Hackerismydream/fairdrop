package com.fairdrop.moderation.infrastructure;

import com.fairdrop.moderation.application.ModerationProperties;
import com.fairdrop.moderation.domain.*;
import com.fairdrop.moderation.interfaces.PostModerationListener;

import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.*;

@Configuration
public class ModerationBrokerConfig {
    @Bean
    Declarables moderationTopology(ModerationProperties config) {
        var r = config.rabbit();
        var exchange = new DirectExchange(r.exchange());
        var dlx = new DirectExchange(r.deadLetterExchange());
        var queue =
                QueueBuilder.durable(r.queue())
                        .deadLetterExchange(r.deadLetterExchange())
                        .deadLetterRoutingKey(r.routingKey())
                        .build();
        var dead = QueueBuilder.durable(r.deadLetterQueue()).build();
        return new Declarables(
                queue,
                dead,
                exchange,
                dlx,
                BindingBuilder.bind(queue).to(exchange).with(r.routingKey()),
                BindingBuilder.bind(dead).to(dlx).with(r.routingKey()));
    }

    @Bean
    SimpleMessageListenerContainer moderationListenerContainer(
            ConnectionFactory factory,
            PostModerationListener listener,
            ModerationProperties config) {
        var container = new SimpleMessageListenerContainer(factory);
        container.setQueueNames(config.rabbit().queue());
        container.setMessageListener(listener);
        container.setAcknowledgeMode(AcknowledgeMode.MANUAL);
        container.setPrefetchCount(1);
        container.setDefaultRequeueRejected(false);
        container.setAutoStartup(false);
        return container;
    }

    @Bean
    ConsumerControl listenerConsumerControl(
            @Qualifier("moderationListenerContainer") SimpleMessageListenerContainer container,
            RateGate gate) {
        return (n, rate) -> {
            if (n == 0) {
                container.stop();
                return;
            }
            gate.setRate(rate);
            container.setConcurrentConsumers(n);
            if (!container.isRunning()) container.start();
        };
    }
}
