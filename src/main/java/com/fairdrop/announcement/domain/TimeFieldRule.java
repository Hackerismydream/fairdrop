package com.fairdrop.announcement.domain;

import java.time.*;
import java.util.List;

final class TimeFieldRule implements FieldRule {
    public void compare(Extraction e, RuleConfig c, String body, LocalDate today, List<Field> out) {
        out.add(time("registrationOpensAt", e.registrationOpensAt(), c.opensAt(), today, body));
        out.add(time("registrationClosesAt", e.registrationClosesAt(), c.closesAt(), today, body));
        out.add(time("drawAt", e.drawAt(), c.drawAt(), today, body));
    }

    private Field time(
            String name,
            Extraction.Value<String> value,
            OffsetDateTime expected,
            LocalDate today,
            String body) {
        String announced =
                value == null
                        ? null
                        : YearResolver.resolve(value.value(), today).format(YearResolver.MINUTE);
        return Field.compare(
                name,
                null,
                announced,
                expected.withOffsetSameInstant(ZoneOffset.ofHours(8)).format(YearResolver.MINUTE),
                value,
                body,
                null);
    }
}
