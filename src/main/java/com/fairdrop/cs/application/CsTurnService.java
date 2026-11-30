package com.fairdrop.cs.application;

import com.fairdrop.ai.application.AiCallQueryService;
import com.fairdrop.common.*;
import com.fairdrop.cs.domain.*;
import com.fasterxml.jackson.databind.ObjectMapper;

import jakarta.annotation.PreDestroy;

import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
public class CsTurnService {
    private final CsSessionService sessions;
    private final CsRepository repo;
    private final CsProperties config;
    private final AgentGateway agent;
    private final AiCallQueryService bills;
    private final CsActionService actions;
    private final ObjectMapper json;
    private final TransactionTemplate tx;
    private final Map<Long, Turn> running = new ConcurrentHashMap<>();
    private final Object[] locks = new Object[127];
    private final ScheduledExecutorService timer =
            Executors.newSingleThreadScheduledExecutor(r -> new Thread(r, "cs-turn-timer"));
    private final ExecutorService work =
            Executors.newCachedThreadPool(r -> new Thread(r, "cs-turn"));

    public CsTurnService(
            CsSessionService sessions,
            CsRepository repo,
            CsProperties config,
            AgentGateway agent,
            AiCallQueryService bills,
            CsActionService actions,
            ObjectMapper json,
            TransactionTemplate tx) {
        this.sessions = sessions;
        this.repo = repo;
        this.config = config;
        this.agent = agent;
        this.bills = bills;
        this.actions = actions;
        this.json = json;
        this.tx = tx;
        Arrays.setAll(locks, i -> new Object());
    }

    private static final class Turn {
        final CsSession session;
        final int no;
        final SseEmitter stream;
        final StringBuilder text = new StringBuilder();
        final Map<String, Object> tools = new LinkedHashMap<>();
        final Map<String, String> labels = new HashMap<>();
        final AtomicBoolean connected = new AtomicBoolean(true);
        AgentGateway.Claim claim;
        boolean finished;

        Turn(CsSession session, int no, Duration timeout) {
            this.session = session;
            this.no = no;
            stream = new SseEmitter(timeout.plusSeconds(30).toMillis());
            stream.onError(e -> connected.set(false));
            stream.onCompletion(() -> connected.set(false));
        }

        synchronized void event(String type, Object data) {
            if (!connected.get()) return;
            try {
                stream.send(
                        type == null
                                ? SseEmitter.event().comment("keepalive")
                                : SseEmitter.event().name(type).data(data));
            } catch (Exception e) {
                connected.set(false);
            }
        }
    }

    public SseEmitter send(long user, String no, String client, String input) {
        synchronized (locks[Math.floorMod(no.hashCode(), locks.length)]) {
            var s = sessions.mine(user, no);
            s.requireActive();
            String text = input == null ? "" : input.strip();
            if (client == null
                    || !client.matches("[A-Za-z0-9_-]{8,64}")
                    || text.isEmpty()
                    || text.codePointCount(0, text.length()) > config.maxMessageChars())
                throw BizException.badRequest("INVALID_REQUEST", "消息格式无效");
            Integer prior = repo.replay(s.id(), client);
            if (prior != null) return replay(s, prior, client);
            s.requireAvailable(config.maxTurnsPerSession());
            var turn = new Turn(s, s.turns() + 1, config.turnTimeout());
            turn.claim = agent.attach(s);
            try {
                tx.executeWithoutResult(
                        st -> {
                            if (!repo.claim(s.id(), config.maxTurnsPerSession())) {
                                var fresh = sessions.mine(user, no);
                                fresh.requireActive();
                                fresh.requireAvailable(config.maxTurnsPerSession());
                                throw BizException.conflict("CS_TURN_IN_PROGRESS", "正在回答");
                            }
                            repo.message(s.id(), turn.no, "USER", client, text, null, null, null);
                        });
            } catch (RuntimeException failure) {
                agent.releaseClaim(s);
                throw failure;
            }
            running.put(s.id(), turn);
            turn.event("turn", Map.of("turnNo", turn.no, "clientMessageId", client));
            work.execute(() -> drive(turn, text));
            return turn.stream;
        }
    }

    private SseEmitter replay(CsSession s, int n, String client) {
        var m =
                repo.messages(s.id()).stream()
                        .filter(row -> row.turnNo() == n && row.role().equals("ASSISTANT"))
                        .findFirst()
                        .orElseThrow(() -> BizException.conflict("CS_TURN_IN_PROGRESS", "正在回答"));
        var t = new Turn(s, n, config.turnTimeout());
        t.event("turn", Map.of("turnNo", n, "clientMessageId", client));
        t.event("delta", Map.of("text", m.content()));
        repo.actions(s.id()).stream()
                .filter(a -> a.turnNo() == n)
                .forEach(a -> t.event("confirm", actions.view(a)));
        done(t, m.result(), m.errorCode());
        return t.stream;
    }

    private void drive(Turn t, String text) {
        var ticks =
                timer.scheduleAtFixedRate(
                        () -> work.execute(() -> t.event(null, null)), 10, 10, TimeUnit.SECONDS);
        var timeout =
                timer.schedule(
                        () -> work.execute(() -> timeout(t)),
                        config.turnTimeout().toMillis(),
                        TimeUnit.MILLISECONDS);
        try {
            String stop = agent.prompt(t.claim, text, e -> update(t, e)).join();
            String blocked = repo.blocked(t.session.id());
            if ("end_turn".equals(stop)) finish(t, blocked == null ? "OK" : "BLOCKED", blocked);
            else if ("cancelled".equals(stop)) finish(t, "CANCELLED", null);
            else finish(t, "FAILED", "AGENT_STOPPED");
        } catch (Exception e) {
            finish(
                    t,
                    "FAILED",
                    e.getCause() instanceof java.io.EOFException ? "AGENT_CRASHED" : "AGENT_ERROR");
        } finally {
            ticks.cancel(false);
            timeout.cancel(false);
        }
    }

    private void timeout(Turn t) {
        synchronized (t) {
            if (t.finished || !agent.expire(t.claim)) return;
        }
        timer.schedule(
                () ->
                        work.execute(
                                () -> {
                                    synchronized (t) {
                                        if (t.finished) return;
                                    }
                                    agent.recycle(t.claim);
                                }),
                config.cancelGrace().toMillis(),
                TimeUnit.MILLISECONDS);
    }

    private void update(Turn t, AgentGateway.Event e) {
        synchronized (t) {
            if (t.finished || t.claim.end() != AgentGateway.Claim.End.RUNNING) return;
            if ("delta".equals(e.type())) {
                t.text.append(e.text());
                t.event("delta", Map.of("text", e.text()));
            } else {
                String name = e.name() == null ? t.labels.get(e.callId()) : e.name();
                String label = CsTools.LABELS.getOrDefault(name == null ? "" : name, "查询");
                if (name == null) return;
                t.labels.put(e.callId(), name);
                var tool =
                        Map.of(
                                "toolCallId",
                                e.callId(),
                                "name",
                                name,
                                "label",
                                label,
                                "status",
                                e.status());
                t.tools.put(e.callId(), tool);
                t.event("tool", tool);
            }
        }
    }

    public void confirm(CsSession s, CsActionService.Card card) {
        var t = running.get(s.id());
        if (t != null && t.no == s.turns()) t.event("confirm", card);
    }

    private void finish(Turn t, String result, String code) {
        synchronized (t) {
            if (t.finished) return;
            t.finished = true;
            var end = t.claim.end();
            final String status =
                    switch (end) {
                        case TIMEOUT -> "CANCELLED";
                        case CRASH -> "FAILED";
                        case RUNNING -> result;
                    };
            final String error =
                    switch (end) {
                        case TIMEOUT -> "TURN_TIMEOUT";
                        case CRASH -> "AGENT_CRASHED";
                        case RUNNING -> code;
                    };
            try {
                boolean close = bills.csMustClose(t.session.sessionNo(), t.no);
                String tools = json.writeValueAsString(t.tools.values());
                boolean won =
                        Boolean.TRUE.equals(
                                tx.execute(
                                        st -> {
                                            if (!repo.finish(t.session.id(), t.no)) return false;
                                            repo.message(
                                                    t.session.id(),
                                                    t.no,
                                                    "ASSISTANT",
                                                    null,
                                                    "FAILED".equals(status)
                                                            ? ""
                                                            : t.text.toString(),
                                                    status,
                                                    error,
                                                    tools);
                                            if (close)
                                                repo.change(
                                                        t.session.id(),
                                                        "ACTIVE",
                                                        "CLOSED",
                                                        "TOO_LONG",
                                                        null);
                                            return true;
                                        }));
                if (won) done(t, status, error);
                if (!sessions.find(t.session.sessionNo()).status().equals("ACTIVE"))
                    agent.detach(t.session);
            } catch (Exception e) {
                done(t, "FAILED", "APP_ERROR");
            } finally {
                running.remove(t.session.id(), t);
            }
        }
    }

    private static void done(Turn t, String result, String code) {
        Map<String, Object> payload = new HashMap<>();
        payload.put("result", result);
        if (code != null) payload.put("errorCode", code);
        if (!"OK".equals(result))
            payload.put(
                    "message",
                    switch (code == null ? "" : code) {
                        case "TURN_TIMEOUT" -> "这次回答超时了，请再发一次";
                        case "STEP_LIMIT" -> "这个问题有点复杂，没办完。可以换个问法，或者转人工";
                        case "SESSION_TOKENS" -> "这段对话太长了，请开一个新对话";
                        default -> "这次没答上来，请再发一次";
                    });
        t.event("done", payload);
        t.stream.complete();
    }

    public void recover(boolean startup) {
        if (startup) repo.revokeAll();
        for (var s :
                repo.interrupted(
                        startup
                                ? Duration.ZERO
                                : config.turnTimeout()
                                        .plus(config.cancelGrace())
                                        .plusSeconds(60))) {
            if (running.containsKey(s.id())) continue;
            tx.executeWithoutResult(
                    st -> {
                        if (repo.finish(s.id(), s.turns()))
                            repo.message(
                                    s.id(),
                                    s.turns(),
                                    "ASSISTANT",
                                    null,
                                    "",
                                    "FAILED",
                                    startup ? "APP_RESTARTED" : "APP_ERROR",
                                    null);
                    });
        }
    }

    @PreDestroy
    void close() {
        timer.shutdownNow();
        work.shutdownNow();
    }
}
