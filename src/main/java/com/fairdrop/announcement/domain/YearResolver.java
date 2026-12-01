package com.fairdrop.announcement.domain;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;

public final class YearResolver {
    static final DateTimeFormatter MINUTE =
            DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm")
                    .withResolverStyle(ResolverStyle.STRICT);

    private YearResolver() {}

    public static LocalDateTime resolve(String raw, LocalDate today) {
        if (raw.length() == 16) return LocalDateTime.parse(raw, MINUTE);
        LocalDate from = today.minusDays(30), to = today.plusDays(335);
        LocalDateTime match = null;
        for (int year = from.getYear(); year <= to.getYear(); year++) {
            LocalDateTime candidate;
            try {
                candidate = LocalDateTime.parse(year + "-" + raw, MINUTE);
            } catch (DateTimeException ignored) {
                // A leap day can be valid in the next candidate year.
                continue;
            }
            if (candidate.toLocalDate().isBefore(from) || candidate.toLocalDate().isAfter(to))
                continue;
            if (match != null) throw new DateTimeException("公告时间有两个候选年份");
            match = candidate;
        }
        if (match != null) return match;
        throw new DateTimeException("公告时间无法补全年份");
    }
}
