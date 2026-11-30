package com.fairdrop.announcement.application;

import static org.assertj.core.api.Assertions.*;

import com.fairdrop.ai.application.*;
import com.fairdrop.ai.domain.LlmStatus;
import com.fairdrop.announcement.domain.VerdictPolicy.Verdict;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.LocalDate;

class GatewayFailureTest {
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
