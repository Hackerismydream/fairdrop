package com.fairdrop.payment.application;

import com.fairdrop.common.BizException;
import com.fairdrop.payment.domain.*;

import org.slf4j.*;
import org.springframework.stereotype.Service;

import java.util.*;

@Service
public class OutboxRelayService {
    private final OutboxRepository outbox;
    private final EventBroker broker;
    private final PaymentFaults faults;

    public OutboxRelayService(OutboxRepository outbox, EventBroker broker, PaymentFaults faults) {
        this.outbox = outbox;
        this.broker = broker;
        this.faults = faults;
    }

    private static final Logger log = LoggerFactory.getLogger(OutboxRelayService.class);

    public void relayOnce() {
        for (var event : outbox.pending()) {
            try {
                broker.publish(event);
                int copies = faults.extraCopies();
                for (int i = 0; i < copies; i++) {
                    broker.publish(event);
                    faults.onExtraCopy(event.dropId());
                }
            } catch (RuntimeException e) {
                log.warn("递补转发失败 outbox={}", event.id(), e);
                outbox.retry(event.id());
                continue;
            }
            try {
                faults.afterRelayConfirm(event.dropId());
                outbox.sent(event.id());
            } catch (RuntimeException e) {
                log.warn("确认后尚未标记已发送 outbox={}", event.id(), e);
            }
        }
    }

    public void replay(long id) {
        broker.publish(
                outbox.find(id)
                        .orElseThrow(() -> BizException.notFound("OUTBOX_NOT_FOUND", "消息不存在")));
    }
}
