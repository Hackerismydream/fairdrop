package com.fairdrop.payment.domain;

public enum OrderStatus {
    PENDING_PAYMENT,
    PAID,
    CLOSED;

    public static OrderStatus initial(int cents) {
        return cents == 0 ? PAID : PENDING_PAYMENT;
    }

    public boolean canPay(boolean expired) {
        return this == PENDING_PAYMENT && !expired;
    }

    public boolean canClose(boolean expired, boolean forfeit) {
        return this == PENDING_PAYMENT && (expired || forfeit);
    }
}
