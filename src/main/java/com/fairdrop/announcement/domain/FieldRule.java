package com.fairdrop.announcement.domain;

import java.time.LocalDate;
import java.util.List;

public interface FieldRule {
    void compare(
            Extraction extraction,
            RuleConfig config,
            String normalizedBody,
            LocalDate today,
            List<Field> result);

    enum Status {
        MATCH,
        MISMATCH,
        UNKNOWN_SKU,
        MISSING,
        UNVERIFIED,
        NOT_CONFIGURED
    }

    record Field(
            String field,
            String sku,
            String announced,
            String configured,
            Status status,
            String quote) {
        static Field compare(
                String name,
                String sku,
                String announced,
                String configured,
                Extraction.Value<?> evidence,
                String body,
                Status fallback) {
            String quote = evidence == null ? null : evidence.quote();
            if (evidence != null) {
                String needle = TextNormalizer.normalize(quote);
                if (needle.isEmpty() || !body.contains(needle)) {
                    return new Field(name, sku, announced, configured, Status.UNVERIFIED, quote);
                }
            }
            Status status = fallback;
            if (status == null) {
                status =
                        evidence == null
                                ? Status.MISSING
                                : announced.equals(configured) ? Status.MATCH : Status.MISMATCH;
            }
            return new Field(name, sku, announced, configured, status, quote);
        }
    }
}
