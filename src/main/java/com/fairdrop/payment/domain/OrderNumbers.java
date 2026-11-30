package com.fairdrop.payment.domain;

import java.security.SecureRandom;

public final class OrderNumbers {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String ALPHABET = "abcdefghijklmnopqrstuvwxyz234567";

    private OrderNumbers() {}

    public static String generate(String prefix, int length) {
        StringBuilder result = new StringBuilder(prefix);
        for (int i = 0; i < length; i++) result.append(ALPHABET.charAt(RANDOM.nextInt(32)));
        return result.toString();
    }

    public static String order() {
        return generate("FD", 16);
    }
}
