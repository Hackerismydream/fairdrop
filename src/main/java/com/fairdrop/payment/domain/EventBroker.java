package com.fairdrop.payment.domain;

public interface EventBroker {
    void publish(OutboxEvent event);

    int deadLetters();
}
