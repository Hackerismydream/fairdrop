package com.fairdrop.ai.interfaces;

import com.fairdrop.ai.application.AiCallQueryService;
import com.fairdrop.ai.domain.*;
import com.fairdrop.common.PageResult;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.*;
import java.util.List;
import java.util.Map;

final class AiAdminResponse {
    private AiAdminResponse() {}

    private static final ZoneOffset OFFSET = ZoneOffset.ofHours(8);

    record Breaker(
            CircuitBreaker.State state,
            int windowCalls,
            double failureRate,
            OffsetDateTime openUntil) {}

    record Prompt(String promptId, String version, String sha256) {}

    record Today(LocalDate day, int calls, int callCap, String costYuan, String costCapYuan) {}

    record Feature(
            LlmFeature feature,
            boolean enabled,
            boolean available,
            String unavailableReason,
            String provider,
            String model,
            int maxConcurrency,
            int inFlight,
            Breaker breaker,
            Today today) {}

    record Features(List<Feature> features, List<Prompt> prompts) {}

    record Call(
            long id,
            String callKey,
            LlmFeature feature,
            String refType,
            String refKey,
            String evalRunId,
            String model,
            String promptId,
            String promptVersion,
            LlmStatus status,
            String errorCode,
            int attempts,
            Integer uncachedInputTokens,
            Integer cacheReadTokens,
            Integer cacheWriteTokens,
            Integer outputTokens,
            String costYuan,
            boolean costEstimated,
            Integer latencyMs,
            OffsetDateTime startedAt,
            OffsetDateTime finishedAt) {}

    record Detail(
            @JsonUnwrapped Call call,
            String promptSha256,
            String inputSha256,
            JsonNode outputSummary) {}

    record Latency(Integer p50, Integer p95) {}

    record Tokens(long uncachedInput, long cacheRead, long cacheWrite, long output) {}

    record PromptStats(
            String promptId,
            String promptVersion,
            int calls,
            double okRate,
            Latency latencyMs,
            String costYuan) {}

    record Summary(
            OffsetDateTime from,
            OffsetDateTime to,
            int calls,
            Map<LlmStatus, Long> byStatus,
            double degradedRate,
            Latency latencyMs,
            String costYuan,
            Tokens tokens,
            List<PromptStats> byPromptVersion) {}

    static Features features(AiCallQueryService.Features result) {
        return new Features(
                result.features().stream().map(AiAdminResponse::feature).toList(),
                result.prompts().stream()
                        .map(p -> new Prompt(p.promptId(), p.version(), p.sha256()))
                        .toList());
    }

    private static Feature feature(AiCallQueryService.Feature f) {
        var b = f.breaker();
        var t = f.today();
        return new Feature(
                f.feature(),
                f.enabled(),
                f.available(),
                f.unavailableReason(),
                f.provider(),
                f.model(),
                f.maxConcurrency(),
                f.inFlight(),
                new Breaker(
                        b.state(),
                        b.windowCalls(),
                        b.failureRate(),
                        b.openUntil() == null ? null : b.openUntil().atOffset(OFFSET)),
                new Today(
                        t.day(),
                        t.calls(),
                        t.callCap(),
                        yuan(t.costMicroYuan()),
                        t.costCapYuan().setScale(2, RoundingMode.HALF_UP).toPlainString()));
    }

    static PageResult<Call> page(PageResult<AiCall> rows) {
        return new PageResult<>(
                rows.items().stream().map(AiAdminResponse::call).toList(),
                rows.total(),
                rows.page(),
                rows.size());
    }

    static Detail detail(AiCall row, ObjectMapper json) {
        try {
            return new Detail(
                    call(row),
                    row.promptSha256,
                    row.inputSha256,
                    row.outputSummary == null ? null : json.readTree(row.outputSummary));
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("调用摘要不是合法 JSON");
        }
    }

    private static Call call(AiCall c) {
        return new Call(
                c.id,
                c.callKey,
                c.feature,
                c.refType,
                c.refKey,
                c.evalRunId,
                c.model,
                c.promptId,
                c.promptVersion,
                c.status,
                c.errorCode,
                c.attempts,
                c.uncachedInputTokens,
                c.cacheReadTokens,
                c.cacheWriteTokens,
                c.outputTokens,
                c.costMicroYuan == null ? null : yuan(c.costMicroYuan),
                c.costEstimated,
                c.latencyMs,
                offset(c.startedAt),
                offset(c.finishedAt));
    }

    private static OffsetDateTime offset(LocalDateTime time) {
        return time == null ? null : time.atOffset(OFFSET);
    }

    static LocalDateTime local(OffsetDateTime time) {
        return time == null ? null : time.withOffsetSameInstant(OFFSET).toLocalDateTime();
    }

    static Summary summary(AiCallQueryService.Summary s) {
        var t = s.tokens();
        return new Summary(
                offset(s.from()),
                offset(s.to()),
                s.calls(),
                s.byStatus(),
                s.degradedRate(),
                latency(s.latencyMs()),
                yuan(s.costMicroYuan()),
                new Tokens(t.uncachedInput(), t.cacheRead(), t.cacheWrite(), t.output()),
                s.byPromptVersion().stream()
                        .map(
                                p ->
                                        new PromptStats(
                                                p.promptId(),
                                                p.promptVersion(),
                                                p.calls(),
                                                p.okRate(),
                                                latency(p.latencyMs()),
                                                yuan(p.costMicroYuan())))
                        .toList());
    }

    private static Latency latency(AiCallQueryService.Latency percentiles) {
        return new Latency(percentiles.p50(), percentiles.p95());
    }

    private static String yuan(long micros) {
        return BigDecimal.valueOf(micros, 6).setScale(4, RoundingMode.HALF_UP).toPlainString();
    }
}
