package com.fairdrop.payment.domain;

public enum RefundRule {
    PAID_AFTER_CLOSE,
    PAID_AFTER_EXPIRE,
    DUPLICATE_PAYMENT;

    public static RefundRule forUncredited(OrderStatus status) {
        return switch (status) {
            case CLOSED -> PAID_AFTER_CLOSE;
            case PENDING_PAYMENT -> PAID_AFTER_EXPIRE;
            case PAID -> DUPLICATE_PAYMENT;
        };
    }
}
