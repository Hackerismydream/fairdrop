package com.fairdrop.announcement;

import static org.assertj.core.api.Assertions.assertThat;

import com.fairdrop.announcement.domain.*;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

class AnnouncementCorpusTest {
    @ParameterizedTest
    @ValueSource(strings = {"dev", "frozen"})
    void oracleEvidenceReproducesEveryLabelAndInjectedDiscrepancy(String split) throws Exception {
        var mapper = new ObjectMapper().findAndRegisterModules();
        var required = Set.of("registrationOpensAt", "registrationClosesAt", "skuName");
        for (var line : Files.readAllLines(Path.of("bench/ai/announcements/" + split + ".jsonl"))) {
            var item = mapper.readTree(line);
            var id = item.path("id").asText();
            var actual =
                    VerdictPolicy.check(
                            mapper.treeToValue(item.get("truth"), Extraction.class),
                            mapper.treeToValue(item.get("config"), RuleConfig.class),
                            item.at("/announcement/body").asText(),
                            LocalDate.parse(item.path("today").asText()),
                            required);
            assertThat(actual.verdict().name()).as(id).isEqualTo(item.path("label").asText());
            var mismatches =
                    actual.fields().stream()
                            .filter(
                                    f ->
                                            f.status() == FieldRule.Status.MISMATCH
                                                    || f.status() == FieldRule.Status.UNKNOWN_SKU)
                            .map(FieldRule.Field::field)
                            .collect(Collectors.toList());
            var expected = new ArrayList<String>();
            item.get("injected").forEach(f -> expected.add(f.path("field").asText()));
            assertThat(mismatches).as(id).containsExactlyInAnyOrderElementsOf(expected);
            assertThat(actual.fields())
                    .as(id)
                    .noneMatch(f -> f.status() == FieldRule.Status.UNVERIFIED);
        }
    }
}
