package com.fairdrop.announcement.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.fairdrop.announcement.domain.*;
import com.fairdrop.draw.DropConfigSnapshot;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;

class LegacyPriceTest {
    @Test
    void publishedV1SnapshotHasNoConfiguredPrice() throws Exception {
        var doc =
                new ObjectMapper()
                        .readTree(Path.of("src/test/resources/draw/late-v1/draw.json").toFile());
        var config =
                new RuleConfigTranslator()
                        .from(DropConfigSnapshot.parse(doc.required("configSnapshot").asText()));
        var sku =
                new Extraction.Sku(
                        new Extraction.Value<>("甲", "甲"),
                        null,
                        new Extraction.Value<>("19.99", "19.99元"));
        var fields = new Extraction(null, null, null, null, null, List.of(sku));
        var result =
                VerdictPolicy.check(
                        fields, config, "甲售价19.99元", LocalDate.of(1970, 1, 1), Set.of("skuName"));
        assertThat(result.verdict()).isEqualTo(VerdictPolicy.Verdict.CONSISTENT);
        assertThat(result.fields())
                .filteredOn(f -> f.field().equals("skuPrice"))
                .singleElement()
                .satisfies(f -> assertThat(f.status()).isEqualTo(FieldRule.Status.NOT_CONFIGURED));
    }
}
