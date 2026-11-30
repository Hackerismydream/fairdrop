package com.fairdrop.payment.application;

public interface PaymentFaults {
    default void afterCloseUpdate(long dropId) {}

    default void afterRelayConfirm(long dropId) {}

    default int extraCopies() {
        return 0;
    }

    default void onExtraCopy(long dropId) {}
}
