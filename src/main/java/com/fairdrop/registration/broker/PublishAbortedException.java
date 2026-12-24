package com.fairdrop.registration.broker;

import org.springframework.amqp.AmqpException;

/** 写进 socket 之前放弃了这次发送（过了截止时刻，或者连接被 broker 阻塞）。消息没有发出去。 */
public class PublishAbortedException extends AmqpException {

    private final BrokerConfirmPublisher.Outcome outcome;

    public PublishAbortedException(BrokerConfirmPublisher.Outcome outcome) {
        super(outcome.failure());
        this.outcome = outcome;
    }

    BrokerConfirmPublisher.Outcome outcome() {
        return outcome;
    }
}
