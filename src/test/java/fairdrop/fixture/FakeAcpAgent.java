package fairdrop.fixture;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;

import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;

/** ACP peer for business-boundary tests. MCP requests go through the actual loopback servlet. */
public class FakeAcpAgent {
    private static final Set<String> EXPECTED_TOOLS =
            Set.of(
                    "list_drops",
                    "get_drop_rules",
                    "get_my_registration",
                    "list_my_registrations",
                    "get_my_draw",
                    "get_my_orders",
                    "request_forfeit",
                    "get_fcfs_status");

    private final ObjectMapper json = new ObjectMapper();
    // ACP 约定 UTF-8。System.out 的编码跟着 locale 走，而客服进程的环境变量是清空过的：
    // Linux 上没有 LANG 就是 ASCII，中文会变成问号
    private final PrintStream rpc =
            new PrintStream(new FileOutputStream(FileDescriptor.out), false, StandardCharsets.UTF_8);
    private final Map<String, McpSyncClient> clients = new HashMap<>();
    private final Map<String, JsonNode> hanging = new HashMap<>();
    private final Map<String, String> closeFaults = new HashMap<>();
    private final Map<String, String> resumeFaults = new HashMap<>();
    private final Map<String, JsonNode> permission = new HashMap<>();

    public static void main(String[] args) throws Exception {
        var peer = new FakeAcpAgent();
        System.setOut(System.err);
        try (var reader =
                new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            for (String line; (line = reader.readLine()) != null; ) {
                var request = peer.json.readTree(line);
                try {
                    peer.receive(request);
                } catch (Exception e) {
                    if (request.has("id"))
                        peer.write(
                                Map.of(
                                        "id",
                                        request.get("id"),
                                        "error",
                                        Map.of(
                                                "code",
                                                -32603,
                                                "message",
                                                "fixture operation failed")));
                }
            }
        }
    }

    void write(Map<String, Object> payload) throws IOException {
        var message = new HashMap<>(payload);
        message.put("jsonrpc", "2.0");
        rpc.println(json.writeValueAsString(message));
        rpc.flush();
    }

    void result(JsonNode request, Object value) throws IOException {
        write(Map.of("id", request.get("id"), "result", value));
    }

    void update(String id, Map<String, Object> event) throws IOException {
        write(
                Map.of(
                        "method",
                        "session/update",
                        "params",
                        Map.of("sessionId", id, "update", event)));
    }

    void answer(JsonNode request, String text, String stop) throws IOException {
        update(
                request.at("/params/sessionId").asText(),
                Map.of(
                        "sessionUpdate",
                        "agent_message_chunk",
                        "content",
                        Map.of("type", "text", "text", text)));
        result(request, Map.of("stopReason", stop));
    }

    void receive(JsonNode request) throws Exception {
        var p = request.path("params");
        String id = p.path("sessionId").asText(), method = request.path("method").asText();
        switch (method) {
            case "initialize" ->
                    result(
                            request,
                            Map.of(
                                    "protocolVersion",
                                    1,
                                    "agentCapabilities",
                                    Map.of(
                                            "sessionCapabilities",
                                            Map.of("resume", Map.of(), "close", Map.of()))));
            case "session/new", "session/resume" -> {
                if (method.equals("session/resume") && resumeFaults.containsKey(id)) {
                    write(
                            Map.of(
                                    "id",
                                    request.get("id"),
                                    "error",
                                    Map.of("code", -32000, "message", resumeFaults.remove(id))));
                    return;
                }
                var mcp = p.required("mcpServers").required(0);
                var url = URI.create(mcp.required("url").asText());
                if (!"127.0.0.1".equals(url.getHost())) throw new IllegalArgumentException();
                var transport =
                        HttpClientStreamableHttpTransport.builder(
                                        "http://127.0.0.1:" + url.getPort())
                                .endpoint(url.getPath())
                                .customizeRequest(
                                        r ->
                                                r.header(
                                                        "Authorization",
                                                        mcp.at("/headers/0/value").asText()))
                                .build();
                var client =
                        McpClient.sync(transport).requestTimeout(Duration.ofSeconds(4)).build();
                try {
                    client.initialize();
                    var names =
                            client.listTools().tools().stream().map(McpSchema.Tool::name).toList();
                    if (names.size() != EXPECTED_TOOLS.size()
                            || !EXPECTED_TOOLS.equals(Set.copyOf(names))) {
                        throw new IOException("MCP 工具清单与客服协议不符");
                    }
                    if (id.isEmpty()) id = UUID.randomUUID().toString();
                    clients.put(id, client);
                    result(request, Map.of("sessionId", id));
                } catch (Exception failure) {
                    client.close();
                    throw failure;
                }
            }
            case "session/close" -> {
                var fault = closeFaults.get(id);
                if ("once".equals(fault)) {
                    closeFaults.remove(id);
                    return;
                }
                if ("repeat".equals(fault)) {
                    write(
                            Map.of(
                                    "id",
                                    request.get("id"),
                                    "error",
                                    Map.of("code", -32000, "message", "close unavailable")));
                    return;
                }
                var client = clients.remove(id);
                if (client != null) client.close();
                result(request, Map.of());
            }
            case "session/cancel" -> {
                var pending = hanging.remove(id);
                if (pending != null) result(pending, Map.of("stopReason", "cancelled"));
            }
            case "session/prompt" -> {
                String text = p.at("/prompt/0/text").asText();
                if (text.equals("#slow-retirement")) {
                    // Keep stdio open across the companion's deadline after TERM.
                    Runtime.getRuntime()
                            .addShutdownHook(
                                    new Thread(
                                            () -> {
                                                try {
                                                    Thread.sleep(1700);
                                                } catch (InterruptedException ignored) {
                                                    Thread.currentThread().interrupt();
                                                }
                                            }));
                    return;
                }
                if (text.equals("#hang-hard")) return;
                if (text.equals("#crash")) {
                    System.exit(31);
                    return;
                }
                if (text.startsWith("#close ")) {
                    closeFaults.put(id, text.substring(7));
                    answer(request, "已接收", "end_turn");
                } else if (text.startsWith("#resume ")) {
                    resumeFaults.put(id, text.substring(8));
                    answer(request, "已接收", "end_turn");
                } else if (text.equals("#blocked STEP_LIMIT")) {
                    var env = System.getenv();
                    String url =
                            "jdbc:mysql://"
                                    + env.get("FAIRDROP_CS_DB_HOST")
                                    + ":"
                                    + env.get("FAIRDROP_CS_DB_PORT")
                                    + "/"
                                    + env.get("FAIRDROP_CS_DB_NAME");
                    com.fairdrop.support.DisposableTestInstance.requireChildDatabase(url);
                    try (var conn =
                                    java.sql.DriverManager.getConnection(
                                            url,
                                            env.get("FAIRDROP_CS_DB_USER"),
                                            env.get("FAIRDROP_CS_DB_PASSWORD"));
                            var sql =
                                    conn.prepareStatement(
                                            "INSERT INTO"
                                                + " fd_cs_turn_stat(dsh_session_id,kind,plugin_turn,steps,blocked_reason,started_at)"
                                                + " VALUES(?,'BLOCK',1,7,'STEP_LIMIT',NOW(6))")) {
                        sql.setString(1, id);
                        sql.executeUpdate();
                    }
                    result(request, Map.of("stopReason", "end_turn"));
                } else if (text.equals("等待取消") || text.equals("#hang")) {
                    hanging.put(id, request);
                } else if (text.startsWith("#permission ")) {
                    String name = text.substring("#permission ".length());
                    String key = UUID.randomUUID().toString();
                    var options =
                            name.equals("无选项")
                                    ? List.of()
                                    : List.of(
                                            Map.of("kind", "allow_once", "optionId", "allow_once"),
                                            Map.of(
                                                    "kind",
                                                    "reject_once",
                                                    "optionId",
                                                    "reject_once"));
                    update(
                            id,
                            Map.of("sessionUpdate", "tool_call", "toolCallId", key, "title", name));
                    permission.put(key, request);
                    write(
                            Map.of(
                                    "id",
                                    key,
                                    "method",
                                    "session/request_permission",
                                    "params",
                                    Map.of(
                                            "sessionId",
                                            id,
                                            "toolCall",
                                            Map.of("toolCallId", key),
                                            "options",
                                            options)));
                } else if (text.equals("查我的订单")) {
                    var called =
                            clients.get(id)
                                    .callTool(
                                            new McpSchema.CallToolRequest(
                                                    "get_my_orders", Map.of()));
                    answer(
                            request,
                            ((McpSchema.TextContent) called.content().get(0)).text(),
                            "end_turn");
                } else if (text.equals("检查运行环境")) {
                    var allowed =
                            Set.of(
                                    "PATH",
                                    "HOME",
                                    "DSH_HOME",
                                    "TZ",
                                    "DSH_TELEMETRY_DISABLED",
                                    "DEEPSEEK_BASE_URL",
                                    "DEEPSEEK_API_KEY",
                                    "FAIRDROP_CS_JAVA_PID",
                                    "FAIRDROP_CS_PROCESS_ID",
                                    "FAIRDROP_CS_DB_HOST",
                                    "FAIRDROP_CS_DB_PORT",
                                    "FAIRDROP_CS_DB_NAME",
                                    "FAIRDROP_CS_DB_USER",
                                    "FAIRDROP_CS_DB_PASSWORD",
                                    "FAIRDROP_CS_LEASE_MS",
                                    "FAIRDROP_CS_LEASE_WAIT_MS",
                                    "FAIRDROP_CS_MAX_STEPS_PER_TURN",
                                    "FAIRDROP_CS_MAX_SESSION_TOKENS",
                                    "FAIRDROP_CS_CACHE_READ_WEIGHT",
                                    "FAIRDROP_CS_PROMPT_VERSION");
                    var actual = new TreeSet<>(System.getenv().keySet());
                    // macOS sets this even for `env -i java`; it is absent in
                    // ProcessBuilder.environment().
                    if (System.getProperty("os.name").startsWith("Mac"))
                        actual.remove("__CF_USER_TEXT_ENCODING");
                    boolean ok =
                            allowed.equals(actual)
                                    && ProcessHandle.current().parent().orElseThrow().pid()
                                            == Long.parseLong(System.getenv("FAIRDROP_CS_JAVA_PID"))
                                    && "1".equals(System.getenv("DSH_TELEMETRY_DISABLED"))
                                    && "fixture-internal".equals(System.getenv("DEEPSEEK_API_KEY"));
                    answer(request, ok ? "隔离正确" : "环境不符", "end_turn");
                } else answer(request, text, text.equals("提前结束") ? "max_tokens" : "end_turn");
            }
            case "" -> {
                var origin = permission.remove(request.path("id").asText());
                if (origin != null)
                    answer(
                            origin,
                            request.at("/result/outcome/optionId")
                                    .asText(request.at("/result/outcome/outcome").asText()),
                            "end_turn");
            }
            default -> throw new IllegalArgumentException();
        }
    }
}
