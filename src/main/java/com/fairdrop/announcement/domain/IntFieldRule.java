package com.fairdrop.announcement.domain;

import java.time.LocalDate;
import java.util.List;

final class IntFieldRule implements FieldRule {
    public void compare(Extraction e, RuleConfig c, String body, LocalDate today, List<Field> out) {
        out.add(
                integer(
                        "paymentWindowMinutes",
                        null,
                        e.paymentWindowMinutes(),
                        c.paymentWindowMinutes(),
                        body));
        out.add(integer("perUserLimit", null, e.perUserLimit(), 1, body));
    }

    static Field integer(
            String name, String sku, Extraction.Value<Integer> value, int expected, String body) {
        return Field.compare(
                name,
                sku,
                value == null ? null : value.value().toString(),
                Integer.toString(expected),
                value,
                body,
                null);
    }
}
