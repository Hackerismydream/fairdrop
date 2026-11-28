package com.fairdrop.registration.broker;

import com.fairdrop.registration.RegistrationProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.AcknowledgeMode;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Correlation;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessagePostProcessor;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.boot.autoconfigure.amqp.RabbitTemplateCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * BROKER_CONFIRM 的 RabbitMQ 拓扑和消费者。
 *
 * <pre>
 *   登记接口 ──► fairdrop.registration（direct）──► fairdrop.registration（持久化队列）──► 批量消费者 ──► MySQL
 *                                                        │ 消费端 nack(requeue=false)
 *                                                        ▼
 *                                   fairdrop.registration.dlx ──► fairdrop.registration.dlq
 * </pre>
 *
 * 两个队列都是 classic 持久化队列。单节点开发环境里 quorum 队列的 WAL 会额外占内存；
 * 真要上生产，应该是三节点集群 + quorum 队列，确认要等多数节点落盘才回来。
 */
@Configuration
public class RegistrationBrokerConfig {

    private static final Logger log = LoggerFactory.getLogger(RegistrationBrokerConfig.class);

    /** 交换机、队列、绑定。RabbitAdmin 在第一次建连时自动声明。 */
    @Bean
    public Declarables registrationTopology(RegistrationProperties properties) {
        RegistrationProperties.Rabbit r = properties.rabbit();
        DirectExchange exchange = new DirectExchange(r.exchange(), true, false);
        DirectExchange deadLetterExchange = new DirectExchange(r.deadLetterExchange(), true, false);
        Queue queue = QueueBuilder.durable(r.queue())
                .deadLetterExchange(r.deadLetterExchange())
                .deadLetterRoutingKey(r.routingKey())
                .build();
        Queue deadLetterQueue = QueueBuilder.durable(r.deadLetterQueue()).build();
        return new Declarables(exchange, deadLetterExchange, queue, deadLetterQueue,
                mainBinding(properties),
                BindingBuilder.bind(deadLetterQueue).to(deadLetterExchange).with(r.routingKey()));
    }

    /** 主队列到交换机的绑定。单独提出来，测试里会临时解绑它来制造「不可路由」。 */
    public static Binding mainBinding(RegistrationProperties properties) {
        RegistrationProperties.Rabbit r = properties.rabbit();
        return new Binding(r.queue(), Binding.DestinationType.QUEUE, r.exchange(), r.routingKey(), null);
    }

    /**
     * 发消息走单独的连接。broker 内存或磁盘到水位时会阻塞「发消息的连接」，
     * 和消费者共用一条连接的话，消费者也会被一起卡住，队列就更排不空了。
     *
     * <p>另外加一个发送前处理器：RabbitTemplate 拿到通道之后、写进 socket 之前调用它。
     * 带 {@link GuardedCorrelationData} 的消息在这里最后问一次还发不发，不发就抛 {@link PublishAbortedException}。
     * 处理器在登记待确认（setupConfirm）之前执行，放弃的消息不会留下一条等不到的确认。
     */
    @Bean
    public RabbitTemplateCustomizer registrationPublisherConnection() {
        return template -> {
            template.setUsePublisherConnection(true);
            // 被退回的消息由 BrokerConfirmPublisher 通过 CorrelationData 判成失败，这里只记一行日志
            template.setReturnsCallback(returned -> log.warn("消息被 broker 退回：exchange={} routingKey={} {} {}",
                    returned.getExchange(), returned.getRoutingKey(), returned.getReplyCode(),
                    returned.getReplyText()));
            template.addBeforePublishPostProcessors(new MessagePostProcessor() {
                @Override
                public Message postProcessMessage(Message message) {
                    return message;
                }

                @Override
                public Message postProcessMessage(Message message, Correlation correlation, String exchange,
                                                  String routingKey) {
                    if (correlation instanceof GuardedCorrelationData guarded) {
                        String reason = guarded.abortReason();
                        if (reason != null) {
                            throw new PublishAbortedException(reason);
                        }
                    }
                    return message;
                }
            });
        };
    }

    /**
     * 批量消费者：每批最多 batch-size 条；等下一条超过 receive-timeout，或者凑这一批总共超过 batch-max-wait，
     * 就先把手上的作为一批处理。手动 ack：批量写库返回（已提交）之后才确认。
     */
    @Bean
    public SimpleMessageListenerContainer registrationListenerContainer(ConnectionFactory connectionFactory,
                                                                        RegistrationProperties properties,
                                                                        RegistrationBatchListener listener) {
        RegistrationProperties.Consumer c = properties.consumer();
        SimpleMessageListenerContainer container = new SimpleMessageListenerContainer(connectionFactory);
        container.setQueueNames(properties.rabbit().queue());
        container.setAcknowledgeMode(AcknowledgeMode.MANUAL);
        container.setConsumerBatchEnabled(true);
        container.setBatchSize(c.batchSize());
        // prefetch 不能小于一批的大小，否则永远凑不满一批
        container.setPrefetchCount(c.batchSize());
        container.setReceiveTimeout(c.receiveTimeout().toMillis());
        container.setBatchReceiveTimeout(c.batchMaxWait().toMillis());
        container.setConcurrentConsumers(c.concurrency());
        container.setDefaultRequeueRejected(false);
        container.setMessageListener(listener);
        container.setAutoStartup(c.enabled());
        return container;
    }
}
