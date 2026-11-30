package fairdrop.spike;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;

final class AcpClient implements AutoCloseable {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String TOOL = "mcp__fairdrop__get_drop_status";
    private final Path workspace;
    private final Process process;
    private final String credential;
    private final BufferedReader reader;
    private final BufferedWriter writer;
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
    private final Set<String> allowedCalls = new HashSet<>();
    private final StringBuilder answer = new StringBuilder();
    private int sequence;
    private String session;
    private boolean completed;
    private boolean approved;

    AcpClient(Path executable) throws IOException {
        // run.sh provides a fresh directory for session files and removes it on exit.
        this(executable, Path.of(Objects.requireNonNull(System.getenv("SPIKE_TMP"))),
                Map.of("DEEPSEEK_API_KEY", Objects.requireNonNull(System.getenv("DEEPSEEK_API_KEY"))));
    }

    AcpClient(Path executable, Path sandbox, Map<String, String> providerEnv) throws IOException {
        credential = providerEnv.get("DEEPSEEK_API_KEY");
        workspace = Files.createDirectory(sandbox.resolve("workspace")).toRealPath();
        var builder = new ProcessBuilder(executable.toString(), "--profile", "acp")
                .directory(workspace.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD);
        var env = builder.environment();
        env.keySet().retainAll(Set.of("PATH", "LANG", "TMPDIR", "SSL_CERT_FILE", "NODE_EXTRA_CA_CERTS"));
        env.putAll(providerEnv);
        env.put("HOME", sandbox.toString());
        env.put("DSH_HOME", sandbox.resolve("dsh").toString());
        env.put("DSH_TELEMETRY_DISABLED", "1");
        process = builder.start();
        reader = process.inputReader(StandardCharsets.UTF_8);
        writer = process.outputWriter(StandardCharsets.UTF_8);
        timer.schedule(this::terminate, 180, TimeUnit.SECONDS);
    }

    void open(int port) throws IOException {
        var init = request("initialize", Map.of("protocolVersion", 1, "clientCapabilities", Map.of()));
        if (init.path("protocolVersion").asInt() != 1 || !init.at("/agentCapabilities/mcpCapabilities/http").asBoolean()) {
            throw new IOException("ACP v1 with MCP over HTTP is required");
        }
        System.out.println("ACP initialize OK (v1, MCP HTTP)");
        var mcp = Map.of("type", "http", "name", "fairdrop", "url", "http://127.0.0.1:" + port + "/mcp",
                "headers", List.of());
        var created = request("session/new", Map.of("cwd", workspace.toString(), "mcpServers", List.of(mcp)));
        session = created.path("sessionId").asText();
        if (session.isBlank()) throw new IOException("Missing sessionId");
        for (var option : created.path("configOptions")) {
            if ("model".equals(option.path("id").asText())) {
                System.out.println("ACP session/new model: " + option.path("currentValue").asText());
            }
        }
    }

    JsonNode prompt(String text) throws IOException {
        answer.setLength(0);
        return request("session/prompt", Map.of("sessionId", session,
                "prompt", List.of(Map.of("type", "text", "text", text))));
    }

    String answerText() { return answer.toString(); }

    void run(int port, DropSpike spike) throws IOException {
        open(port);
        verifyLookup(spike);
        closeSession();
    }

    void verifyLookup(DropSpike spike) throws IOException {
        var result = prompt("Call mcp__fairdrop__get_drop_status once with dropId D-42. Use only this tool. "
                + "Reply with the exact drop ID, status and receipt from its result, separated by spaces.");
        String reply = answerText();
        boolean matched = reply.contains(DropSpike.DROP) && reply.contains(DropSpike.STATUS) && reply.contains(spike.receipt);
        if (!result.path("stopReason").asText().equals("end_turn") || !approved || !completed || spike.calls.get() != 1
                || !matched) {
            throw new IOException("Incomplete turn (stopReason=" + result.path("stopReason").asText()
                    + ", approved=" + approved + ", completed=" + completed + ", MCP calls=" + spike.calls.get() + ", receiptMatched="
                    + matched + ")");
        }
        System.out.println("ACP end_turn, verified answer fields: " + DropSpike.DROP + " " + DropSpike.STATUS + " " + spike.receipt);
    }

    void closeSession() throws IOException {
        request("session/close", Map.of("sessionId", session));
    }

    private JsonNode request(String method, Map<String, ?> params) throws IOException {
        int id = ++sequence;
        send(Map.of("jsonrpc", "2.0", "id", id, "method", method, "params", params));
        for (String line; (line = reader.readLine()) != null;) {
            JsonNode frame = JSON.readTree(line);
            if (frame.has("method")) {
                receive(frame);
            } else if (frame.path("id").isIntegralNumber() && frame.path("id").asInt() == id) {
                if (frame.has("error")) {
                    String message = frame.at("/error/message").asText();
                    if (credential != null && !credential.isEmpty()) message = message.replace(credential, "[redacted]");
                    throw new IOException(method + " RPC " + frame.at("/error/code") + ": " + message);
                }
                return frame.required("result");
            }
        }
        throw new EOFException("dsh closed stdout during " + method);
    }

    private void receive(JsonNode frame) throws IOException {
        JsonNode params = frame.path("params");
        boolean ours = session != null && session.equals(params.path("sessionId").asText());
        if ("session/request_permission".equals(frame.path("method").asText()) && frame.has("id")) {
            // dsh sends just a call ID. Only approve the matching session's preceding read-only tool call.
            boolean allow = ours && allowedCalls.contains(params.at("/toolCall/toolCallId").asText());
            String kind = allow ? "allow_once" : "reject_once";
            var outcome = JSON.createObjectNode().put("outcome", "cancelled");
            for (var option : params.path("options")) {
                if (kind.equals(option.path("kind").asText())) {
                    outcome.put("outcome", "selected").put("optionId", option.path("optionId").asText());
                    if (allow) approved = true;
                    break;
                }
            }
            send(Map.of("jsonrpc", "2.0", "id", frame.get("id"), "result", Map.of("outcome", outcome)));
            System.out.println("ACP permission: " + outcome.path("outcome").asText() + " " + kind);
        } else if (frame.has("id")) {
            send(Map.of("jsonrpc", "2.0", "id", frame.get("id"),
                    "error", Map.of("code", -32601, "message", "Method not found")));
        } else if (ours && "session/update".equals(frame.path("method").asText())) {
            var update = params.path("update");
            var callId = update.path("toolCallId").asText();
            switch (update.path("sessionUpdate").asText()) {
                case "tool_call" -> {
                    if (!callId.isBlank() && TOOL.equals(update.path("title").asText())
                            && JSON.valueToTree(Map.of("dropId", DropSpike.DROP)).equals(update.path("rawInput"))) {
                        allowedCalls.add(callId);
                        System.out.println("ACP tool_call " + TOOL);
                    }
                }
                case "tool_call_update" -> {
                    String status = update.path("status").asText();
                    if ("completed".equals(status) && allowedCalls.remove(callId)) {
                        completed = true;
                        System.out.println("ACP tool_call_update completed");
                    } else if ("failed".equals(status)) {
                        allowedCalls.remove(callId);
                    }
                }
                case "agent_message_chunk" -> answer.append(update.at("/content/text").asText());
                default -> { }
            }
        }
    }

    private void send(Map<String, ?> frame) throws IOException {
        writer.write(JSON.writeValueAsString(frame));
        writer.newLine();
        writer.flush();
    }

    private void terminate() {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
    }

    @Override
    public void close() throws IOException {
        try {
            writer.close();
            if (!process.waitFor(3, TimeUnit.SECONDS)) terminate();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            terminate();
            timer.shutdownNow();
            reader.close();
        }
    }
}
