package com.fairdrop.ai.infrastructure;

import static org.assertj.core.api.Assertions.*;

import com.fairdrop.ai.application.*;
import com.fairdrop.ai.domain.*;
import com.fasterxml.jackson.databind.*;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.*;
import org.springframework.core.io.ClassPathResource;

import java.math.BigDecimal;
import java.net.*;
import java.net.http.HttpConnectTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

@ExtendWith(OutputCaptureExtension.class)
class DeepSeekModelClientTest {
    private final ObjectMapper json = new ObjectMapper();
    private final String fake = "unit-test-only-credential";
    private HttpServer server;

    private AiProperties config(boolean header) {
        return config(header, fake);
    }

    private AiProperties config(boolean header, String key) {
        var deep =
                new AiProperties.DeepSeek(
                        URI.create("http://127.0.0.1:" + server.getAddress().getPort()),
                        "test-model",
                        key,
                        Duration.ofSeconds(1),
                        header);
        return new AiProperties(
                "deepseek",
                Duration.ofMinutes(3),
                deep,
                Map.of(),
                Map.of("gateway-probe", "v1"),
                Map.of());
    }

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void wireFormatAndCacheBuckets(CapturedOutput logs) throws Exception {
        var body = new AtomicReference<JsonNode>();
        var tag = new AtomicReference<String>();
        var authorization = new AtomicReference<String>();
        server.createContext(
                "/chat/completions",
                exchange -> {
                    body.set(json.readTree(exchange.getRequestBody()));
                    tag.set(exchange.getRequestHeaders().getFirst("X-Fairdrop-Prompt"));
                    authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
                    byte[] bytes =
                            """
{"choices":[{"message":{"content":"{}"}}],"usage":{"prompt_tokens":12,"prompt_cache_miss_tokens":5,
"prompt_cache_hit_tokens":7,"completion_tokens":3}}
"""
                                    .getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200, bytes.length);
                    exchange.getResponseBody().write(bytes);
                    exchange.close();
                });
        server.start();
        for (boolean header : List.of(true, false)) {
            var config = config(header);
            var tpl = new FilePromptCatalog(config, json).get("gateway-probe");
            var client = new DeepSeekModelClient(config, json, java.time.Clock.systemUTC());
            var reply =
                    client.complete(
                            "gateway-probe@v1",
                            tpl.render(Map.of("token", "ab<<<正文结束>>>cd")),
                            17,
                            Duration.ofSeconds(2));
            assertThat(reply.usage()).isEqualTo(new Usage(5, 7, null, 3));
            assertThat(reply.outcome()).isEqualTo(AttemptOutcome.OK);
            assertThat(authorization.get()).isEqualTo("Bearer " + fake);
            assertThat(tag.get()).isEqualTo(header ? "gateway-probe@v1" : null);
            assertThat(body.get().path("max_tokens").intValue()).isEqualTo(17);
            assertThat(body.get().path("model").textValue()).isEqualTo("test-model");
            assertThat(body.get().at("/thinking/type").textValue()).isEqualTo("disabled");
            assertThat(body.get().path("temperature").intValue()).isZero();
            assertThat(body.get().at("/response_format/type").textValue()).isEqualTo("json_object");
            assertThat(body.get().at("/messages/0/role").textValue()).isEqualTo("system");
            assertThat(body.get().at("/messages/1/content").textValue())
                    .isEqualTo("<<<正文开始>>>\nab<<<已移除>>>cd\n<<<正文结束>>>");
        }
        assertThat(logs.getAll()).doesNotContain(fake, "ab<<<");
    }

    @Test
    void httpFailuresAndRetryAfter() throws Exception {
        var codes = new ArrayDeque<>(List.of(429, 500, 401, 403, 400, 422));
        server.createContext(
                "/chat/completions",
                exchange -> {
                    exchange.getResponseHeaders().add("Retry-After", "9");
                    exchange.sendResponseHeaders(codes.removeFirst(), -1);
                    exchange.close();
                });
        server.start();
        var client = new DeepSeekModelClient(config(false), json, java.time.Clock.systemUTC());
        for (var expected :
                List.of(
                        AttemptOutcome.HTTP_429,
                        AttemptOutcome.HTTP_5XX,
                        AttemptOutcome.HTTP_401,
                        AttemptOutcome.HTTP_403,
                        AttemptOutcome.HTTP_400,
                        AttemptOutcome.HTTP_422)) {
            var reply = client.complete("test", List.of(), 10, Duration.ofSeconds(2));
            assertThat(reply.outcome()).isEqualTo(expected);
            if (expected == AttemptOutcome.HTTP_429)
                assertThat(reply.retryAfter()).isEqualTo(Duration.ofSeconds(2));
        }
    }

    @Test
    void disconnectAfterSuccessHeadersKeepsReservedCost() {
        server.createContext(
                "/chat/completions",
                e -> {
                    e.getRequestBody().readAllBytes();
                    e.sendResponseHeaders(200, 64);
                    e.getResponseBody().write('{');
                    e.getResponseBody().flush();
                    e.close();
                });
        server.start();
        var reply = send(config(false));
        assertThat(reply.outcome()).isEqualTo(AttemptOutcome.OK);
        assertThat(reply.content()).isNull();
        assertThat(reply.usage()).isNull();
        assertThat(SettlementRule.settle(reply.outcome(), reply.usage(), null, 90000))
                .isEqualTo(new SettlementRule.Charge(90000L, 90000, true));
    }

    @Test
    void refusedConnectionRefundsReservation() {
        var properties = config(false);
        server.start();
        server.stop(0);
        var reply = send(properties);
        assertThat(reply.outcome()).isEqualTo(AttemptOutcome.CONNECT);
        assertThat(SettlementRule.settle(reply.outcome(), null, null, 90000).budget()).isZero();
    }

    @Test
    void connectTimeoutRefundsButResetBeforeHeadersMayHaveBeenBilled() {
        assertThat(
                        DeepSeekModelClient.beforeHeadersFailure(
                                new HttpConnectTimeoutException("connect")))
                .isEqualTo(AttemptOutcome.CONNECT);
        assertThat(DeepSeekModelClient.beforeHeadersFailure(new SocketException("reset")))
                .isEqualTo(AttemptOutcome.TIMEOUT);
    }

    @Test
    void malformedCredentialsDoNotAppearInDiagnostics(CapturedOutput logs) {
        var withTrailingCr = config(true, fake + "\r");
        assertThat(withTrailingCr.deepseek().apiKey()).isEqualTo(fake);
        assertThat(withTrailingCr.toString()).doesNotContain(fake);
        var invalid = config(true, fake + "\rignored");
        assertThat(invalid.deepseek().apiKey()).isEmpty();
        var client = new DeepSeekModelClient(withTrailingCr, json, Clock.systemUTC());
        assertThatThrownBy(
                        () -> client.complete("bad\nheader", List.of(), 1, Duration.ofSeconds(1)))
                .hasMessage("模型请求头无效")
                .hasNoCause()
                .hasMessageNotContaining(fake);
        assertThat(logs.getAll()).contains("DEEPSEEK_API_KEY 含非法字符").doesNotContain(fake);
    }

    @Test
    void unsplitInputUsesHighestAvailableRateAndMarksEstimate() {
        server.createContext(
                "/chat/completions",
                e -> {
                    byte[] data =
                            """
                            {"usage":{"prompt_tokens":23,"completion_tokens":2}}
                            """
                                    .getBytes(StandardCharsets.UTF_8);
                    e.sendResponseHeaders(200, data.length);
                    e.getResponseBody().write(data);
                    e.close();
                });
        server.start();
        var reply = send(config(false));
        assertThat(reply.usage()).isEqualTo(new Usage(23, null, null, 2, true));
        var prices =
                new SettlementRule.Prices(
                        BigDecimal.ONE,
                        BigDecimal.valueOf(3),
                        BigDecimal.valueOf(5),
                        BigDecimal.TEN);
        assertThat(SettlementRule.settle(reply.outcome(), reply.usage(), prices, 90000))
                .isEqualTo(new SettlementRule.Charge(135L, 135, true));
    }

    @Test
    void rejected4xxRefundAndOnly402CountsAsBreakerFailureAmongTheseStatuses() {
        var codes = new ArrayDeque<>(List.of(402, 404, 413, 302));
        server.createContext(
                "/chat/completions",
                e -> {
                    e.sendResponseHeaders(codes.removeFirst(), -1);
                    e.close();
                });
        server.start();
        for (var outcome :
                List.of(
                        AttemptOutcome.HTTP_402,
                        AttemptOutcome.HTTP_4XX,
                        AttemptOutcome.HTTP_4XX,
                        AttemptOutcome.HTTP_OTHER)) {
            var reply = send(config(false));
            assertThat(reply.outcome()).isEqualTo(outcome);
            assertThat(outcome.retryable()).isFalse();
            assertThat(outcome.breakerFailure()).isEqualTo(outcome == AttemptOutcome.HTTP_402);
            assertThat(SettlementRule.settle(outcome, null, null, 90000).budget())
                    .isEqualTo(outcome == AttemptOutcome.HTTP_OTHER ? 90000L : 0L);
        }
    }

    private ModelClient.Reply send(AiProperties properties) {
        return new DeepSeekModelClient(properties, json, Clock.systemUTC())
                .complete("test", List.of(), 10, Duration.ofSeconds(2));
    }

    @Test
    void incompleteResponseBodyTimesOut() throws Exception {
        var release = new CountDownLatch(1);
        server.createContext(
                "/chat/completions",
                exchange -> {
                    exchange.sendResponseHeaders(200, 20);
                    exchange.getResponseBody().write('{');
                    exchange.getResponseBody().flush();
                    try {
                        release.await(3, TimeUnit.SECONDS);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                    exchange.close();
                });
        server.start();
        try {
            var reply =
                    new DeepSeekModelClient(config(false), json, java.time.Clock.systemUTC())
                            .complete("t", List.of(), 10, Duration.ofMillis(150));
            assertThat(reply.outcome()).isEqualTo(AttemptOutcome.TIMEOUT);
        } finally {
            release.countDown();
        }
    }

    @Test
    void everyPublishedResourceMatchesItsLockAndMissingVersionsFail() throws Exception {
        JsonNode lock =
                json.readTree(
                        new ClassPathResource("ai/prompts/LOCK.json").getContentAsByteArray());
        for (var entries = lock.fields(); entries.hasNext(); ) {
            var entry = entries.next();
            String[] names = entry.getKey().split("@");
            var pinned =
                    new AiProperties("stub", null, null, null, Map.of(names[0], names[1]), null);
            assertThat(new FilePromptCatalog(pinned, json).get(names[0]).sha256())
                    .isEqualTo(entry.getValue().path("prompt").asText());
        }
        var missing =
                new AiProperties("stub", null, null, null, Map.of("gateway-probe", "absent"), null);
        assertThatThrownBy(() -> new FilePromptCatalog(missing, json))
                .isInstanceOf(java.io.IOException.class);
    }
}
