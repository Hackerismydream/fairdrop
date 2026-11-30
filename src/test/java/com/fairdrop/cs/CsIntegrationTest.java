package com.fairdrop.cs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.fairdrop.common.InternalCredential;
import com.fairdrop.common.InternalPort;
import com.fairdrop.cs.domain.AgentGateway;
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
                    String data =
                            """
data: {"type":"message_start","message":{"id":"test","type":"message","role":"assistant","model":"stub","content":[],"usage":{"input_tokens":5,"output_tokens":0}}}

data: {"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}

data: {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"收到"}}

data: {"type":"content_block_stop","index":0}

data: {"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":3}}

data: {"type":"message_stop"}

""";
                    var bytes = data.getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200, bytes.length);
                    try (var stream = exchange.getResponseBody()) {
                        stream.write(bytes);
                    }
                });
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
        registry.add("fairdrop.internal.enabled", () -> true);
        registry.add("fairdrop.internal.port", () -> 0);
        registry.add(
                "fairdrop.cs.agent.command[0]",
                () -> Path.of(System.getProperty("java.home"), "bin/java").toString());
        registry.add("fairdrop.cs.agent.command[1]", () -> "-cp");
        registry.add(
                "fairdrop.cs.agent.command[2]",
                () ->
                        System.getProperty(
                                "surefire.test.class.path", System.getProperty("java.class.path")));
        registry.add("fairdrop.cs.agent.command[3]", () -> "fairdrop.fixture.FakeAcpAgent");
    }

    @LocalServerPort int port;
    @Autowired InternalPort internal;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate db;
    @Autowired AgentGateway agents;
    @Autowired InternalCredential credential;
    private final HttpClient http = HttpClient.newHttpClient();

    @AfterAll
    static void stopUpstream() {
        if (upstream != null) upstream.stop(0);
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
        assertThat(db.queryForObject("SELECT COUNT(*) FROM fd_cs_action", Integer.class)).isZero();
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
