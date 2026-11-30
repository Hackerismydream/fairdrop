package com.fairdrop.announcement.application;

import com.fairdrop.ai.application.*;
import com.fairdrop.ai.domain.LlmFeature;
import com.fairdrop.announcement.domain.*;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.stereotype.Service;

import java.time.*;
import java.util.Map;

@Service
public class AnnouncementEvalService {
    public record Evaluation(
            VerdictPolicy.Result comparison, Extraction extraction, LlmResult call) {}

    private final LlmGateway gateway;
    private final ObjectMapper json;
    private final AnnouncementProperties properties;

    AnnouncementEvalService(
            LlmGateway gateway, ObjectMapper json, AnnouncementProperties properties) {
        this.gateway = gateway;
        this.json = json;
        this.properties = properties;
    }

    public Evaluation evaluate(
            RuleConfig config,
            String title,
            String body,
            LocalDate today,
            String key,
            String refKey,
            String runId) {
        var call =
                gateway.call(
                        new LlmRequest(
                                LlmFeature.ANNOUNCEMENT_CHECK,
                                key,
                                "ANNOUNCEMENT",
                                refKey,
                                "announcement-extract",
                                Map.of("title", title, "body", body, "today", today.toString()),
                                runId));
        String reason =
                switch (call.status()) {
                    case OK -> null;
                    case DISABLED -> "MODEL_DISABLED";
                    case TIMEOUT -> "MODEL_TIMEOUT";
                    case CIRCUIT_OPEN -> "MODEL_CIRCUIT_OPEN";
                    case CONCURRENCY_LIMITED -> "MODEL_BUSY";
                    case BUDGET_EXCEEDED -> "MODEL_BUDGET_EXCEEDED";
                    case PARSE_FAILED -> "MODEL_OUTPUT_INVALID";
                    case ERROR, ABANDONED, IN_FLIGHT, PENDING -> "MODEL_ERROR";
                };
        if (reason != null)
            return new Evaluation(VerdictPolicy.Result.undetermined(reason), null, call);
        try {
            var extraction = json.treeToValue(call.output(), Extraction.class);
            return new Evaluation(
                    VerdictPolicy.check(
                            extraction, config, body, today, properties.requiredFields()),
                    extraction,
                    call);
        } catch (JsonProcessingException | DateTimeException invalidValue) {
            return new Evaluation(
                    VerdictPolicy.Result.undetermined("MODEL_OUTPUT_INVALID"), null, call);
        }
    }
}
