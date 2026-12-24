package com.fairdrop.announcement.domain;

import java.util.List;

public record Extraction(
        Value<String> registrationOpensAt,
        Value<String> registrationClosesAt,
        Value<String> drawAt,
        Value<Integer> paymentWindowMinutes,
        Value<Integer> perUserLimit,
        List<Sku> skus) {
    public record Value<T>(T value, String quote) {}

    public record Sku(Value<String> name, Value<Integer> quantity, Value<String> priceYuan) {}
}
