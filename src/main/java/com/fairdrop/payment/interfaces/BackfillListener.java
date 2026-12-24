package com.fairdrop.payment.interfaces;

import com.fairdrop.payment.application.BackfillService;
import com.fairdrop.payment.domain.BackfillEvent;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.stereotype.Component;

@Component
public class BackfillListener {
    private final BackfillService backfill;
    private final ObjectMapper json;

    BackfillListener(BackfillService backfill, ObjectMapper json) {
        this.backfill = backfill;
        this.json = json;
    }

    @RabbitListener(
            queues = "${fairdrop.payment.rabbit.queue:fairdrop.backfill}",
            concurrency = "${fairdrop.payment.listener.concurrency:1}",
            autoStartup = "${fairdrop.payment.listener.enabled:true}")
    public void receive(Message msg) {
        try {
            var event = json.readValue(msg.getBody(), BackfillEvent.class);
            for (int retry = 0; ; retry++) {
                try {
                    backfill.handle(event);
                    return;
                } catch (DuplicateKeyException e) {
                    // 已回滚游标推进，再按提交后的名额轮次判断能否确认。
                    if (backfill.handled(event)) return;
                    throw e;
                } catch (TransientDataAccessException e) {
                    if (retry == 3) throw e;
                    Thread.sleep(200L << retry);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AmqpRejectAndDontRequeueException("递补中断", e);
        } catch (Exception e) {
            throw new AmqpRejectAndDontRequeueException("递补进入死信队列", e);
        }
    }
}
