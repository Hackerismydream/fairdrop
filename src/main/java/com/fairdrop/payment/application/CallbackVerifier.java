package com.fairdrop.payment.application;

public interface CallbackVerifier {
    boolean verifies(byte[] body, String signature);
}
