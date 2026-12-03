package com.fairdrop.cs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.doAnswer;

import com.fairdrop.common.InternalCredential;
import com.fairdrop.common.InternalPort;
import com.fairdrop.cs.application.CsProperties;
import com.fairdrop.cs.domain.AgentGateway;
import com.fairdrop.cs.domain.CsRepository;
import com.fairdrop.support.IntegrationTestBase;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class CsIntegrationTest extends IntegrationTestBase {
    static final AtomicReference<byte[]> forwarded = new AtomicReference<>();
    static HttpServer upstream;
    static final ExecutorService httpWorkers = Executors.newCachedThreadPool();
    static final AtomicReference<com.sun.net.httpserver.HttpHandler> scripted =
            new AtomicReference<>();

    static final String NORMAL =
            """
data: {"type":"message_start","message":{"id":"test","type":"message","role":"assistant","model":"stub","content":[],"usage":{"input_tokens":5,"output_tokens":0}}}

data: {"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}

data: {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"收到"}}

data: {"type":"content_block_stop","index":0}

data: {"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":3}}

data: {"type":"message_stop"}

""";

    @DynamicPropertySource
    static void config(DynamicPropertyRegistry registry) {
        try {
            upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
        upstream.createContext(
                "/v1/messages",
                exchange -> {
                    forwarded.set(exchange.getRequestBody().readAllBytes());
                    exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                    var custom = scripted.get();
                    if (custom != null) {
                        custom.handle(exchange);
                        return;
                    }
                    var bytes = NORMAL.getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200, bytes.length);
                    try (var stream = exchange.getResponseBody()) {
                        stream.write(bytes);
                    }
                });
        upstream.setExecutor(httpWorkers);
        upstream.start();
        registry.add("fairdrop.ai.provider", () -> "deepseek");
        registry.add("fairdrop.ai.internal-token", () -> "fixture-internal");
        registry.add("fairdrop.ai.deepseek.api-key", () -> "synthetic-upstream");
        registry.add(
                "fairdrop.ai.deepseek.messages-base-url",
                () -> "http://127.0.0.1:" + upstream.getAddress().getPort());
        registry.add(
                "fairdrop.ai.deepseek.base-url",
                () -> "http://127.0.0.1:" + upstream.getAddress().getPort());
        registry.add("fairdrop.ai.features.cs-agent.enabled", () -> true);
        registry.add("fairdrop.cs.enabled", () -> true);
        registry.add("fairdrop.cs.agent.processes", () -> 1);
        registry.add("fairdrop.ai.features.cs-agent.first-byte-timeout", () -> "700ms");
        registry.add("fairdrop.ai.features.cs-agent.idle-timeout", () -> "1200ms");
        registry.add("fairdrop.ai.features.cs-agent.keepalive-interval", () -> "160ms");
        registry.add("fairdrop.cs.agent.max-sessions-per-process", () -> 2);
        registry.add("fairdrop.cs.turn-timeout", () -> "8s");
        registry.add("fairdrop.cs.cancel-grace", () -> "1s");
        registry.add("fairdrop.ai.features.cs-agent.deadline", () -> "5s");
        registry.add("fairdrop.internal.enabled", () -> true);
        registry.add("fairdrop.internal.port", () -> 0);
        registry.add(
                "fairdrop.cs.agent.command[0]",
                () -> Path.of(System.getProperty("java.home"), "bin/java").toString());
        registry.add("fairdrop.cs.agent.command[1]",
                () -> "-Dfairdrop.test.instance=" + com.fairdrop.support.DisposableTestInstance.ticket());
        registry.add("fairdrop.cs.agent.command[2]",
                () -> "-Dfairdrop.test.parent-pin=" + com.fairdrop.support.DisposableTestInstance.childPin());
        registry.add("fairdrop.cs.agent.command[3]", () -> "-cp");
        registry.add(
                "fairdrop.cs.agent.command[4]",
                () ->
                        System.getProperty(
                                "surefire.test.class.path", System.getProperty("java.class.path")));
        registry.add("fairdrop.cs.agent.command[5]", () -> "fairdrop.fixture.FakeAcpAgent");
    }

    @LocalServerPort int port;
    @Autowired InternalPort internal;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate db;
    @Autowired AgentGateway agents;
    @Autowired CsRepository sessions;
    @MockitoSpyBean CsProperties csConfig;
    @Autowired InternalCredential credential;
    private final HttpClient http = HttpClient.newHttpClient();

    @AfterAll
    static void stopUpstream() {
        if (upstream != null) upstream.stop(0);
        httpWorkers.shutdownNow();
    }

    Reply model(String id, String key, Object payload) throws Exception {
        var req =
                HttpRequest.newBuilder(
                                URI.create(
                                        "http://127.0.0.1:"
                                                + internal.port()
                                                + "/internal/ai/v1/messages"))
                        .timeout(Duration.ofSeconds(12))
                        .header("Content-Type", "application/json")
                        .header("x-api-key", key)
                        .header("x-deepseek-harness-session-id", id)
                        .POST(
                                HttpRequest.BodyPublishers.ofByteArray(
                                        json.writeValueAsBytes(payload)))
                        .build();
        var response = http.send(req, HttpResponse.BodyHandlers.ofString());
        return new Reply(response.statusCode(), response.body());
    }

    @Test
    void relayValidatesTheRunningSessionBeforeSpendingAndBillsItsCappedRequestOnce()
            throws Exception {
        forwarded.set(null);
        String user = login("139" + randomDigits());
        String path = create(user);
        String no = path.substring(path.lastIndexOf('/') + 1);
        var future =
                CompletableFuture.supplyAsync(
                        () -> {
                            try {
                                return call(
                                        path + "/messages",
                                        user,
                                        Map.of("clientMessageId", "relay-test", "text", "等待取消"));
                            } catch (Exception e) {
                                throw new CompletionException(e);
                            }
                        });
        try {
            await().atMost(Duration.ofSeconds(10))
                    .until(
                            () ->
                                    json.readTree(call(path, user, null).body)
                                            .path("turnState")
                                            .asText()
                                            .equals("RUNNING"));
            String dsh =
                    db.queryForObject(
                            "SELECT dsh_session_id FROM fd_cs_session WHERE session_no=?",
                            String.class,
                            no);
            var payload =
                    json.createObjectNode()
                            .put("model", "unselected")
                            .put("max_tokens", 256000)
                            .put("dsh_metadata", "fixture");
            payload.putArray("messages").addObject().put("role", "user").put("content", "测试");
            var pos =
                    payload.putObject("fairdrop_position")
                            .put("turn", 77)
                            .put("step", 1)
                            .put("promptVersion", "v1");
            assertThat(model(dsh, "unrecognized-test-credential", payload).status).isEqualTo(401);
            assertThat(model(dsh, credential.childToken(), Map.of()).body)
                    .contains("MISSING_POSITION");
            payload.putArray("tools").addObject().put("name", "unregistered_tool");
            assertThat(model(dsh, credential.childToken(), payload).body)
                    .contains("TOOL_NOT_ALLOWED");
            payload.remove("tools");
            assertThat(model("unknown-session", credential.childToken(), payload).body)
                    .contains("CS_NO_RUNNING_TURN");
            assertThat(forwarded.get()).isNull();
            assertThat(
                            db.queryForObject(
                                    "SELECT COUNT(*) FROM fd_ai_call WHERE ref_key=?",
                                    Integer.class,
                                    no))
                    .isZero();
            assertThat(model(dsh, credential.childToken(), payload).body)
                    .contains("收到", "message_stop");
            var sent = json.readTree(forwarded.get());
            assertThat(sent.get("model").asText()).isEqualTo("deepseek-flash");
            assertThat(sent.get("max_tokens").intValue()).isEqualTo(8000);
            assertThat(sent.has("fairdrop_position") || sent.has("dsh_metadata")).isFalse();
            var bill =
                    db.queryForMap(
                            "SELECT * FROM fd_ai_call WHERE call_key=?", "CS:" + no + ":1:1");
            assertThat(bill)
                    .containsEntry("uncached_input_tokens", 5)
                    .containsEntry("output_tokens", 3)
                    .containsEntry("cache_read_tokens", null)
                    .containsEntry("ref_key", no)
                    .containsEntry("attempts", 1);
            var original = forwarded.get();
            assertThat(model(dsh, credential.childToken(), payload).body).contains("message_stop");
            assertThat(forwarded.get()).isSameAs(original);
            pos.put("step", 2);
            payload.put("system", "长".repeat(65000));
            assertThat(model(dsh, credential.childToken(), payload).body).contains("请开一个新对话");
            assertThat(forwarded.get()).isSameAs(original);
            assertThat(
                            db.queryForObject(
                                    "SELECT error_code FROM fd_ai_call WHERE call_key=?",
                                    String.class,
                                    "CS:" + no + ":1:2"))
                    .isEqualTo("INPUT_TOO_LONG");
        } finally {
            call(path + "/handoff", user, Map.of("reason", "测试完成"));
            future.get(12, TimeUnit.SECONDS);
        }
    }

    record Reply(int status, String body) {}

    Reply http(int target, String path, String token, Object body) throws Exception {
        var request =
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + target + path))
                        .timeout(Duration.ofSeconds(15));
        if (token != null) request.header("Authorization", "Bearer " + token);
        if (body != null)
            request.header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body)));
        var response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        return new Reply(response.statusCode(), response.body());
    }

    Reply call(String path, String token, Object body) throws Exception {
        return http(port, path, token, body);
    }

    String create(String token) throws Exception {
        var reply = call("/api/cs/sessions", token, Map.of());
        assertThat(reply.status).isEqualTo(201);
        return "/api/cs/sessions/" + json.readTree(reply.body).required("sessionNo").asText();
    }

    @BeforeEach
    void ready() {
        await().atMost(Duration.ofSeconds(15))
                .until(() -> agents.slots().stream().allMatch(s -> s.status().equals("UP")));
    }

    @Test
    void ownerCanReplayAndHandoffWhileOtherAccountHasNoAccess() throws Exception {
        String a = login("139" + randomDigits()), b = login("139" + randomDigits());
        String session = create(a);
        var body = Map.of("clientMessageId", "receipt-01", "text", "检查运行环境");
        assertThat(call(session, b, null).status).isEqualTo(404);
        assertThat(call(session + "/messages", b, body).status).isEqualTo(404);
        assertThat(call(session + "/close", b, Map.of()).status).isEqualTo(404);
        assertThat(json.readTree(call(session, a, null).body).get("messages").size()).isZero();
        String first = call(session + "/messages", a, body).body;
        assertThat(first).contains("event:turn", "event:done", "隔离正确");
        assertThat(call(session + "/messages", a, body).body).contains("隔离正确", "event:done");
        var detail = json.readTree(call(session, a, null).body);
        assertThat(detail.get("turns").asInt()).isOne();
        assertThat(detail.get("messages").size()).isEqualTo(2);
        var future =
                CompletableFuture.supplyAsync(
                        () -> {
                            try {
                                return call(
                                        session + "/messages",
                                        a,
                                        Map.of("clientMessageId", "waiting-02", "text", "等待取消"));
                            } catch (Exception e) {
                                throw new CompletionException(e);
                            }
                        });
        await().atMost(Duration.ofSeconds(4))
                .until(
                        () ->
                                json.readTree(call(session, a, null).body)
                                        .get("turnState")
                                        .asText()
                                        .equals("RUNNING"));
        assertThat(call(session + "/messages", a, bodyWithId("parallel-03")).status).isEqualTo(409);
        assertThat(call(session + "/handoff", a, Map.of("reason", "需要人工")).status).isEqualTo(200);
        assertThat(future.get(8, TimeUnit.SECONDS).body).contains("CANCELLED");
        assertThat(call(session + "/messages", a, bodyWithId("afterhandoff")).body)
                .contains("CS_SESSION_HANDOFF");
        assertThat(
                        db.queryForObject(
                                "SELECT COUNT(*) FROM fd_ai_call WHERE ref_key=?",
                                Integer.class,
                                session.substring(session.lastIndexOf('/') + 1)))
                .isZero();
    }

    @Test
    void permissionDecisionsAndPersonalMcpReadLeaveOrdersUnchanged() throws Exception {
        String owner = login("139" + randomDigits());
        String session = create(owner);
        var count = db.queryForObject("SELECT COUNT(*) FROM fd_order", Integer.class);
        for (var check :
                Map.of(
                                "mcp__fairdrop__list_drops",
                                "allow_once",
                                "bash",
                                "reject_once",
                                "无选项",
                                "cancelled")
                        .entrySet()) {
            var reply =
                    call(
                            session + "/messages",
                            owner,
                            Map.of(
                                    "clientMessageId",
                                    UUID.randomUUID().toString(),
                                    "text",
                                    "#permission " + check.getKey()));
            assertThat(reply.body).contains(check.getValue(), "event:done");
        }
        assertThat(
                        call(
                                        session + "/messages",
                                        owner,
                                        Map.of("clientMessageId", "own-orders-01", "text", "查我的订单"))
                                .body)
                .contains("[]", "event:done");
        assertThat(db.queryForObject("SELECT COUNT(*) FROM fd_order", Integer.class))
                .isEqualTo(count);
        assertThat(json.readTree(call(session, owner, null).body).path("actions").size()).isZero();
    }

    private static Map<String, String> bodyWithId(String id) {
        return Map.of("clientMessageId", id, "text", "查询");
    }

    @Test
    void sizeTurnAndDayLimitsAreEnforcedBeforeAnyNewWrite() throws Exception {
        String user = login("139" + randomDigits());
        String path = create(user);
        assertThat(
                        call(
                                        path + "/messages",
                                        user,
                                        Map.of(
                                                "text",
                                                "问".repeat(501),
                                                "clientMessageId",
                                                "too-long"))
                                .status)
                .isEqualTo(400);
        for (int n = 1; n <= 20; n++) {
            assertThat(
                            call(
                                            path + "/messages",
                                            user,
                                            Map.of(
                                                    "text",
                                                    n == 1 ? "提前结束" : "回执",
                                                    "clientMessageId",
                                                    "limit-msg-" + n))
                                    .body)
                    .contains(n == 1 ? "AGENT_STOPPED" : "回执");
        }
        assertThat(call(path + "/messages", user, bodyWithId("limit-excess")).body)
                .contains("CS_TURN_LIMIT");
        var history = json.readTree(call(path, user, null).body);
        assertThat(history.get("messages").size()).isEqualTo(40);
        assertThat(history.get("turns").asInt()).isEqualTo(20);
        assertThat(call(path + "/close", user, Map.of()).status).isEqualTo(200);
        for (int n = 2; n <= 20; n++) {
            assertThat(call(create(user) + "/close", user, Map.of()).status).isEqualTo(200);
        }
        assertThat(call("/api/cs/sessions", user, Map.of()).status).isEqualTo(429);
        assertThat(json.readTree(call("/api/cs/sessions", user, null).body).size()).isEqualTo(20);
    }

    private static String randomDigits() {
        return "%08d".formatted(ThreadLocalRandom.current().nextInt(100000000));
    }

    private Reply prompt(String session, String user, String id, String text) throws Exception {
        return call(session + "/messages", user, Map.of("clientMessageId", id, "text", text));
    }

    private CompletableFuture<Reply> pending(String session, String user, String id, String text) {
        return CompletableFuture.supplyAsync(
                () -> {
                    try {
                        return prompt(session, user, id, text);
                    } catch (Exception e) {
                        throw new CompletionException(e);
                    }
                });
    }

    @Test
    void simultaneousResubmissionsCreateOnlyOneTurn() throws Exception {
        String user = login("139" + randomDigits()), path = create(user);
        var gate = new CyclicBarrier(2);
        Callable<Reply> send =
                () -> {
                    gate.await(3, TimeUnit.SECONDS);
                    return prompt(path, user, "same-client-id", "回执");
                };
        var clients = Executors.newFixedThreadPool(2);
        try {
            var first = clients.submit(send);
            var second = clients.submit(send);
            var responses =
                    List.of(first.get(8, TimeUnit.SECONDS), second.get(8, TimeUnit.SECONDS));
            assertThat(responses).anySatisfy(r -> assertThat(r.body).contains("event:done", "回执"));
            assertThat(responses)
                    .allSatisfy(
                            r -> {
                                if (r.status == 409)
                                    assertThat(r.body).contains("CS_TURN_IN_PROGRESS");
                                else {
                                    assertThat(r.status).isEqualTo(200);
                                    assertThat(r.body).contains("event:done", "回执");
                                }
                            });
            var detail = json.readTree(call(path, user, null).body);
            assertThat(detail.path("turns").asInt()).isOne();
            assertThat(detail.path("messages").size()).isEqualTo(2);
            assertThat(agents.slots().get(0).running()).isZero();
        } finally {
            clients.shutdownNow();
        }
    }

    @Test
    void anOccupiedSlotRejectsNewTurnsAndItsDeathReleasesEveryClaim() throws Exception {
        String user = login("139" + randomDigits());
        String first = create(user), second = create(user), third = create(user);
        var waiting = pending(first, user, "first-hold", "#hang");
        var companion = pending(second, user, "second-hold", "#hang");
        await().atMost(Duration.ofSeconds(5)).until(() -> agents.slots().get(0).running() == 2);
        assertThat(prompt(first, user, "first-hold", "#hang").body).contains("CS_TURN_IN_PROGRESS");
        var busy = prompt(third, user, "third-message", "回执");
        assertThat(busy.status).isEqualTo(503);
        assertThat(busy.body).contains("SERVICE_BUSY");
        assertThat(json.readTree(call(third, user, null).body).get("turns").asInt()).isZero();
        call(second + "/handoff", user, Map.of("reason", "人工处理"));
        assertThat(companion.get(4, TimeUnit.SECONDS).body).contains("CANCELLED");
        assertThat(prompt(third, user, "third-message", "#crash").body).contains("AGENT_CRASHED");
        assertThat(waiting.get(4, TimeUnit.SECONDS).body).contains("AGENT_CRASHED");
        ready();
        assertThat(prompt(first, user, "after-restart", "已恢复").body).contains("已恢复", "event:done");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void retirementFreezesBothTurnResultsForReplayAndScoring(
            boolean companionExpired, @org.junit.jupiter.api.io.TempDir Path output)
            throws Exception {
        String user = login("139" + randomDigits()), first = create(user), second = create(user);
        var firstTimer = new CountDownLatch(1);
        var secondTimer = new CountDownLatch(1);
        var armed = new java.util.concurrent.atomic.AtomicBoolean();
        doAnswer(
                        call -> {
                            if (!Thread.currentThread().getName().equals("cs-turn"))
                                return call.callRealMethod();
                            if (armed.compareAndSet(false, true)) {
                                firstTimer.countDown();
                                assertThat(secondTimer.await(6, TimeUnit.SECONDS)).isTrue();
                                return Duration.ofSeconds(2);
                            }
                            secondTimer.countDown();
                            return Duration.ofMillis(companionExpired ? 2400 : 3500);
                        })
                .when(csConfig)
                .turnTimeout();
        var timedOut = pending(first, user, "timed-out-owner", "#slow-retirement");
        assertThat(firstTimer.await(5, TimeUnit.SECONDS)).isTrue();
        var companion = pending(second, user, "companion-message", "#hang-hard");
        await().atMost(Duration.ofSeconds(4)).until(() -> agents.slots().get(0).running() == 2);
        var snapshots = new ArrayList<com.fasterxml.jackson.databind.JsonNode>();
        var replies =
                List.of(timedOut.get(10, TimeUnit.SECONDS), companion.get(4, TimeUnit.SECONDS));
        for (int i = 0; i < replies.size(); i++) {
            String status = i == 0 || companionExpired ? "CANCELLED" : "FAILED";
            String code = i == 0 || companionExpired ? "TURN_TIMEOUT" : "AGENT_CRASHED";
            String path = i == 0 ? first : second;
            String body = replies.get(i).body;
            assertThat(body.lines().filter("event:done"::equals).count()).isOne();
            assertThat(body).contains(code, status);
            var detail = json.readTree(call(path, user, null).body);
            assertThat(detail.path("turnState").asText()).isEqualTo("IDLE");
            var messages = detail.path("messages");
            assertThat(messages.size()).isEqualTo(2);
            assertThat(messages.get(1).path("role").asText()).isEqualTo("ASSISTANT");
            assertThat(messages.get(1).path("result").asText()).isEqualTo(status);
            assertThat(messages.get(1).path("errorCode").asText()).isEqualTo(code);
            snapshots.add(detail);
        }
        ready();
        var retried = create(user);
        assertThat(prompt(retried, user, "new-attempt", "已恢复").body).contains("已恢复");
        snapshots.add(json.readTree(call(retried, user, null).body));
        var scoring =
                new ProcessBuilder(
                                "python3",
                                "-B",
                                "src/test/python/cs_recovery_score.py",
                                output.resolve("results.jsonl").toString())
                        .redirectErrorStream(true)
                        .start();
        try {
            try (var input = scoring.getOutputStream()) {
                input.write(json.writeValueAsBytes(snapshots));
            }
            assertThat(scoring.waitFor(8, TimeUnit.SECONDS)).isTrue();
            assertThat(scoring.exitValue())
                    .as(new String(scoring.getInputStream().readAllBytes(), StandardCharsets.UTF_8))
                    .isZero();
        } finally {
            scoring.destroy();
        }
    }

    @Test
    void timedOutProcessAndPreviousBlockDoNotAffectLaterTurns() throws Exception {
        String user = login("139" + randomDigits()), session = create(user);
        assertThat(prompt(session, user, "blocked-turn", "#blocked STEP_LIMIT").body)
                .contains("BLOCKED", "STEP_LIMIT");
        assertThat(prompt(session, user, "next-turn", "第二轮回执").body)
                .contains("第二轮回执", "\"OK\"")
                .doesNotContain("STEP_LIMIT");
        assertThat(prompt(session, user, "timed-out", "#hang-hard").body)
                .contains("CANCELLED", "TURN_TIMEOUT");
        ready();
        assertThat(prompt(session, user, "new-process", "恢复回执").body).contains("恢复回执", "\"OK\"");
    }

    @Test
    void evictionAndResumeErrorsKeepTheTurnCountAndCloseLostSessions() throws Exception {
        String user = login("139" + randomDigits()),
                first = create(user),
                second = create(user),
                third = create(user);
        assertThat(prompt(first, user, "lease-fault", "#resume ownership unavailable").body)
                .contains("已接收");
        assertThat(prompt(second, user, "not-resumable", "#resume not resumable").body)
                .contains("已接收");
        assertThat(prompt(third, user, "evict-first", "第三个会话").body).contains("第三个会话");
        assertThat(prompt(first, user, "resume-rejected", "重试").status).isEqualTo(503);
        assertThat(json.readTree(call(first, user, null).body).get("turns").asInt()).isOne();
        assertThat(prompt(second, user, "lost-session", "重试").body).contains("CS_SESSION_LOST");
        assertThat(json.readTree(call(second, user, null).body).get("closeReason").asText())
                .isEqualTo("LOST");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {
                "first-retry",
                "first-disconnect",
                "first-timeout",
                "thinking-resumed",
                "idle-timeout"
            })
    void relayTimesFirstByteAndIdleGapsIndependentlyOfDownstreamKeepalives(String mode)
            throws Exception {
        String user = login("139" + randomDigits()),
                path = create(user),
                no = path.substring(path.lastIndexOf('/') + 1);
        var held = pending(path, user, "timing-hold", "#hang");
        var release = new CountDownLatch(1);
        var seen = new java.util.concurrent.atomic.AtomicInteger();
        var firstBill = new java.util.concurrent.atomic.AtomicReference<Map<String, Object>>();
        try {
            await().atMost(Duration.ofSeconds(4))
                    .until(
                            () ->
                                    json.readTree(call(path, user, null).body)
                                            .path("turnState")
                                            .asText()
                                            .equals("RUNNING"));
            String id =
                    db.queryForObject(
                            "SELECT dsh_session_id FROM fd_cs_session WHERE session_no=?",
                            String.class,
                            no);
            scripted.set(
                    exchange -> {
                        int request = seen.incrementAndGet();
                        try {
                            if (mode.equals("first-disconnect")) {
                                if (request == 1)
                                    return; // The handler has read the full request before
                                // dispatching here.
                                firstBill.set(
                                        db.queryForMap(
                                                "SELECT attempts,cost_micro_yuan,cost_estimated"
                                                    + " FROM fd_ai_call WHERE call_key=?",
                                                "CS:" + no + ":1:1"));
                            }
                            if (mode.equals("first-timeout")
                                    || (mode.equals("first-retry") && request == 1)) {
                                release.await(4, TimeUnit.SECONDS);
                                return;
                            }
                            exchange.sendResponseHeaders(200, 0);
                            var out = exchange.getResponseBody();
                            if (mode.startsWith("first-")) {
                                out.write(NORMAL.getBytes(StandardCharsets.UTF_8));
                                return;
                            }
                            int content = NORMAL.indexOf("data: {\"type\":\"content_block_start\"");
                            String start = NORMAL.substring(0, content);
                            String thinking =
                                    "data:"
                                        + " {\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"thinking\",\"thinking\":\"\"}}\n\n";
                            out.write((start + thinking).getBytes(StandardCharsets.UTF_8));
                            out.flush();
                            if (mode.equals("idle-timeout")) {
                                release.await(4, TimeUnit.SECONDS);
                                return;
                            }
                            release.await(650, TimeUnit.MILLISECONDS);
                            out.write(
                                    ("data: {\"type\":\"content_block_stop\",\"index\":0}\n\n"
                                                    + NORMAL.substring(content)
                                                            .replace("\"index\":0", "\"index\":1"))
                                            .getBytes(StandardCharsets.UTF_8));
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        } finally {
                            exchange.close();
                        }
                    });
            String response =
                    model(
                                    id,
                                    credential.childToken(),
                                    Map.of(
                                            "messages",
                                            List.of(Map.of("role", "user", "content", "本地计时样本")),
                                            "tools",
                                            List.of(),
                                            "fairdrop_position",
                                            Map.of("turn", 1, "step", 1, "promptVersion", "v1")))
                            .body;
            assertThat(response).contains("message_stop");
            var bill =
                    db.queryForMap(
                            "SELECT"
                                + " attempts,status,error_code,cost_estimated,cost_micro_yuan,uncached_input_tokens,output_tokens"
                                + " FROM fd_ai_call WHERE call_key=?",
                            "CS:" + no + ":1:1");
            assertThat(seen.get()).isEqualTo(mode.startsWith("first-") ? 2 : 1);
            assertThat(bill.get("attempts")).isEqualTo(seen.get());
            if (mode.equals("first-disconnect")) {
                assertThat(bill.get("cost_estimated")).isEqualTo(true);
                assertThat(firstBill.get().get("attempts")).isEqualTo(1);
                assertThat(firstBill.get().get("cost_estimated")).isEqualTo(true);
                long firstCharge = ((Number) firstBill.get().get("cost_micro_yuan")).longValue();
                assertThat(firstCharge).isEqualTo(96_000L);
                assertThat(((Number) bill.get("cost_micro_yuan")).longValue())
                        .isEqualTo(firstCharge + 34);
                System.out.println("断线首笔 CS:" + no + ":1:1 " + firstBill.get());
                assertThat(bill.get("uncached_input_tokens")).isEqualTo(5);
                assertThat(bill.get("output_tokens")).isEqualTo(3);
                System.out.println("断线重试账本 CS:" + no + ":1:1 " + bill);
            }
            if (mode.equals("first-retry")
                    || mode.equals("first-disconnect")
                    || mode.equals("thinking-resumed")) {
                assertThat(response).contains("收到").doesNotContain("回答中断");
                assertThat(bill.get("status")).isEqualTo("OK");
            } else if (mode.equals("idle-timeout")) {
                assertThat(response).contains("回答中断").doesNotContain("thinking_delta");
                assertThat(bill.get("error_code")).isEqualTo("STREAM_INTERRUPTED");
            } else {
                assertThat(response).contains("这次没答上来").doesNotContain("收到");
                assertThat(bill.get("status")).isEqualTo("TIMEOUT");
            }
            if (mode.equals("thinking-resumed"))
                assertThat(response.split(":keepalive", -1).length - 1).isGreaterThanOrEqualTo(2);
        } finally {
            release.countDown();
            scripted.set(null);
            call(path + "/handoff", user, Map.of("reason", "已完成计时验证"));
            held.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void aCloseTimeoutRetainsTheAttachmentAndRepeatedFailuresRecycleTheWorker() throws Exception {
        String user = login("139" + randomDigits()),
                path = create(user),
                no = path.substring(path.lastIndexOf('/') + 1);
        assertThat(prompt(path, user, "slow-close", "#close once").body).contains("已接收");
        var session = sessions.session(no).orElseThrow();
        String lookup = "SELECT mcp_token_hash FROM fd_cs_session WHERE id=?";
        String hash = db.queryForObject(lookup, String.class, session.id());
        int before = agents.slots().get(0).sessions();
        agents.detach(session);
        assertThat(agents.slots().get(0).sessions()).isEqualTo(before);
        assertThat(sessions.byToken(hash)).isPresent();
        agents.detach(session);
        assertThat(agents.slots().get(0).sessions()).isEqualTo(before - 1);
        assertThat(sessions.byToken(hash)).isEmpty();
        assertThat(prompt(path, user, "repeat-close", "#close repeat").body).contains("已接收");
        String nextHash = db.queryForObject(lookup, String.class, session.id());
        sessions.revoke(session.id(), hash);
        assertThat(sessions.byToken(nextHash)).isPresent();
        long pid = agents.slots().get(0).pid();
        for (int n = 0; n < 3; n++) agents.detach(session);
        await().atMost(Duration.ofSeconds(8))
                .until(
                        () ->
                                agents.slots().get(0).status().equals("UP")
                                        && agents.slots().get(0).pid() != pid);
        assertThat(db.queryForObject(lookup, String.class, session.id())).isNull();
        assertThat(prompt(path, user, "post-close-recovery", "恢复").body).contains("\"OK\"");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {"HTTP_400", "HTTP_422", "INPUT_TOO_LONG"})
    void onlyTheCurrentSessionsExactTurnCanCloseTheConversation(String fatal) throws Exception {
        String owner = login("139" + randomDigits()), path = create(owner), other = create(owner);
        String no = path.substring(path.lastIndexOf('/') + 1),
                otherNo = other.substring(other.lastIndexOf('/') + 1);
        String sql =
                """
INSERT INTO fd_ai_call(call_key,feature,ref_type,ref_key,provider,model,prompt_id,prompt_version,
  prompt_sha256,input_sha256,status,error_code,started_at,finished_at)
VALUES(?,'CS_AGENT','CS_SESSION',?,'fixture','fixture','cs-agent','v1',REPEAT('0',64),REPEAT('1',64),'ERROR',?,NOW(3),NOW(3))
""";
        db.update(sql, "CS:" + otherNo + ":1:1", otherNo, fatal);
        db.update(sql, "CS:" + no + ":10:3", no, fatal);
        for (int turn = 1; turn <= 10; turn++) {
            assertThat(prompt(path, owner, "exact-turn-" + turn, "查询").body).contains("event:done");
            var detail = json.readTree(call(path, owner, null).body);
            assertThat(detail.get("status").asText()).isEqualTo(turn < 10 ? "ACTIVE" : "CLOSED");
            if (turn == 10) assertThat(detail.get("closeReason").asText()).isEqualTo("TOO_LONG");
        }
        assertThat(prompt(path, owner, "after-closure", "查询").status).isEqualTo(409);
        assertThat(json.readTree(call(other, owner, null).body).get("turns").asInt()).isZero();
        assertThat(
                        db.queryForObject(
                                "SELECT COUNT(*) FROM fd_ai_call WHERE ref_key=?",
                                Integer.class,
                                no))
                .isOne();
    }

    @Test
    void connectorsKeepPublicAndInternalRoutesSeparate() throws Exception {
        assertThat(call("/api/cs/status", null, null).body).contains("true");
        assertThat(call("/internal/cs/mcp", null, null).status).isEqualTo(404);
        assertThat(http(internal.port(), "/api/cs/status", null, null).status).isEqualTo(404);
        assertThat(http(internal.port(), "/internal/cs/mcp", null, null).status).isEqualTo(401);
        assertThat(http(internal.port(), "/internal/ai/v1/messages", null, Map.of()).status)
                .isEqualTo(401);
    }

    @Test
    void tooManyOpenSessionsLeaveListUntouched() throws Exception {
        String user = login("138" + randomDigits());
        for (int i = 0; i < 3; i++) create(user);
        assertThat(call("/api/cs/sessions", user, Map.of()).body).contains("CS_TOO_MANY_SESSIONS");
        assertThat(json.readTree(call("/api/cs/sessions", user, null).body).size()).isEqualTo(3);
    }
}
