package com.fairdrop.payment.domain;

public record OutboxEvent(long id, String payload) {}
