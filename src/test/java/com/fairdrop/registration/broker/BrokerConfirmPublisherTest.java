package com.fairdrop.registration.broker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fairdrop.registration.RegistrationMessage;
import com.fairdrop.registration.RegistrationProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.Channel;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.amqp.rabbit.connection.Connection;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class BrokerConfirmPublisherTest {

    @Test
    void senderReachingTheChannelAfterDeadlineFinishesBeforeTimer(CapturedOutput output) throws Exception {
        Duration timeout = Duration.ofMinutes(1);
        AtomicLong clock = new AtomicLong(TimeUnit.SECONDS.toNanos(1));
        long deadline = clock.get() + timeout.toNanos();
        CountDownLatch acquiring = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        var factory = mock(ConnectionFactory.class);
        var connection = mock(Connection.class);
        var channel = mock(Channel.class);
        when(factory.createConnection()).thenReturn(connection);
        when(connection.createChannel(false)).thenAnswer(invocation -> {
            acquiring.countDown();
            if (!release.await(5, TimeUnit.SECONDS)) {
                throw new AssertionError("通道未放行");
            }
            return channel;
        });
        RabbitTemplate template = new RabbitTemplate(factory);
        new RegistrationBrokerConfig().registrationPublisherConnection().customize(template);
        var properties = mock(RegistrationProperties.class);
        when(properties.confirmTimeout()).thenReturn(timeout);
        when(properties.publisher()).thenReturn(new RegistrationProperties.Publisher(1, 1));
        when(properties.rabbit()).thenReturn(new RegistrationProperties.Rabbit("exchange", "queue", "route", "dlx", "dlq"));
        var publisher = new BrokerConfirmPublisher(template, new ObjectMapper(), properties, clock::get);
        var message = RegistrationMessage.create(7, 9, 11, 123);
        try {
            var result = publisher.publish(message, deadline);
            assertThat(acquiring.await(5, TimeUnit.SECONDS)).isTrue();
            // 发送线程观察到逻辑截止；真实定时器要一分钟才触发。
            clock.set(deadline + 1);
            release.countDown();
            assertThat(result.get(5, TimeUnit.SECONDS).status()).isEqualTo(BrokerConfirmPublisher.Status.TIMED_OUT);
        } finally {
            release.countDown();
            publisher.destroy();
        }
        assertThat(output.getAll().lines().filter(line -> line.contains("登记确认超时"))).singleElement()
                .asString().contains("dropId=7 userId=9 messageId=" + message.messageId())
                .endsWith("queueWaitMs=0 channelMs=60000 publishMs=- confirmWaitMs=- stage=channel");
    }
}
