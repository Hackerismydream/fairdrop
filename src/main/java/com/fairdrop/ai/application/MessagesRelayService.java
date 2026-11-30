package com.fairdrop.ai.application;

import com.fairdrop.ai.domain.*;
import com.fasterxml.jackson.databind.*;

import jakarta.annotation.PreDestroy;

import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.security.*;
import java.util.*;
import java.util.HexFormat;
import java.util.concurrent.*;

@Service
public class MessagesRelayService {
    private static final String BUSY = "客服暂时忙，可以转人工",
            RETRY = "这次没答上来，请再发一次",
            LONG = "这段对话没法继续了，请开一个新对话";
    private final ExecutorService work =
            Executors.newCachedThreadPool(r -> new Thread(r, "ai-cs-relay"));
    private final ScheduledExecutorService timer =
            Executors.newSingleThreadScheduledExecutor(r -> new Thread(r, "ai-cs-keepalive"));
    private final AiProperties config;
    private final LlmGuard guard;
    private final MessagesClient upstream;
    private final CsRunCounters counters;
    private final ObjectMapper json;

    public MessagesRelayService(
            AiProperties config,
            LlmGuard guard,
            MessagesClient upstream,
            CsRunCounters counters,
            ObjectMapper json) {
        this.config = config;
        this.guard = guard;
        this.upstream = upstream;
        this.counters = counters;
        this.json = json;
    }

    public SseEmitter relay(
            JsonNode body, CsCallContextResolver.CsCallContext ctx, String version) {
        var policy = config.features().get(LlmFeature.CS_AGENT);
        var emitter = new SseEmitter(policy.deadline().plusSeconds(30).toMillis());
        work.execute(
                () -> {
                    var ticks =
                            timer.scheduleAtFixedRate(
                                    () -> {
                                        try {
                                            emitter.send(SseEmitter.event().comment("keepalive"));
                                        } catch (Exception ignored) {
                                        }
                                    },
                                    policy.keepaliveInterval().toMillis(),
                                    policy.keepaliveInterval().toMillis(),
                                    TimeUnit.MILLISECONDS);
                    try {
                        run(body, ctx, version, policy, emitter);
                    } catch (Exception e) {
                        emitter.completeWithError(new IllegalStateException("模型中继未完成"));
                    } finally {
                        ticks.cancel(false);
                    }
                });
        return emitter;
    }

    private void run(
            JsonNode body,
            CsCallContextResolver.CsCallContext ctx,
            String version,
            AiProperties.Feature policy,
            SseEmitter emitter)
            throws Exception {
        var position = body.path("fairdrop_position");
        String key =
                "CS:" + ctx.refKey() + ":" + ctx.turnNo() + ":" + position.get("step").intValue();
        var meta =
                new CallMeta(
                        LlmFeature.CS_AGENT,
                        key,
                        "CS_SESSION",
                        ctx.refKey(),
                        "cs-agent",
                        position.get("promptVersion").textValue(),
                        digest(body.path("system")),
                        digest(body.path("messages")),
                        ctx.evalRunId());
        String model = config.deepseek().model();
        try (var call = guard.open(meta)) {
            var stream = new MessagesStream(json, emitter, model);
            if (call.settled().isPresent()) {
                var result = call.settled().get();
                boolean duplicate = result.reused() || result.status() == LlmStatus.IN_FLIGHT;
                if (duplicate) {
                    org.slf4j.LoggerFactory.getLogger(getClass()).warn("客服网关调用已存在 key={}", key);
                    counters.reused(ctx.evalRunId());
                }
                stream.terminal(duplicate ? RETRY : BUSY);
                return;
            }
            var request = json.createObjectNode().put("model", model).put("stream", true);
            int output =
                    Math.min(
                            policy.maxOutputTokens(),
                            body.path("max_tokens").asInt(policy.maxOutputTokens()));
            request.put("max_tokens", output);
            for (var field : List.of("system", "messages", "tools", "thinking", "output_config"))
                if (body.has(field)) request.set(field, body.get(field));
            long bytes = 0;
            for (var field : List.of("system", "messages", "tools"))
                if (request.has(field)) bytes += json.writeValueAsBytes(request.get(field)).length;
            int input = Math.toIntExact((bytes + 2) / 3);
            if (input > policy.maxRequestInputTokens()) {
                call.finish(LlmStatus.ERROR, "INPUT_TOO_LONG", null);
                stream.terminal(LONG);
                return;
            }
            long reserve = ReservePolicy.forLimits(0, input, output, config.prices()).formula();
            for (int attempt = 0; ; attempt++) {
                var ticket = call.beginAttempt(reserve);
                if (!ticket.allowed()) {
                    call.finish(ticket.denyStatus(), ticket.denyCode(), null);
                    stream.terminal(BUSY);
                    return;
                }
                var reply =
                        upstream.stream(
                                json.writeValueAsBytes(request),
                                version,
                                policy.firstByteTimeout(),
                                policy.idleTimeout(),
                                ticket.remaining(),
                                stream::accept);
                var outcome = reply.outcome();
                if (outcome == AttemptOutcome.OK) {
                    call.endAttempt(ticket, outcome, stream.usage());
                    call.finish(LlmStatus.OK, null, null);
                    stream.terminal(RETRY);
                    return;
                }
                // A timeout after an upstream event is an idle interruption even if the
                // only content so far is a reasoning block still buffered for atomic delivery.
                if (stream.started()
                        || (outcome == AttemptOutcome.TIMEOUT && stream.receivedEvent())) {
                    call.endAttempt(ticket, AttemptOutcome.OK, null);
                    call.finish(LlmStatus.ERROR, "STREAM_INTERRUPTED", null);
                    stream.terminal("回答中断了，请再发一次");
                    return;
                }
                call.endAttempt(ticket, outcome, null);
                if (!outcome.retryable() || attempt >= policy.maxRetries()) {
                    call.finish(outcome.terminalStatus(), outcome.errorCode(), null);
                    stream.terminal(
                            outcome == AttemptOutcome.HTTP_400 || outcome == AttemptOutcome.HTTP_422
                                    ? LONG
                                    : RETRY);
                    return;
                }
                try {
                    Thread.sleep(
                            StructuredCallService.retryDelay(attempt, reply.retryAfter())
                                    .toMillis());
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    call.finish(LlmStatus.TIMEOUT, "DEADLINE", null);
                    stream.terminal(RETRY);
                    return;
                }
                stream = new MessagesStream(json, emitter, model);
            }
        }
    }

    private String digest(JsonNode v) throws Exception {
        return HexFormat.of()
                .formatHex(MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(v)));
    }

    @PreDestroy
    void stop() {
        timer.shutdownNow();
        work.shutdownNow();
    }
}
