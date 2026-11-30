package com.fairdrop.payment.domain;

import java.time.Instant;

public interface PaymentChannel {
    sealed interface QueryResult permits Receipt, Unpaid {}

    enum Unpaid implements QueryResult {
        PENDING,
        UNKNOWN
    }

    record Receipt(String paymentNo, String channelTxnId, int amountCents, Instant paidAt)
            implements QueryResult {}

    void create(String paymentNo, long dropId, long userId, int amountCents, Instant expireAt);

    QueryResult query(String paymentNo);

    boolean refund(Refund refund);
}
