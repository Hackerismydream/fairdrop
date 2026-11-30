package com.fairdrop.payment.application;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

@ConfigurationProperties("fairdrop.payment")
public record PaymentProperties(
        @DefaultValue("72h") Duration backfillWindow,
        @DefaultValue("10s") Duration lostGrace,
        @DefaultValue("500") int closeBatch,
        @DefaultValue("200") int queryBatch) {}
