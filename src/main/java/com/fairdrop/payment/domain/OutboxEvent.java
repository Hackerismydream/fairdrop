package com.fairdrop.payment.domain;

public record OutboxEvent(long id, long dropId, String payload) {}
