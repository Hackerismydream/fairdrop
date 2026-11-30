package com.fairdrop.ai.application;

import com.fairdrop.ai.domain.*;
import com.fairdrop.common.*;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.*;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class AiCallQueryService {
    public record Prompt(String promptId, String version, String sha256) {}

    public record Today(
            LocalDate day, int calls, int callCap, String costYuan, String costCapYuan) {}

    public record Feature(
            LlmFeature feature,
            boolean enabled,
            boolean available,
            String unavailableReason,
            String provider,
            String model,
            int maxConcurrency,
            int inFlight,
            CircuitBreaker.Snapshot breaker,
            Today today) {}

    public record Features(List<Feature> features, List<Prompt> prompts) {}

    public record Call(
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

    public record Detail(
            @JsonUnwrapped Call call,
            String promptSha256,
            String inputSha256,
            JsonNode outputSummary) {}

    public record Latency(Integer p50, Integer p95) {}

    public record Tokens(long uncachedInput, long cacheRead, long cacheWrite, long output) {}

    public record PromptStats(
            String promptId,
            String promptVersion,
            int calls,
            double okRate,
            Latency latencyMs,
            String costYuan) {}

    public record Summary(
            OffsetDateTime from,
            OffsetDateTime to,
            int calls,
            Map<LlmStatus, Long> byStatus,
            double degradedRate,
            Latency latencyMs,
            String costYuan,
            Tokens tokens,
            List<PromptStats> byPromptVersion) {}

    private final AiCallRepository calls;
    private final BudgetRepository budgets;
    private final FeatureGuards guards;
    private final AiProperties config;
    private final Clock clock;
    private final PromptCatalog prompts;
    private final ObjectMapper json;

    public AiCallQueryService(
            AiCallRepository calls,
            BudgetRepository budgets,
            FeatureGuards guards,
            AiProperties config,
            Clock clock,
            PromptCatalog prompts,
            ObjectMapper json) {
        this.calls = calls;
        this.budgets = budgets;
        this.guards = guards;
        this.config = config;
        this.clock = clock;
        this.prompts = prompts;
        this.json = json;
    }

    public Features features() {
        var features = new ArrayList<Feature>();
        LocalDate day = LocalDate.now(clock.withZone(ZoneOffset.ofHours(8)));
        for (var feature : LlmFeature.values()) {
            var policy = config.features().get(feature);
            var checks = guards.byFeature().get(feature);
            String reason = checks.availability().reason();
            var balance = budgets.balance(feature, day);
            var today =
                    new Today(
                            day,
                            balance.callsUsed(),
                            policy.dailyCallCap(),
                            yuan(balance.costMicroYuan()),
                            policy.dailyCostCapYuan()
                                    .setScale(2, RoundingMode.HALF_UP)
                                    .toPlainString());
            features.add(
                    new Feature(
                            feature,
                            policy.enabled(),
                            reason == null,
                            reason,
                            config.provider(),
                            config.deepseek().model(),
                            policy.maxConcurrency(),
                            policy.maxConcurrency()
                                    - checks.concurrency().slots().availablePermits(),
                            checks.circuit().breaker().snapshot(),
                            today));
        }
        return new Features(
                features,
                prompts.active().stream()
                        .map(t -> new Prompt(t.id(), t.version(), t.sha256()))
                        .toList());
    }

    public PageResult<Call> page(AiCallRepository.Filter filter, int page, int size) {
        var rows = calls.page(filter, PageResult.offsetOf(page, size), size);
        return new PageResult<>(
                rows.stream().map(this::view).toList(), calls.count(filter), page, size);
    }

    public Detail detail(long id) {
        var c = calls.byId(id);
        if (c == null) throw BizException.notFound("AI_CALL_NOT_FOUND", "找不到这次模型调用");
        try {
            return new Detail(
                    view(c),
                    c.promptSha256,
                    c.inputSha256,
                    c.outputSummary == null ? null : json.readTree(c.outputSummary));
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("调用摘要不是合法 JSON");
        }
    }

    private Call view(AiCall c) {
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
        return time == null ? null : time.atOffset(ZoneOffset.ofHours(8));
    }

    public Summary summary(LlmFeature feature, OffsetDateTime from, OffsetDateTime to) {
        Duration range = Duration.between(from, to);
        if (range.isZero() || range.isNegative() || range.compareTo(Duration.ofDays(31)) > 0)
            throw BizException.badRequest("INVALID_REQUEST", "统计范围必须大于零且不超过 31 天");
        var rows =
                calls.forSummary(
                        new AiCallRepository.Filter(
                                feature, null, null, null, null, null, local(from), local(to)));
        var byStatus =
                rows.stream().collect(Collectors.groupingBy(c -> c.status, Collectors.counting()));
        var groups =
                rows.stream()
                        .collect(
                                Collectors.groupingBy(
                                        c -> c.promptId + "@" + c.promptVersion,
                                        TreeMap::new,
                                        Collectors.toList()));
        var stats =
                groups.values().stream()
                        .map(
                                group -> {
                                    var head = group.get(0);
                                    return new PromptStats(
                                            head.promptId,
                                            head.promptVersion,
                                            group.size(),
                                            ratio(
                                                    group.stream()
                                                            .filter(c -> c.status == LlmStatus.OK)
                                                            .count(),
                                                    group.size()),
                                            latency(group),
                                            cost(group));
                                })
                        .toList();
        long input = 0, read = 0, write = 0, output = 0;
        for (var c : rows) {
            input += Objects.requireNonNullElse(c.uncachedInputTokens, 0);
            read += Objects.requireNonNullElse(c.cacheReadTokens, 0);
            write += Objects.requireNonNullElse(c.cacheWriteTokens, 0);
            output += Objects.requireNonNullElse(c.outputTokens, 0);
        }
        return new Summary(
                from,
                to,
                rows.size(),
                byStatus,
                ratio(rows.size() - byStatus.getOrDefault(LlmStatus.OK, 0L), rows.size()),
                latency(rows),
                cost(rows),
                new Tokens(input, read, write, output),
                stats);
    }

    public static LocalDateTime local(OffsetDateTime time) {
        return time == null
                ? null
                : time.withOffsetSameInstant(ZoneOffset.ofHours(8)).toLocalDateTime();
    }

    private static double ratio(long n, int count) {
        return count == 0 ? 0 : Math.round(n * 10000.0 / count) / 10000.0;
    }

    private static String yuan(long micros) {
        return BigDecimal.valueOf(micros, 6).setScale(4, RoundingMode.HALF_UP).toPlainString();
    }

    private static String cost(List<AiCall> rows) {
        return yuan(
                rows.stream()
                        .map(c -> c.costMicroYuan)
                        .filter(Objects::nonNull)
                        .mapToLong(Long::longValue)
                        .sum());
    }

    private static Latency latency(List<AiCall> group) {
        int[] values =
                group.stream()
                        .filter(c -> c.status == LlmStatus.OK && c.latencyMs != null)
                        .mapToInt(c -> c.latencyMs)
                        .sorted()
                        .toArray();
        if (values.length == 0) return new Latency(null, null);
        return new Latency(
                values[(int) Math.ceil(values.length * .50) - 1],
                values[(int) Math.ceil(values.length * .95) - 1]);
    }
}
