package fairdrop.spike;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;

import java.io.IOException;
import java.nio.file.*;
import java.util.Map;

import static fairdrop.spike.MessagesStub.*;
import static org.junit.jupiter.api.Assertions.*;

class GatewayTest {
    @ParameterizedTest(name = "{0}")
    @EnumSource(Mode.class)
    void route(Mode mode, @TempDir Path sandbox) throws Exception {
        Path home = Files.createDirectory(sandbox.resolve("dsh"));
        Path results = Path.of(System.getenv("BASEURL_RESULTS"));
        try (var stub = new MessagesStub(mode, results)) {
            Files.copy(Path.of("baseurl/metadata.mjs"), home.resolve("metadata.mjs"));
            Files.copy(Path.of("policy.mjs"), home.resolve("policy.mjs"));
            // Exercise both configuration routes. Even a broken patch can only fall back to loopback.
            String envRoot = mode == Mode.SSE ? stub.root() + "/unused" : stub.root();
            String baseSetting = mode == Mode.SSE ? "    baseURL: " + stub.root() + "/v1\n" : "";
            Files.writeString(home.resolve("cordis.patch.yml"), """
                    - id: llm-deepseek
                      config:
                        retryPolicy:
                          mode: normal
                          backoff: { initialDelayMs: 10, jitterRatio: 0 }
                    """ + (mode == Mode.TIMEOUT ? "    streamIdleTimeoutMs: 500\n" : "") + baseSetting + """
                    - insert:
                        - id: session-stats
                          name: '@deepseek-ai/dsh-session-stats'
                        - id: spike-policy
                          name: './policy.mjs'
                        - id: gateway-position
                          name: './metadata.mjs'
                    """);
            try (var context = new SpringApplicationBuilder(DropSpike.class)
                    .run("--server.address=127.0.0.1", "--server.port=0", "--server.shutdown=immediate",
                            "--spring.main.banner-mode=off", "--logging.level.root=ERROR");
                 var client = new AcpClient(Path.of("node_modules/.bin/dsh").toRealPath(), sandbox,
                         Map.of("DEEPSEEK_BASE_URL", envRoot, "DEEPSEEK_API_KEY", "loopback-fixture"))) {
                int port = ((ServletWebServerApplicationContext) context).getWebServer().getPort();
                var spike = context.getBean(DropSpike.class);
                client.open(port);
                if (mode == Mode.SSE) {
                    client.verifyLookup(spike);
                    var rows = Files.readAllLines(home.resolve("spike-audit.jsonl"));
                    var usage = JSON.readTree(rows.get(rows.size() - 1)).required("tokenUsage");
                    System.out.println("two-step tokenUsage=" + usage);
                    assertEquals(14, usage.required("uncachedInputTokens").asInt());
                    assertEquals(22, usage.required("cacheReadTokens").asInt());
                    assertEquals(3, usage.required("cacheWriteTokens").asInt());
                    assertEquals(10, usage.required("outputTokens").asInt());
                    assertEquals("end_turn", client.prompt("Repeat the last receipt.").path("stopReason").asText());
                    assertTrue(client.answerText().contains(spike.receipt));
                } else if (mode == Mode.FALLBACK) {
                    assertEquals("end_turn", client.prompt("Status?").path("stopReason").asText());
                    assertEquals("Service temporarily unavailable.", client.answerText());
                } else {
                    var failure = assertThrows(IOException.class, () -> client.prompt("Status?"));
                    assertTrue(failure.getMessage().startsWith("session/prompt RPC -32603"), failure::getMessage);
                    var end = JSON.readTree(Files.readString(home.resolve("turn.jsonl")));
                    var code = end.at("/error/code").asText();
                    assertEquals(switch (mode) {
                        case JSON -> "STREAM_CLOSED";
                        case RATE_LIMIT -> "RATE_LIMIT";
                        case SERVER -> "SERVER";
                        case TIMEOUT -> "TIMEOUT";
                        case DISCONNECT -> "TRANSPORT";
                        case CIRCUIT -> "SERVER";
                        default -> throw new AssertionError(mode);
                    }, code);
                    System.out.printf("%s RPC=-32603 stopReason=absent code=%s%n", mode, code);
                }
                assertEquals(mode == Mode.SSE ? 1 : 0, spike.calls.get());
                client.closeSession();
            }
            int expected = switch (mode) {
                case SSE -> 3;
                case RATE_LIMIT, SERVER, TIMEOUT, DISCONNECT -> 6;
                default -> 1;
            };
            assertEquals(expected, stub.requests.size(), () -> mode + " requests");
            String session = stub.requests.get(0).session();
            assertNotNull(session);
            assertFalse(session.isBlank());
            for (int i = 0; i < expected; i++) {
                Request request = stub.requests.get(i);
                JsonNode body = request.body();
                assertEquals(session, request.session());
                assertEquals("/internal/ai/v1/messages", request.path());
                assertTrue(body.required("stream").asBoolean());
                assertEquals("deepseek-v4-flash", body.required("model").asText());
                assertEquals(256_000, body.required("max_tokens").asInt());
                assertTrue(body.path("tools").findValuesAsText("name").contains(TOOL));
                var tools = body.required("tools");
                for (var tool : tools) {
                    if (TOOL.equals(tool.path("name").asText())) {
                        assertEquals("string", tool.at("/input_schema/properties/dropId/type").asText());
                    }
                }
                assertEquals(mode == Mode.SSE && i == 2 ? 2 : 1, body.at("/fairdrop_position/turn").asInt());
                assertEquals(mode == Mode.SSE && i == 1 ? 2 : 1, body.at("/fairdrop_position/step").asInt());
            }
            System.out.println(mode + " requests=" + expected + " MCP=" + (mode == Mode.SSE ? 1 : 0));
        }
    }
}
