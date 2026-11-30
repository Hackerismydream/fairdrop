package com.fairdrop.cs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.fairdrop.common.InternalPort;
import com.fairdrop.cs.domain.AgentGateway;
import com.fairdrop.support.IntegrationTestBase;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class CsIntegrationTest extends IntegrationTestBase {
    @DynamicPropertySource
    static void config(DynamicPropertyRegistry registry) {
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
    private final HttpClient http = HttpClient.newHttpClient();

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
