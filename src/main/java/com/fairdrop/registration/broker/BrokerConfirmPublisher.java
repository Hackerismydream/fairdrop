package com.fairdrop.registration.broker;

import com.fairdrop.registration.RegistrationMessage;
import com.fairdrop.registration.RegistrationProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.BlockedListener;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.ReturnedMessage;
import org.springframework.amqp.rabbit.connection.Connection;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.connection.ConnectionListener;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 发登记消息并异步等 broker 确认。请求线程只把发送交给一个有界线程池，既不等确认，也不等发送。
 *
 * <p>「确认成功」要同时满足三条：
 * <ol>
 *   <li>在截止时刻之前收到确认。截止时刻 = register.lua 返回那一刻 + confirm-timeout，由调用方算好传进来；
 *       用本机单调时钟（System.nanoTime）计，不和 Redis 时钟混用。在池里排队、建连、握手的时间都算在里面，
 *       之后才回来的确认不再改结果；</li>
 *   <li>确认是 ack，不是 nack；</li>
 *   <li>消息没有被退回。mandatory 消息路由不到任何队列时，broker 先退回（basic.return）再回 ack，
 *       只看 ack 会把「根本没进队列」当成成功。Spring AMQP 保证退回信息在 future 完成之前写进 CorrelationData。</li>
 * </ol>
 * 持久消息进持久队列时，broker 写盘之后才回 ack（为了少做 fsync，是攒一批一起写，负载高时确认要几百毫秒）。
 *
 * <p>为什么发送也不能放在请求线程上：CachingConnectionFactory 是在一把锁里新建连接的。连接断了、新连接又建不起来
 * （丢包、握手不回）时，并发的请求在这把锁上排队，每个都要耗完自己的建连或握手超时（amqp-client 默认握手 10 秒），
 * Tomcat 的线程会被一起占住，不碰 MQ 的接口也跟着卡。挪到线程池之后，卡住的只是池里的线程；池和队列都满了直接 202。
 *
 * <p>还没写进 socket 的消息，过了截止时刻就不发了（见 {@link GuardedCorrelationData}）。截止时刻不晚于
 * 「登记截止 + confirm-timeout」，开抽前检查的静置期比它长，所以静置期过后，这个应用不会再往队列里送新的登记。
 * 已经写进 socket 缓冲区的帧收不回来：broker 阻塞连接、网络卡住时，它们可能在恢复之后才进队列。
 *
 * <p>broker 到了内存或磁盘水位、阻塞发消息的连接时（connection.blocked），直接 202，不再往这条连接里写。
 */
@Component
public class BrokerConfirmPublisher implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(BrokerConfirmPublisher.class);

    private final RabbitTemplate rabbitTemplate;
    private final ObjectMapper objectMapper;
    private final RegistrationProperties.Rabbit topology;
    private final long confirmTimeoutNanos;
    private final ThreadPoolExecutor sender;
    private final LongSupplier nanoTime;
    private final Outcome timeout;

    /** broker 阻塞发消息的连接时记下原因；没有阻塞时是 null。连接关闭或重建时清掉，免得漏掉一次解除通知就一直 202。 */
    private volatile String blockedReason;

    @Autowired
    public BrokerConfirmPublisher(RabbitTemplate rabbitTemplate, ObjectMapper objectMapper,
                                  RegistrationProperties properties) {
        this(rabbitTemplate, objectMapper, properties, System::nanoTime);
    }

    BrokerConfirmPublisher(RabbitTemplate rabbitTemplate, ObjectMapper objectMapper,
                           RegistrationProperties properties, LongSupplier nanoTime) {
        this.nanoTime = nanoTime;
        this.rabbitTemplate = rabbitTemplate;
        this.objectMapper = objectMapper;
        this.topology = properties.rabbit();
        this.confirmTimeoutNanos = properties.confirmTimeout().toNanos();
        this.timeout = new Outcome(Status.TIMED_OUT, "受理后 " + properties.confirmTimeout().toMillis() + "ms 内没等到确认");
        RegistrationProperties.Publisher pool = properties.publisher();
        this.sender = new ThreadPoolExecutor(pool.threads(), pool.threads(), 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(pool.queueCapacity()), daemonThreads("registration-publish-"),
                new ThreadPoolExecutor.AbortPolicy());
        watchBlocked(publisherConnectionFactory(rabbitTemplate));
    }

    public enum Status { CONFIRMED, FAILED, TIMED_OUT }

    /** @param failure 没确认时的原因，给日志看 */
    public record Outcome(Status status, String failure) {
        static final Outcome CONFIRMED = new Outcome(Status.CONFIRMED, null);

        public boolean confirmed() {
            return status == Status.CONFIRMED;
        }

        static Outcome failed(String failure) {
            return new Outcome(Status.FAILED, failure);
        }
    }

    /** broker 是否正阻塞着发消息的连接。 */
    public boolean isBlocked() {
        return blockedReason != null;
    }

    /**
     * 永远不会异常完成，并且最晚在 deadlineNanos 完成：发不出去、nack、被退回、到点没确认，都是 confirmed=false。
     *
     * @param deadlineNanos 截止时刻，System.nanoTime() 的读数
     */
    public CompletableFuture<Outcome> publish(RegistrationMessage registration, long deadlineNanos) {
        SendTiming timing = new SendTiming(deadlineNanos - confirmTimeoutNanos);
        CompletableFuture<Outcome> result = new CompletableFuture<>();
        result.thenAccept(outcome -> {
            if (outcome.status() == Status.TIMED_OUT) {
                timing.logTimeout(registration, deadlineNanos);
            }
        });
        long remaining = deadlineNanos - nanoTime.getAsLong();
        if (remaining <= 0) {
            result.complete(timeout);
            return result;
        }
        String blocked = blockedReason;
        if (blocked != null) {
            result.complete(blockedOutcome(blocked));
            return result;
        }
        result.completeOnTimeout(timeout, remaining, TimeUnit.NANOSECONDS);
        try {
            sender.execute(() -> send(registration, deadlineNanos, result, timing));
        } catch (RejectedExecutionException e) {
            result.complete(Outcome.failed("发送线程池和队列都满了，没有发"));
        }
        return result;
    }

    private void send(RegistrationMessage registration, long deadlineNanos, CompletableFuture<Outcome> result,
                      SendTiming timing) {
        timing.started = nanoTime.getAsLong();
        if (result.isDone()) {
            // 在池里排到了截止时刻，用户已经拿到 202：不发了
            return;
        }
        GuardedCorrelationData correlation = new GuardedCorrelationData(registration.messageId(),
                () -> {
                    timing.channel = nanoTime.getAsLong();
                    if (timing.channel - deadlineNanos >= 0) {
                        throw new PublishAbortedException(timeout);
                    }
                    String blocked = blockedReason;
                    if (blocked != null) {
                        throw new PublishAbortedException(blockedOutcome(blocked));
                    }
                });
        try {
            Message message = toAmqp(registration);
            rabbitTemplate.execute(channel -> {
                // 在通道回收前取时间。doSend 在当前非事务通道上以 basicPublish 返回为发送终点。
                rabbitTemplate.doSend(channel, topology.exchange(), topology.routingKey(), message,
                        rabbitTemplate.isMandatoryFor(message), correlation);
                timing.published = nanoTime.getAsLong();
                return null;
            });
        } catch (PublishAbortedException e) {
            // 用户多半已经因为超时拿到了 202，这里记一下这条消息最后没有发，排查「202 之后有没有落库」时用
            log.info("登记消息放弃发送：dropId={} userId={} 原因={}", registration.dropId(), registration.userId(),
                    e.getMessage());
            result.complete(e.outcome());
            return;
        } catch (AmqpException e) {
            result.complete(Outcome.failed("发送失败: " + e.getClass().getSimpleName()));
            return;
        } catch (RuntimeException e) {
            log.error("登记消息发送出现意外错误", e);
            result.complete(Outcome.failed("发送出错: " + e.getClass().getSimpleName()));
            return;
        }
        correlation.getFuture().whenComplete((confirm, error) -> result.complete(toOutcome(correlation, confirm, error)));
    }

    /** 发送线程写边界，超时回调只读取截止时刻之前完成的阶段。 */
    private static final class SendTiming {
        private final long accepted;
        private volatile long started;
        private volatile long channel;
        private volatile long published;

        SendTiming(long accepted) {
            this.accepted = accepted;
        }

        void logTimeout(RegistrationMessage message, long deadline) {
            long sentAt = beforeDeadline(published, deadline);
            long channelAt = beforeDeadline(channel, deadline);
            long startedAt = beforeDeadline(started, deadline);
            String stage = "confirm";
            if (startedAt == 0) {
                stage = "queue";
            } else if (channelAt == 0) {
                stage = "channel";
            } else if (sentAt == 0) {
                stage = "publish";
            }
            log.info("登记确认超时 dropId={} userId={} messageId={} queueWaitMs={} channelMs={} publishMs={} confirmWaitMs={} stage={}",
                    message.dropId(), message.userId(), message.messageId(),
                    elapsed(accepted, startedAt, deadline), elapsed(startedAt, channelAt, deadline),
                    elapsed(channelAt, sentAt, deadline), elapsed(sentAt, deadline, deadline), stage);
        }

        private static long beforeDeadline(long boundary, long deadline) {
            return boundary - deadline < 0 ? boundary : 0;
        }

        private static String elapsed(long start, long end, long deadline) {
            if (start == 0) {
                return "-";
            }
            long until = end == 0 ? deadline : end;
            return Long.toString(TimeUnit.NANOSECONDS.toMillis(until - start));
        }
    }

    private static Outcome blockedOutcome(String reason) {
        return Outcome.failed("broker 阻塞了发消息的连接（" + reason + "），没有发");
    }

    private static Outcome toOutcome(CorrelationData correlation, CorrelationData.Confirm confirm, Throwable error) {
        if (error != null) {
            return Outcome.failed("等确认出错: " + error);
        }
        ReturnedMessage returned = correlation.getReturned();
        if (returned != null) {
            return Outcome.failed("被退回（不可路由）: " + returned.getReplyText());
        }
        if (!confirm.isAck()) {
            return Outcome.failed("broker nack: " + confirm.getReason());
        }
        return Outcome.CONFIRMED;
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

    /** RabbitTemplate 开了 usePublisherConnection 时，发消息走的是单独的那个连接工厂。 */
    private static ConnectionFactory publisherConnectionFactory(RabbitTemplate template) {
        ConnectionFactory main = template.getConnectionFactory();
        ConnectionFactory publisher = main.getPublisherConnectionFactory();
        return template.isUsePublisherConnection() && publisher != null ? publisher : main;
    }

    /** 每条新建的发消息连接都挂上 BlockedListener。已经有连接时，addConnectionListener 会立刻对它回调 onCreate。 */
    private void watchBlocked(ConnectionFactory connectionFactory) {
        connectionFactory.addConnectionListener(new ConnectionListener() {
            @Override
            public void onCreate(Connection connection) {
                blockedReason = null;
                connection.addBlockedListener(new BlockedListener() {
                    @Override
                    public void handleBlocked(String reason) {
                        blockedReason = reason == null || reason.isBlank() ? "未说明原因" : reason;
                        log.warn("broker 阻塞了发消息的连接，登记直接返回 202：{}", blockedReason);
                    }

                    @Override
                    public void handleUnblocked() {
                        blockedReason = null;
                        log.info("broker 解除了对发消息连接的阻塞");
                    }
                });
            }

            @Override
            public void onClose(Connection connection) {
                blockedReason = null;
            }
        });
    }

    private static ThreadFactory daemonThreads(String prefix) {
        AtomicInteger seq = new AtomicInteger();
        return r -> {
            Thread t = new Thread(r, prefix + seq.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
    }

    @Override
    public void destroy() throws InterruptedException {
        sender.shutdown();
        if (!sender.awaitTermination(5, TimeUnit.SECONDS)) {
            sender.shutdownNow();
        }
    }
}
