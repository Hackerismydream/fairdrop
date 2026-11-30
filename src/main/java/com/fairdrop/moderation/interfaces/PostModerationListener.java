package com.fairdrop.moderation.interfaces;

import com.fairdrop.moderation.application.*;
import com.fairdrop.moderation.domain.RateGate;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.Channel;

import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.listener.api.ChannelAwareMessageListener;
import org.springframework.dao.*;
import org.springframework.stereotype.Component;
import org.springframework.transaction.CannotCreateTransactionException;

import java.io.IOException;

@Component
public class PostModerationListener implements ChannelAwareMessageListener {
    private final ObjectMapper json;
    private final RateGate gate;
    private final ModerationService service;
    private final ModerationProperties config;

    public PostModerationListener(
            ObjectMapper json,
            RateGate gate,
            ModerationService service,
            ModerationProperties config) {
        this.json = json;
        this.gate = gate;
        this.service = service;
        this.config = config;
    }

    public void onMessage(Message message, Channel channel) throws IOException {
        long tag = message.getMessageProperties().getDeliveryTag();
        long id;
        try {
            var tree = json.readTree(message.getBody());
            var value = tree == null ? null : tree.path("postId");
            if (value == null
                    || !value.isIntegralNumber()
                    || !value.canConvertToLong()
                    || value.longValue() <= 0) throw new IllegalArgumentException();
            id = value.longValue();
        } catch (IOException | IllegalArgumentException bad) {
            LoggerFactory.getLogger(getClass()).warn("审核消息格式错误");
            channel.basicNack(tag, false, false);
            return;
        }
        long wait = config.consumer().dbRetryBackoff().toMillis();
        try {
            gate.awaitPermit();
            while (channel.isOpen()) {
                try {
                    service.moderate(id);
                    channel.basicAck(tag, false);
                    return;
                } catch (RuntimeException failure) {
                    if (!databaseUnavailable(failure)) {
                        LoggerFactory.getLogger(getClass())
                                .error("帖子 {} 审核失败：{}", id, failure.getClass().getSimpleName());
                        channel.basicNack(tag, false, false);
                        return;
                    }
                    Thread.sleep(wait);
                    wait = Math.min(config.consumer().dbRetryMaxBackoff().toMillis(), wait * 2);
                }
            }
        } catch (InterruptedException closing) {
            Thread.currentThread().interrupt();
        }
    }

    private static boolean databaseUnavailable(Throwable error) {
        for (Throwable e = error; e != null; e = e.getCause()) {
            if (e instanceof CannotCreateTransactionException
                    || e instanceof TransientDataAccessException
                    || e instanceof DataAccessResourceFailureException
                    || e instanceof java.sql.SQLTransientException) return true;
            if (e instanceof java.sql.SQLException s
                    && (s.getErrorCode() == 1290
                            || s.getErrorCode() == 1836
                            || (s.getSQLState() != null && s.getSQLState().startsWith("08"))))
                return true;
        }
        return false;
    }
}
