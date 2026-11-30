package com.fairdrop.moderation.domain;

import java.time.*;
import java.util.*;

public final class SensitiveWindowPolicy {
    public record Window(Duration before, Duration after) {}

    public record Period(long dropId, String kind, LocalDateTime from, LocalDateTime to) {}

    public static Optional<Period> match(
            long dropId, String kind, LocalDateTime time, Window window, LocalDateTime now) {
        var start = time.minus(window.before());
        var end = time.plus(window.after());
        return !now.isBefore(start) && !now.isAfter(end)
                ? Optional.of(new Period(dropId, kind, start, end))
                : Optional.empty();
    }
}
