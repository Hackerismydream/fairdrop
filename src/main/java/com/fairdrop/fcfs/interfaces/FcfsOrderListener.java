package com.fairdrop.fcfs.interfaces;

import com.fairdrop.common.DependencyFailures;
import com.fairdrop.fcfs.application.*;
import com.fairdrop.fcfs.domain.Reservation;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.Channel;

import io.micrometer.core.instrument.MeterRegistry;

import jakarta.annotation.PreDestroy;

import org.slf4j.*;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.*;

@Component
class FcfsOrderListener {
    private final ObjectMapper json;
    private final FcfsOrderWriter writer;
    private final RedisRecovery recovery;
    private final MeterRegistry metrics;
    private final Duration delay, requeue;
    private final RabbitListenerEndpointRegistry registry;
    private final ScheduledExecutorService starter = Executors.newSingleThreadScheduledExecutor();
    private static final Logger log = LoggerFactory.getLogger(FcfsOrderListener.class);

    FcfsOrderListener(
            ObjectMapper json,
            FcfsOrderWriter writer,
            RedisRecovery recovery,
            MeterRegistry metrics,
            RabbitListenerEndpointRegistry registry,
            @Value("${fairdrop.fcfs.listener.start-delay:0s}") Duration delay,
            @Value("${fairdrop.fcfs.listener.redis-requeue-delay:1s}") Duration requeue) {
        this.json = json;
        this.writer = writer;
        this.recovery = recovery;
        this.metrics = metrics;
        this.registry = registry;
        this.delay = delay;
        this.requeue = requeue;
    }

    @Value("${fairdrop.fcfs.listener.enabled:true}")
    private boolean enabled;

    @EventListener(ApplicationReadyEvent.class)
    void start() {
        if (!enabled) return;
        starter.schedule(
                () -> registry.getListenerContainer("fcfs-orders").start(),
                delay.toMillis(),
                TimeUnit.MILLISECONDS);
    }

    @PreDestroy
    void stop() {
        starter.shutdownNow();
    }

    @RabbitListener(
            id = "fcfs-orders",
            queues = "${fairdrop.fcfs.rabbit.queue:fairdrop.fcfs-order}",
            ackMode = "MANUAL",
            autoStartup = "false",
            concurrency = "${fairdrop.fcfs.listener.concurrency:4}")
    public void receive(Message message, Channel channel) throws Exception {
        long tag = message.getMessageProperties().getDeliveryTag();
        try {
            Reservation r = json.readValue(message.getBody(), Reservation.class);
            for (int i = 0; ; i++) {
                try {
                    writer.handle(r);
                    break;
                } catch (RuntimeException e) {
                    boolean redis = recovery.observe(e);
                    boolean transientFailure =
                            redis
                                    || e instanceof TransientDataAccessException
                                    || DependencyFailures.classify(e).isPresent();
                    if (i == 3 || !transientFailure) throw e;
                    Thread.sleep(200L << i);
                }
            }
        } catch (Exception e) {
            if (recovery.observe(e)) {
                if (!Boolean.TRUE.equals(message.getMessageProperties().getRedelivered()))
                    log.warn(
                            "{} {}",
                            DependencyFailures.describe(
                                    DependencyFailures.classify(e).orElseThrow(), e, "fcfs-order"),
                            message.getMessageProperties().getMessageId());
                Thread.sleep(requeue.toMillis());
                channel.basicNack(tag, false, true);
                metrics.counter("fcfs.order.redis_requeued").increment();
                return;
            }
            log.error("抢购消息进入死信队列 {}", message.getMessageProperties().getMessageId(), e);
            channel.basicReject(tag, false);
            return;
        }
        channel.basicAck(tag, false);
    }
}
