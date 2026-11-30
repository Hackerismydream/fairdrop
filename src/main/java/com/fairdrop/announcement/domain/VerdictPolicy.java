package com.fairdrop.announcement.domain;

import static com.fairdrop.announcement.domain.FieldRule.Status.*;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

public final class VerdictPolicy {
    private static final List<FieldRule> RULES =
            List.of(new TimeFieldRule(), new IntFieldRule(), new SkuRule());

    public enum Verdict {
        CONSISTENT,
        INCONSISTENT,
        UNDETERMINED
    }

    public record Result(Verdict verdict, String reasonCode, List<FieldRule.Field> fields) {
        public static Result undetermined(String reason) {
            return new Result(Verdict.UNDETERMINED, reason, List.of());
        }
    }

    public static Result check(
            Extraction e, RuleConfig config, String body, LocalDate today, Set<String> required) {
        var fields = new ArrayList<FieldRule.Field>();
        String normalized = TextNormalizer.normalize(body);
        for (var rule : RULES) rule.compare(e, config, normalized, today, fields);
        if (fields.stream().anyMatch(f -> f.status() == MISMATCH || f.status() == UNKNOWN_SKU))
            return new Result(Verdict.INCONSISTENT, null, fields);
        if (fields.stream().anyMatch(f -> f.status() == UNVERIFIED))
            return new Result(Verdict.UNDETERMINED, "QUOTE_NOT_FOUND", fields);
        if (required.stream()
                .anyMatch(
                        key ->
                                fields.stream()
                                        .noneMatch(
                                                f -> f.field().equals(key) && f.status() == MATCH)))
            return new Result(Verdict.UNDETERMINED, "REQUIRED_MISSING", fields);
        return new Result(Verdict.CONSISTENT, null, fields);
    }

    private VerdictPolicy() {}
}
