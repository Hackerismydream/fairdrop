package com.fairdrop.cs.infrastructure.acp;

import com.fairdrop.cs.application.CsTools;
import com.fairdrop.cs.domain.AgentGateway.Event;
import com.fasterxml.jackson.databind.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

final class AcpConnection implements AutoCloseable {
    private final Process process;
    private final ObjectMapper json;
    private final BufferedWriter writer;
    private final AtomicLong seq = new AtomicLong();
    private final Map<Long, CompletableFuture<JsonNode>> pending = new ConcurrentHashMap<>();
    private final Map<String, Consumer<Event>> listeners = new ConcurrentHashMap<>();
    private final Map<String, Set<String>> permissions = new ConcurrentHashMap<>();
    private volatile boolean closed;
    final CompletableFuture<Void> endOfStream = new CompletableFuture<>();

    AcpConnection(Process process, ObjectMapper json) {
        this.process = process;
        this.json = json;
        writer = process.outputWriter(StandardCharsets.UTF_8);
        var reader = new Thread(this::read, "cs-acp-reader");
        reader.setDaemon(true);
        reader.start();
    }

    void listen(String id, Consumer<Event> handler) {
        listeners.put(id, handler);
        permissions.put(id, ConcurrentHashMap.newKeySet());
    }

    void unlisten(String id) {
        listeners.remove(id);
        permissions.remove(id);
    }

    CompletableFuture<JsonNode> request(String method, Object params) {
        long id = seq.incrementAndGet();
        var result = new CompletableFuture<JsonNode>();
        pending.put(id, result);
        try {
            send(Map.of("jsonrpc", "2.0", "id", id, "method", method, "params", params));
        } catch (IOException e) {
            pending.remove(id);
            result.completeExceptionally(e);
        }
        return result;
    }

    void notify(String method, Object params) {
        try {
            send(Map.of("jsonrpc", "2.0", "method", method, "params", params));
        } catch (IOException ignored) {
            /* Pending prompts receive the EOF from the reader. */
        }
    }

    private synchronized void send(Object msg) throws IOException {
        if (closed) throw new EOFException();
        writer.write(json.writeValueAsString(msg));
        writer.newLine();
        writer.flush();
    }

    private void read() {
        try (var reader = process.inputReader(StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                var msg = json.readTree(line);
                if (msg.has("method")) inbound(msg);
                else {
                    var response = pending.remove(msg.path("id").asLong());
                    if (response == null) continue;
                    if (msg.has("error")) {
                        String error = msg.at("/error/message").asText().toLowerCase(Locale.ROOT);
                        response.completeExceptionally(
                                new IOException(
                                        error.contains("not resumable")
                                                ? "not resumable"
                                                : error.contains("ownership")
                                                        ? "lease unavailable"
                                                        : "ACP error"));
                    } else response.complete(msg.path("result"));
                }
            }
        } catch (Exception ignored) {
            /* End-of-stream invalidates all requests of this process generation. */
        } finally {
            closed = true;
            pending.forEach((id, f) -> f.completeExceptionally(new EOFException()));
            pending.clear();
            endOfStream.complete(null);
        }
    }

    private void inbound(JsonNode msg) throws IOException {
        var p = msg.path("params");
        String id = p.path("sessionId").asText();
        var listener = listeners.get(id);
        var allowed = permissions.get(id);
        String method = msg.path("method").asText();
        if (method.equals("session/request_permission")) {
            String callId = p.at("/toolCall/toolCallId").asText();
            boolean allow = allowed != null && allowed.contains(callId);
            var outcome = json.createObjectNode().put("outcome", "cancelled");
            for (var option : p.path("options"))
                if ((allow ? "allow_once" : "reject_once").equals(option.path("kind").asText())) {
                    outcome.put("outcome", "selected")
                            .put("optionId", option.path("optionId").asText());
                    break;
                }
            send(
                    Map.of(
                            "jsonrpc",
                            "2.0",
                            "id",
                            msg.get("id"),
                            "result",
                            Map.of("outcome", outcome)));
        } else if (method.equals("session/update") && listener != null) {
            var u = p.path("update");
            String callId = u.path("toolCallId").asText();
            switch (u.path("sessionUpdate").asText()) {
                case "agent_message_chunk" -> {
                    if ("text".equals(u.at("/content/type").asText()))
                        listener.accept(
                                new Event(
                                        "delta", u.at("/content/text").asText(), null, null, null));
                }
                case "tool_call" -> {
                    String full = u.path("title").asText();
                    String name =
                            full.startsWith("mcp__fairdrop__")
                                    ? full.substring("mcp__fairdrop__".length())
                                    : "";
                    if (allowed != null && !callId.isBlank() && CsTools.LABELS.containsKey(name)) {
                        allowed.add(callId);
                        listener.accept(new Event("tool", null, callId, name, "running"));
                    }
                }
                case "tool_call_update" -> {
                    String state = u.path("status").asText();
                    if (allowed != null
                            && Set.of("completed", "failed").contains(state)
                            && allowed.remove(callId))
                        listener.accept(
                                new Event(
                                        "tool",
                                        null,
                                        callId,
                                        null,
                                        state.equals("completed") ? "done" : "failed"));
                }
                default -> {}
            }
        } else if (msg.has("id"))
            send(
                    Map.of(
                            "jsonrpc",
                            "2.0",
                            "id",
                            msg.get("id"),
                            "error",
                            Map.of("code", -32601, "message", "Method not found")));
    }

    @Override
    public void close() {
        try {
            writer.close();
        } catch (IOException ignored) {
        }
    }
}
