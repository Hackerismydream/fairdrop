package com.fairdrop.payment.domain;

public enum OrderStatus {
    PENDING_PAYMENT,
    PAID,
    CLOSED;

    public static OrderStatus initial(int cents) {
        return cents == 0 ? PAID : PENDING_PAYMENT;
    }

    public enum Transition {
        CREDIT(PENDING_PAYMENT, PAID, Expiry.BEFORE),
        TIMEOUT(PENDING_PAYMENT, CLOSED, Expiry.AT_OR_AFTER),
        FORFEIT(PENDING_PAYMENT, CLOSED, Expiry.ANY);

        public enum Expiry {
            BEFORE,
            AT_OR_AFTER,
            ANY
        }

        public final OrderStatus from, to;
        public final Expiry expiry;

        Transition(OrderStatus from, OrderStatus to, Expiry expiry) {
            this.from = from;
            this.to = to;
            this.expiry = expiry;
        }

        public boolean permits(OrderStatus current, boolean expired) {
            return current == from
                    && switch (expiry) {
                        case BEFORE -> !expired;
                        case AT_OR_AFTER -> expired;
                        case ANY -> true;
                    };
        }
    }
}
