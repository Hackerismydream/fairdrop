package com.fairdrop.payment.domain;

public record Payment(
        long id,
        String paymentNo,
        long orderId,
        int amountCents,
        String channelTxnId,
        String status,
        java.time.LocalDateTime notifiedAt) {
    public enum NoticeSource {
        HTTP,
        QUERY
    }
}
