package fairdrop.spike;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

final class MessagesStub implements AutoCloseable {
    enum Mode { SSE, JSON, RATE_LIMIT, SERVER, TIMEOUT, DISCONNECT, CIRCUIT, FALLBACK }
    record Request(String path, String session, JsonNode body) {}
    static final ObjectMapper JSON = new ObjectMapper();
    static final String TOOL = "mcp__fairdrop__get_drop_status";
    final List<Request> requests = new CopyOnWriteArrayList<>();
    private final HttpServer server;
    private final Path captures;
    private final Mode mode;

    MessagesStub(Mode mode, Path captures) throws IOException {
        this.mode = mode;
        this.captures = Files.createDirectory(captures.resolve(mode.name()));
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
    }

    String root() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/internal/ai";
    }

    private void handle(HttpExchange exchange) throws IOException {
        var raw = exchange.getRequestBody().readAllBytes();
        var headers = new TreeMap<String, List<String>>(String.CASE_INSENSITIVE_ORDER);
        headers.putAll(exchange.getRequestHeaders());
        for (String name : List.of("authorization", "x-api-key", "proxy-authorization", "cookie")) {
            if (headers.containsKey(name)) headers.put(name, List.of("***"));
        }
        var path = exchange.getRequestURI().toASCIIString();
        int index = requests.size() + 1;
        Files.write(captures.resolve(index + ".body.json"), raw);
        JSON.writeValue(captures.resolve(index + ".request.json").toFile(),
                Map.of("method", exchange.getRequestMethod(), "path", path, "headers", headers));
        var body = JSON.readTree(raw);
        requests.add(new Request(path, exchange.getRequestHeaders().getFirst("x-deepseek-harness-session-id"), body));

        switch (mode) {
            case TIMEOUT -> { return; } // Keep the socket open and silent through the adapter's idle deadline.
            case DISCONNECT -> exchange.close(); // Drop before response headers.
            case RATE_LIMIT, SERVER, CIRCUIT -> {
                int status = switch (mode) {
                    case RATE_LIMIT -> 429;
                    case SERVER -> 500;
                    default -> 503;
                };
                if (mode == Mode.CIRCUIT) exchange.getResponseHeaders().set("Retry-After", "60");
                reply(exchange, status, "application/json", JSON.writeValueAsString(Map.of("type", "error",
                        "error", Map.of("type", status == 429 ? "rate_limit_error" : "api_error", "message", mode.name()))));
            }
            case JSON -> reply(exchange, 200, "application/json", JSON.writeValueAsString(Map.of(
                    "id", "msg_fixture", "type", "message", "role", "assistant", "model", body.get("model"),
                    "content", List.of(Map.of("type", "text", "text", "fixture")), "stop_reason", "end_turn",
                    "stop_sequence", "", "usage", Map.of("input_tokens", 7, "output_tokens", 5))));
            case FALLBACK -> reply(exchange, 200, "text/event-stream", stream(body, "Service temporarily unavailable."));
            case SSE -> reply(exchange, 200, "text/event-stream", stream(body, null));
        }
    }

    private static String stream(JsonNode body, String fallback) throws IOException {
        String receipt = null;
        for (JsonNode message : body.path("messages")) {
            for (JsonNode block : message.path("content")) {
                if ("tool_result".equals(block.path("type").asText()) && "lookup".equals(block.path("tool_use_id").asText())) {
                    for (var piece : block.path("content")) {
                        if ("text".equals(piece.path("type").asText())) receipt = piece.path("text").asText();
                    }
                }
            }
        }
        if (fallback != null) receipt = fallback;
        boolean lookup = receipt == null;
        var block = lookup ? Map.of("type", "tool_use", "id", "lookup", "name", TOOL, "input", Map.of())
                : Map.of("type", "text", "text", "");
        var delta = lookup ? Map.of("type", "input_json_delta", "partial_json", "{\"dropId\":\"D-42\"}")
                : Map.of("type", "text_delta", "text", receipt);
        var usage = new HashMap<>(Map.of("input_tokens", 7, "cache_read_input_tokens", 11, "output_tokens", 1));
        if (lookup) usage.put("cache_creation_input_tokens", 3);
        var events = List.of(
                Map.of("type", "message_start", "message", Map.of("id", "msg_fixture", "type", "message",
                        "role", "assistant", "model", body.path("model"), "content", List.of(), "usage", usage)),
                Map.of("type", "content_block_start", "index", 0, "content_block", block),
                Map.of("type", "content_block_delta", "index", 0, "delta", delta),
                Map.of("type", "content_block_stop", "index", 0),
                Map.of("type", "message_delta", "delta", Map.of("stop_reason", lookup ? "tool_use" : "end_turn"),
                        "usage", Map.of("output_tokens", 5)),
                Map.of("type", "message_stop"));
        var sse = new StringBuilder();
        for (var event : events) sse.append("event: ").append(event.get("type")).append("\ndata: ")
                .append(JSON.writeValueAsString(event)).append("\n\n");
        return sse.toString();
    }

    private static void reply(HttpExchange exchange, int status, String type, String body) throws IOException {
        try (exchange) {
            var bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", type);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    public void close() { server.stop(0); }
}
