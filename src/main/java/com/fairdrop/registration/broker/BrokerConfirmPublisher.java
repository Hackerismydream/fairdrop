package com.fairdrop.registration.broker;

import com.fairdrop.registration.RegistrationMessage;
import com.fairdrop.registration.RegistrationProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.ReturnedMessage;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;

/**
 * 发登记消息并异步等 broker 确认。调用方拿到的是 future，请求线程不阻塞等确认。
 *
 * <p>「确认成功」要同时满足三条：
 * <ol>
 *   <li>在 confirm-timeout 之内收到确认；</li>
 *   <li>确认是 ack，不是 nack；</li>
 *   <li>消息没有被退回。mandatory 消息路由不到任何队列时，broker 先退回（basic.return）再回 ack，
 *       只看 ack 会把「根本没进队列」当成成功。Spring AMQP 保证退回信息在 future 完成之前写进 CorrelationData。</li>
 * </ol>
 * 持久消息进持久队列时，broker 写盘之后才回 ack（为了少做 fsync，是攒一批一起写，负载高时确认要几百毫秒）。
 */
@Component
public class BrokerConfirmPublisher {

    private final RabbitTemplate rabbitTemplate;
    private final ObjectMapper objectMapper;
    private final RegistrationProperties.Rabbit topology;
    private final Duration confirmTimeout;

    public BrokerConfirmPublisher(RabbitTemplate rabbitTemplate, ObjectMapper objectMapper,
                                  RegistrationProperties properties) {
        this.rabbitTemplate = rabbitTemplate;
        this.objectMapper = objectMapper;
        this.topology = properties.rabbit();
        this.confirmTimeout = properties.confirmTimeout();
    }

    /** @param failure 没确认时的原因，给日志看 */
    public record Outcome(boolean confirmed, String failure) {
        static final Outcome CONFIRMED = new Outcome(true, null);

        static Outcome failed(String failure) {
            return new Outcome(false, failure);
        }
    }

    /** 永远不会异常完成：发不出去、nack、被退回、超时，都变成 confirmed=false。 */
    public CompletableFuture<Outcome> publish(RegistrationMessage registration) {
        CorrelationData correlation = new CorrelationData(registration.messageId());
        try {
            // send 本身只是把帧写进 socket；broker 连不上时会在这里抛异常（建连上限见 spring.rabbitmq.connection-timeout）
            rabbitTemplate.send(topology.exchange(), topology.routingKey(), toAmqp(registration), correlation);
        } catch (AmqpException e) {
            return CompletableFuture.completedFuture(Outcome.failed("发送失败: " + e.getClass().getSimpleName()));
        }
        return correlation.getFuture()
                .thenApply(confirm -> {
                    ReturnedMessage returned = correlation.getReturned();
                    if (returned != null) {
                        return Outcome.failed("被退回（不可路由）: " + returned.getReplyText());
                    }
                    if (!confirm.isAck()) {
                        return Outcome.failed("broker nack: " + confirm.getReason());
                    }
                    return Outcome.CONFIRMED;
                })
                // 超时只让派生出来的这个 future 失败，CorrelationData 自己的 future 晚到也不影响
                .orTimeout(confirmTimeout.toMillis(), TimeUnit.MILLISECONDS)
                .exceptionally(e -> Outcome.failed(e instanceof TimeoutException
                        ? "等确认超时（" + confirmTimeout.toMillis() + "ms）"
                        : "等确认出错: " + e));
    }

    private Message toAmqp(RegistrationMessage registration) {
        byte[] body;
        try {
            body = objectMapper.writeValueAsBytes(registration);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("登记消息序列化失败", e);
        }
        return MessageBuilder.withBody(body)
                .setContentType(MessageProperties.CONTENT_TYPE_JSON)
                .setDeliveryMode(MessageDeliveryMode.PERSISTENT)
                .setMessageId(registration.messageId())
                .build();
    }
}
