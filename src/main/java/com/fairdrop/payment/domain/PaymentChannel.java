package com.fairdrop.payment.domain;

import java.time.Instant;
import java.util.Optional;

public interface PaymentChannel {
    record Receipt(String paymentNo, String channelTxnId, int amountCents, Instant paidAt) {}

    void create(String paymentNo, long dropId, long userId, int amountCents, Instant expireAt);

    Optional<Receipt> query(String paymentNo);

    boolean refund(Refund refund);
}
