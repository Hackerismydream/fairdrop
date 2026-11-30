package com.fairdrop.moderation.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.fairdrop.moderation.application.ModerationProperties;
import com.rabbitmq.client.Channel;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.core.ChannelCallback;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.ObjectProvider;

class RabbitPostPublisherTest {
    @Test
    void expiredBatchDoesNotPublishOnAcquiredChannel() {
        var template = mock(RabbitTemplate.class);
        var channel = mock(Channel.class);
        when(template.execute(any())).thenAnswer(call ->
                call.<ChannelCallback<Boolean>>getArgument(0).doInRabbit(channel));
        var publisher = new RabbitPostPublisher(template, mock(ModerationProperties.class),
                mock(ObjectProvider.class));
        assertThat(publisher.send(1L, 1, System.nanoTime() - 1).join()).isFalse();
        verify(template).execute(any());
        verifyNoMoreInteractions(template);
        verifyNoInteractions(channel);
    }
}
