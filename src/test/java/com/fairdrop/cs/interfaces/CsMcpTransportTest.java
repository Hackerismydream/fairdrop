package com.fairdrop.cs.interfaces;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.fairdrop.cs.application.CsTools;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.*;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

class CsMcpTransportTest {
    static final String INIT =
            """
{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26","clientInfo":{"name":"fixture","version":"1"},"capabilities":{}}}
""";
    static final String READY = "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}";
    static final String CALL =
            """
{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"get_my_orders","arguments":{}}}
""";

    static MockHttpServletResponse request(
            CsMcpTransport t, String hash, String id, String method, String body) throws Exception {
        var req = new MockHttpServletRequest(method, "/internal/cs/mcp");
        req.setServletPath("/internal/cs/mcp");
        req.setAttribute("csTokenHash", hash);
        req.setAsyncSupported(true);
        req.addHeader("Accept", "application/json, text/event-stream");
        req.addHeader("Host", "localhost");
        req.setContentType("application/json");
        if (id != null) req.addHeader("Mcp-Session-Id", id);
        req.setContent(body.getBytes(StandardCharsets.UTF_8));
        var res = new MockHttpServletResponse();
        t.service(req, res);
        return res;
    }

    static String initialize(CsMcpTransport t, String hash) throws Exception {
        t.activate(hash);
        var response = request(t, hash, null, "POST", INIT);
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);
        assertThat(response.getHeader("Mcp-Session-Id")).isNotBlank();
        return response.getHeader("Mcp-Session-Id");
    }

    @Test
    void sessionsRequireTheirInitializingMountForUseAndDelete() throws Exception {
        var t = new CsMcpTransport(System::nanoTime);
        var tools = mock(CsTools.class);
        var server = new McpServletRegistration().csMcp(t, tools, new ObjectMapper());
        try {
            String a = initialize(t, "a"), b = initialize(t, "b");
            assertThat(request(t, "a", a, "POST", READY).getStatus()).isEqualTo(202);
            assertThat(request(t, "b", b, "POST", READY).getStatus()).isEqualTo(202);
            var refused = request(t, "b", a, "POST", CALL);
            assertThat(refused.getStatus()).isEqualTo(403);
            assertThat(refused.getContentAsString()).isEmpty();
            assertThat(request(t, "b", a, "DELETE", "").getStatus()).isEqualTo(403);
            verifyNoInteractions(tools);
            assertThat(request(t, "a", a, "DELETE", "").getStatus()).isEqualTo(200);
            assertThat(request(t, "b", b, "POST", READY).getStatus()).isEqualTo(202);
            t.revoke("b");
            assertThat(request(t, "b", b, "POST", READY).getStatus()).isEqualTo(401);
            String replacement = initialize(t, "new-b");
            assertThat(request(t, "new-b", b, "POST", READY).getStatus()).isEqualTo(404);
            assertThat(request(t, "new-b", replacement, "DELETE", "").getStatus()).isEqualTo(200);
            verifyNoInteractions(tools);
        } finally {
            server.close();
        }
    }

    static Set<Thread> scanners() {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(
                        t ->
                                t.getName().equals("cs-mcp-idle")
                                        || t.getName()
                                                .startsWith(
                                                        "streamable-http-server-transport-session-sweeper"))
                .collect(Collectors.toSet());
    }

    @Test
    void idleTimeResetsOnUseAndEveryScannerCanShutDown() throws Exception {
        var before = scanners();
        for (int i = 0; i < 2; i++) {
            var clock = new AtomicLong();
            var t = new CsMcpTransport(clock::get);
            var server =
                    new McpServletRegistration().csMcp(t, mock(CsTools.class), new ObjectMapper());
            try {
                String a = initialize(t, "a");
                clock.set(Duration.ofMinutes(29).toNanos());
                t.sweep();
                assertThat(request(t, "a", a, "POST", READY).getStatus()).isEqualTo(202);
                clock.set(Duration.ofMinutes(30).toNanos());
                t.sweep();
                clock.set(Duration.ofMinutes(59).toNanos());
                t.sweep();
                assertThat(request(t, "a", a, "POST", READY).getStatus()).isEqualTo(404);
            } finally {
                server.close();
            }
            t.destroy();
            org.awaitility.Awaitility.await()
                    .atMost(Duration.ofSeconds(2))
                    .until(() -> before.containsAll(scanners()));
        }
    }

    private static MockHttpServletRequest listen(String hash, String id) {
        var req = new MockHttpServletRequest("GET", "/internal/cs/mcp");
        req.setServletPath("/internal/cs/mcp");
        req.setAttribute("csTokenHash", hash);
        req.setAsyncSupported(true);
        req.addHeader("Accept", "text/event-stream");
        req.addHeader("Host", "localhost");
        req.addHeader("Mcp-Session-Id", id);
        return req;
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "complete,1,200",
        "complete,29,200",
        "complete,30,404",
        "timeout,29,200",
        "error,29,200",
        "quiet,29,200",
        "quiet,30,404"
    })
    void reconnectUsesTheTimeTheLongStreamActuallyEnded(String ending, int idle, int status)
            throws Exception {
        var clock = new AtomicLong();
        var t = new CsMcpTransport(clock::get);
        var server = new McpServletRegistration().csMcp(t, mock(CsTools.class), new ObjectMapper());
        try {
            var id = initialize(t, "owner");
            assertThat(request(t, "owner", id, "POST", READY).getStatus()).isEqualTo(202);
            var get = listen("owner", id);
            var res = new MockHttpServletResponse();
            t.service(get, res);
            assertThat(res.getStatus()).isEqualTo(200);
            for (int minute = 5; minute <= 40; minute += 5) {
                clock.set(Duration.ofMinutes(minute).toNanos());
                t.sweep();
            }
            var context = (MockAsyncContext) get.getAsyncContext();
            clock.set(Duration.ofMinutes(44).toNanos());
            if (ending.equals("complete")) {
                t.notifyClient(
                                id,
                                "notifications/message",
                                java.util.Map.of("level", "info", "data", "fixture-44"))
                        .block();
                assertThat(res.getContentAsString()).contains("fixture-44");
            }
            if (ending.equals("timeout") || ending.equals("error")) {
                var event = new jakarta.servlet.AsyncEvent(context);
                for (var listener : context.getListeners()) {
                    if (ending.equals("timeout")) listener.onTimeout(event);
                    else listener.onError(event);
                }
            } else context.complete();
            clock.set(Duration.ofMinutes(44 + idle).toNanos());
            t.sweep();
            var again = listen("owner", id);
            var response = new MockHttpServletResponse();
            t.service(again, response);
            assertThat(response.getStatus()).isEqualTo(status);
            if (again.isAsyncStarted()) again.getAsyncContext().complete();
        } finally {
            server.close();
        }
    }
}
