package com.fairdrop.ai.application;

import com.fairdrop.ai.domain.*;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.*;

import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

@Service
public class StructuredCallService implements LlmGateway {
    private final PromptCatalog prompts;
    private final LlmGuard guard;
    private final ModelClient model;
    private final AiProperties config;
    private final ObjectMapper json;
    private final Clock clock;

    public StructuredCallService(
            PromptCatalog prompts,
            LlmGuard guard,
            ModelClient model,
            AiProperties config,
            ObjectMapper json,
            Clock clock) {
        this.prompts = prompts;
        this.guard = guard;
        this.model = model;
        this.config = config;
        this.json = json;
        this.clock = clock;
    }

    @Override
    public LlmResult call(LlmRequest r) {
        PromptTemplate template = prompts.get(r.promptId());
        List<ModelClient.Message> messages = new ArrayList<>(template.render(r.variables()));
        CallMeta meta =
                new CallMeta(
                        r.feature(),
                        r.callKey(),
                        r.refType(),
                        r.refKey(),
                        template.id(),
                        template.version(),
                        template.sha256(),
                        inputHash(messages),
                        r.evalRunId());
        var policy = config.features().get(r.feature());
        Instant expires = clock.instant().plus(policy.deadline());
        try (GuardedCall call = guard.open(meta)) {
            if (call.settled().isPresent()) return call.settled().get();
            int retries = 0;
            int reasks = 0;
            String parseCode = null;
            while (true) {
                AttemptTicket ticket = call.beginAttempt();
                if (!ticket.allowed()) {
                    // 守卫只知道上次 HTTP 是 2xx；结构化结论取上次实际的解析结果。
                    if (ticket.denyStatus() == LlmStatus.OK && parseCode != null)
                        return call.finish(LlmStatus.PARSE_FAILED, parseCode, null);
                    return call.finish(ticket.denyStatus(), ticket.denyCode(), null);
                }
                Duration timeout = min(ticket.remaining(), policy.attemptTimeout());
                ModelClient.Reply reply =
                        model.complete(
                                template.id() + "@" + template.version(),
                                messages,
                                policy.maxOutputTokens(),
                                timeout);
                call.endAttempt(ticket, reply.outcome(), Usage.from(reply.usage()));
                if (reply.outcome() == AttemptOutcome.OK) {
                    Validation checked = validate(template, reply.content());
                    if (checked.code == null)
                        return call.finish(LlmStatus.OK, null, checked.output);
                    parseCode = checked.code;
                    if (reasks++ >= policy.schemaReask() || call.singleAttempt())
                        return call.finish(LlmStatus.PARSE_FAILED, checked.code, null);
                    messages.add(
                            new ModelClient.Message(
                                    "user", "校验失败 " + checked.reason + "。请只输出符合要求的 JSON。"));
                    retries = 0;
                    continue;
                }
                if (!reply.outcome().retryable()
                        || retries >= policy.maxRetries()
                        || call.singleAttempt()) {
                    LlmStatus status =
                            reply.outcome() == AttemptOutcome.TIMEOUT
                                    ? LlmStatus.TIMEOUT
                                    : LlmStatus.ERROR;
                    return call.finish(status, reply.outcome().errorCode(), null);
                }
                Duration delay = retryDelay(retries++, reply.retryAfter());
                if (!clock.instant().plus(delay).isBefore(expires))
                    return call.finish(LlmStatus.TIMEOUT, "DEADLINE", null);
                try {
                    Thread.sleep(delay.toMillis());
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return call.finish(LlmStatus.TIMEOUT, "DEADLINE", null);
                }
            }
        }
    }

    private record Validation(JsonNode output, String code, String reason) {}

    private Validation validate(PromptTemplate template, String content) {
        try {
            JsonNode output =
                    content == null
                            ? null
                            : json.reader()
                                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                                    .readTree(content);
            if (output != null && !output.isMissingNode()) {
                String error = template.validationError().apply(output);
                return error == null
                        ? new Validation(output, null, null)
                        : new Validation(null, "SCHEMA_INVALID", error);
            }
        } catch (JsonProcessingException invalidJson) {
            /* 不把含原文的解析异常发回模型。 */
        }
        return new Validation(null, "JSON_INVALID", "JSON 语法错误");
    }

    private String inputHash(List<ModelClient.Message> messages) {
        try {
            return java.util.HexFormat.of()
                    .formatHex(
                            java.security.MessageDigest.getInstance("SHA-256")
                                    .digest(json.writeValueAsBytes(messages)));
        } catch (java.security.NoSuchAlgorithmException | JsonProcessingException ex) {
            throw new IllegalStateException("计算输入摘要失败");
        }
    }

    private static Duration retryDelay(int retry, Duration retryAfter) {
        if (retryAfter != null) return min(Duration.ofSeconds(2), retryAfter);
        long base = 200L << Math.min(20, retry);
        return Duration.ofMillis(base + ThreadLocalRandom.current().nextLong(base / 2 + 1));
    }

    private static Duration min(Duration a, Duration b) {
        return a.compareTo(b) <= 0 ? a : b;
    }
}
