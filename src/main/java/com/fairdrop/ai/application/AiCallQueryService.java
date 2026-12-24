package com.fairdrop.ai.application;

import com.fairdrop.ai.domain.*;
import com.fairdrop.common.*;

import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class AiCallQueryService {
    public record Prompt(String promptId, String version, String sha256) {}

    public record Today(
            LocalDate day, int calls, int callCap, long costMicroYuan, BigDecimal costCapYuan) {}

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

    public record Latency(Integer p50, Integer p95) {}

    public record Tokens(long uncachedInput, long cacheRead, long cacheWrite, long output) {}

    public record PromptStats(
            String promptId,
            String promptVersion,
            int calls,
            double okRate,
            Latency latencyMs,
            long costMicroYuan) {}

    public record Summary(
            LocalDateTime from,
            LocalDateTime to,
            int calls,
            Map<LlmStatus, Long> byStatus,
            double degradedRate,
            Latency latencyMs,
            long costMicroYuan,
            Tokens tokens,
            List<PromptStats> byPromptVersion) {}

    public record CallQuery(
            LlmFeature feature,
            LlmStatus status,
            String refType,
            String refKey,
            String evalRunId,
            String promptId,
            LocalDateTime from,
            LocalDateTime to,
            int page,
            int size) {}

    private final AiCallRepository calls;
    private final BudgetRepository budgets;
    private final FeatureGuards guards;
    private final AiProperties config;
    private final Clock clock;
    private final PromptCatalog prompts;

    public AiCallQueryService(
            AiCallRepository calls,
            BudgetRepository budgets,
            FeatureGuards guards,
            AiProperties config,
            Clock clock,
            PromptCatalog prompts) {
        this.calls = calls;
        this.budgets = budgets;
        this.guards = guards;
        this.config = config;
        this.clock = clock;
        this.prompts = prompts;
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
                            balance.costMicroYuan(),
                            policy.dailyCostCapYuan());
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

    public PageResult<AiCall> page(CallQuery query) {
        if (query.from() != null && query.to() != null && !query.from().isBefore(query.to()))
            throw BizException.badRequest("INVALID_REQUEST", "时间范围无效");
        var filter =
                new AiCallRepository.Filter(
                        query.feature(),
                        query.status(),
                        query.refType(),
                        query.refKey(),
                        query.evalRunId(),
                        query.promptId(),
                        query.from(),
                        query.to());
        var rows =
                calls.page(filter, PageResult.offsetOf(query.page(), query.size()), query.size());
        return new PageResult<>(rows, calls.count(filter), query.page(), query.size());
    }

    public record CsSummary(
            int calls,
            Long uncachedInputTokens,
            Long cacheReadTokens,
            Long cacheWriteTokens,
            Long outputTokens,
            Long costMicroYuan,
            int unknownCostCalls) {}

    public CsSummary csSummary(String sessionNo) {
        var rows =
                calls.forSummary(
                        new AiCallRepository.Filter(
                                LlmFeature.CS_AGENT,
                                null,
                                "CS_SESSION",
                                sessionNo,
                                null,
                                null,
                                null,
                                null));
        int unknown = (int) rows.stream().filter(c -> c.costMicroYuan == null).count();
        return new CsSummary(
                rows.size(),
                sum(rows, c -> c.uncachedInputTokens),
                sum(rows, c -> c.cacheReadTokens),
                sum(rows, c -> c.cacheWriteTokens),
                sum(rows, c -> c.outputTokens),
                unknown > 0 ? null : cost(rows),
                unknown);
    }

    private static Long sum(
            List<AiCall> calls, java.util.function.Function<AiCall, Integer> bucket) {
        return calls.stream()
                .map(bucket)
                .filter(Objects::nonNull)
                .map(Integer::longValue)
                .reduce(Long::sum)
                .orElse(null);
    }

    public boolean csMustClose(String no, int turn) {
        return calls.hasTerminalError(
                "CS:" + no + ":" + turn + ":", List.of("HTTP_400", "HTTP_422", "INPUT_TOO_LONG"));
    }

    public record CallInfo(
            long id,
            LlmStatus status,
            String model,
            String promptVersion,
            Integer latencyMs,
            Long costMicroYuan) {}

    public CallInfo callInfo(long id) {
        var c = detail(id);
        return new CallInfo(c.id, c.status, c.model, c.promptVersion, c.latencyMs, c.costMicroYuan);
    }

    public AiCall detail(long id) {
        var row = calls.byId(id);
        if (row == null) throw BizException.notFound("AI_CALL_NOT_FOUND", "找不到这次模型调用");
        return row;
    }

    public Summary summary(LlmFeature feature, LocalDateTime from, LocalDateTime to) {
        Duration range = Duration.between(from, to);
        if (range.isZero() || range.isNegative() || range.compareTo(Duration.ofDays(31)) > 0)
            throw BizException.badRequest("INVALID_REQUEST", "统计范围必须大于零且不超过 31 天");
        var rows =
                calls.forSummary(
                        new AiCallRepository.Filter(
                                feature, null, null, null, null, null, from, to));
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

    private static double ratio(long n, int count) {
        return count == 0 ? 0 : Math.round(n * 10000.0 / count) / 10000.0;
    }

    private static long cost(List<AiCall> rows) {
        return rows.stream()
                .map(c -> c.costMicroYuan)
                .filter(Objects::nonNull)
                .mapToLong(Long::longValue)
                .sum();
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
