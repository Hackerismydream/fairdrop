package com.fairdrop.announcement.application;

import static org.assertj.core.api.Assertions.*;

import com.fairdrop.ai.application.*;
import com.fairdrop.ai.domain.LlmStatus;
import com.fairdrop.announcement.domain.RuleConfig;
import com.fairdrop.announcement.domain.VerdictPolicy.Verdict;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;

class GatewayFailureTest {
    @ParameterizedTest
    @CsvSource({"11-01T12:00,UNDETERMINED", "2026-11-01T12:00,CONSISTENT"})
    void openingMatchesEarlierCandidateOnlyWithExplicitYear(String value, Verdict expected)
            throws Exception {
        var json = new ObjectMapper();
        String opening = (value.startsWith("2026") ? "2026年" : "") + "11月1日12点";
        var output =
                json.readTree(
                        """
{"registrationOpensAt":{"value":"%s","quote":"%s"},
 "registrationClosesAt":{"value":"2027-11-02T12:00","quote":"2027年11月2日12点"},
 "skus":[{"name":{"value":"甲","quote":"甲"}}]}
"""
                                .formatted(value, opening));
        var service =
                new AnnouncementEvalService(
                        r -> new LlmResult(LlmStatus.OK, output, 1, "v1", 1, 1, 0L, null, false),
                        json,
                        new AnnouncementProperties(
                                true,
                                null,
                                Set.of("registrationOpensAt", "registrationClosesAt", "skuName")));
        var open = OffsetDateTime.parse("2026-11-01T12:00:00+08:00");
        var close = open.plusYears(1).plusDays(1);
        var config =
                new RuleConfig(
                        open,
                        close,
                        close.plusDays(1),
                        30,
                        List.of(new RuleConfig.Sku("甲", 1, null)));
        var result =
                service.evaluate(
                        config,
                        "时间",
                        opening + "起，2027年11月2日12点止，甲。",
                        LocalDate.of(2026, 12, 1),
                        "ANN:1",
                        "1",
                        null);
        assertThat(result.comparison().verdict()).isEqualTo(expected);
        if (expected == Verdict.UNDETERMINED)
            assertThat(result.comparison().reasonCode()).isEqualTo("MODEL_OUTPUT_INVALID");
    }

    @ParameterizedTest
    @CsvSource({
        "DISABLED,MODEL_DISABLED",
        "TIMEOUT,MODEL_TIMEOUT",
        "ERROR,MODEL_ERROR",
        "ABANDONED,MODEL_ERROR",
        "CONCURRENCY_LIMITED,MODEL_BUSY",
        "CIRCUIT_OPEN,MODEL_CIRCUIT_OPEN",
        "BUDGET_EXCEEDED,MODEL_BUDGET_EXCEEDED",
        "PARSE_FAILED,MODEL_OUTPUT_INVALID"
    })
    void declinesPublicationWhenExtractionFails(LlmStatus status, String reason) {
        var service =
                new AnnouncementEvalService(
                        r -> new LlmResult(status, null, 1, "v1", 0, 1, 0L, null, false),
                        new ObjectMapper(),
                        null);
        var result = service.evaluate(null, "标题", "正文", LocalDate.now(), "ANN:1", "1", null);
        assertThat(result.comparison().verdict()).isEqualTo(Verdict.UNDETERMINED);
        assertThat(result.comparison().reasonCode()).isEqualTo(reason);
    }
}
