package com.fairdrop.announcement.interfaces;

import com.fairdrop.ai.domain.LlmStatus;
import com.fairdrop.announcement.application.AnnouncementEvalService;
import com.fairdrop.announcement.domain.*;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;

@Profile("bench")
@RestController
class BenchAnnouncementEvalController {
    private final AnnouncementEvalService service;

    BenchAnnouncementEvalController(AnnouncementEvalService service) {
        this.service = service;
    }

    record Request(
            @NotBlank @Pattern(regexp = "[a-zA-Z0-9_-]{1,64}") String runId,
            @NotBlank @Pattern(regexp = "[a-zA-Z0-9_-]{1,48}") String itemId,
            @Min(1) int attempt,
            @NotNull LocalDate today,
            @NotNull RuleConfig config,
            @NotBlank String title,
            @NotBlank String body) {}

    record Call(
            long id,
            LlmStatus status,
            int attempts,
            Integer latencyMs,
            Long costMicroYuan,
            boolean reused) {}

    @JsonInclude(JsonInclude.Include.ALWAYS)
    record Result(
            VerdictPolicy.Verdict verdict,
            String reasonCode,
            List<FieldRule.Field> fields,
            JsonNode extraction,
            Call aiCall) {}

    @PostMapping("/api/admin/bench/ai/announcement-eval")
    Result evaluate(@Valid @RequestBody Request r) {
        var e =
                service.evaluate(
                        r.config(),
                        r.title(),
                        r.body(),
                        r.today(),
                        "EVAL:" + r.runId() + ":" + r.itemId() + ":" + r.attempt(),
                        r.itemId(),
                        r.runId());
        var c = e.call();
        return new Result(
                e.comparison().verdict(),
                e.comparison().reasonCode(),
                e.comparison().fields(),
                c.output(),
                new Call(
                        c.callId(),
                        c.status(),
                        c.attempts(),
                        c.latencyMs(),
                        c.costMicroYuan(),
                        c.reused()));
    }
}
