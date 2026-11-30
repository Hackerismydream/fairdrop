package com.fairdrop.payment.application;

public interface PaymentFaults {
    default void afterCloseUpdate() {}

    default void afterRelayConfirm() {}

    default int extraCopies() {
        return 0;
    }

    default void onExtraCopy() {}
}
