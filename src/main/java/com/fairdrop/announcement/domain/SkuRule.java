package com.fairdrop.announcement.domain;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

final class SkuRule implements FieldRule {
    public void compare(
            Extraction e, RuleConfig config, String body, LocalDate today, List<Field> out) {
        var seen = new HashSet<RuleConfig.Sku>();
        for (var sku : e.skus()) {
            var name = sku.name();
            String announced = name == null ? null : name.value();
            String normalized = announced == null ? "" : TextNormalizer.normalize(announced);
            var matches =
                    config.skus().stream()
                            .filter(
                                    c ->
                                            !normalized.isEmpty()
                                                    && TextNormalizer.normalize(c.name())
                                                            .equals(normalized))
                            .toList();
            RuleConfig.Sku found = matches.size() == 1 ? matches.get(0) : null;
            Status status =
                    found != null
                            ? Status.MATCH
                            : name == null ? Status.MISSING : Status.UNKNOWN_SKU;
            var nameField =
                    Field.compare(
                            "skuName",
                            announced,
                            announced,
                            found == null ? null : found.name(),
                            name,
                            body,
                            status);
            out.add(nameField);
            if (found == null || nameField.status() != Status.MATCH) {
                // An unidentified SKU still carries quotes that must be checked.
                if (sku.quantity() != null)
                    out.add(
                            Field.compare(
                                    "skuQuantity",
                                    announced,
                                    sku.quantity().value().toString(),
                                    null,
                                    sku.quantity(),
                                    body,
                                    Status.NOT_CONFIGURED));
                if (sku.priceYuan() != null)
                    out.add(
                            Field.compare(
                                    "skuPrice",
                                    announced,
                                    new BigDecimal(sku.priceYuan().value())
                                            .setScale(2)
                                            .toPlainString(),
                                    null,
                                    sku.priceYuan(),
                                    body,
                                    Status.NOT_CONFIGURED));
                continue;
            }
            seen.add(found);
            out.add(
                    IntFieldRule.integer(
                            "skuQuantity", found.name(), sku.quantity(), found.quota(), body));
            var price = sku.priceYuan();
            out.add(
                    Field.compare(
                            "skuPrice",
                            found.name(),
                            price == null
                                    ? null
                                    : new BigDecimal(price.value()).setScale(2).toPlainString(),
                            found.priceCents() == null
                                    ? null
                                    : BigDecimal.valueOf(found.priceCents(), 2).toPlainString(),
                            price,
                            body,
                            found.priceCents() == null ? Status.NOT_CONFIGURED : null));
        }
        for (var sku : config.skus()) {
            if (!seen.contains(sku))
                out.add(
                        Field.compare(
                                "skuName",
                                sku.name(),
                                null,
                                sku.name(),
                                null,
                                body,
                                Status.MISSING));
        }
    }
}
