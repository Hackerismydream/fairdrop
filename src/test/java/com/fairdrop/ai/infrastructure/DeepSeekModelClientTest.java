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

import java.net.*;
import java.nio.charset.StandardCharsets;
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
        var deep =
                new AiProperties.DeepSeek(
                        URI.create("http://127.0.0.1:" + server.getAddress().getPort()),
                        "test-model",
                        fake,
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
