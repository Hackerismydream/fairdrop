package fairdrop.spike;

import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.HttpServletStreamableServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.Bean;

import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

@SpringBootApplication
public class DropSpike {
    static final String DROP = "D-42";
    static final String STATUS = "REGISTRATION_OPEN";
    final String receipt = UUID.randomUUID().toString();
    final AtomicInteger calls = new AtomicInteger();

    public static void main(String[] args) throws Exception {
        if (System.getenv("DEEPSEEK_API_KEY") == null || System.getenv("DEEPSEEK_API_KEY").isBlank()) {
            throw new IllegalArgumentException("DEEPSEEK_API_KEY is required");
        }
        try (var context = new SpringApplicationBuilder(DropSpike.class)
                .properties("spring.main.banner-mode=off", "logging.level.root=WARN")
                .run("--server.address=127.0.0.1", "--server.port=0")) {
            int port = ((ServletWebServerApplicationContext) context).getWebServer().getPort();
            var spike = context.getBean(DropSpike.class);
            try (var acp = new AcpClient(Path.of("node_modules/.bin/dsh").toRealPath())) {
                acp.run(port, spike);
            }
        }
    }

    @Bean
    HttpServletStreamableServerTransportProvider transport() {
        // This one-shot server closes its only session explicitly. SDK 1.1.5's idle-sweep
        // scheduler otherwise keeps a non-daemon thread alive after servlet destruction.
        return HttpServletStreamableServerTransportProvider.builder().mcpEndpoint("/mcp")
                .sessionSweepInterval(null).build();
    }

    @Bean
    ServletRegistrationBean<HttpServletStreamableServerTransportProvider> servlet(
            HttpServletStreamableServerTransportProvider transport) {
        var registration = new ServletRegistrationBean<>(transport, "/mcp");
        registration.setAsyncSupported(true);
        return registration;
    }

    @Bean(destroyMethod = "close")
    McpSyncServer mcpServer(HttpServletStreamableServerTransportProvider transport) {
        var tool = McpSchema.Tool.builder().name("get_drop_status")
                .description("Look up a drop by its dropId and return its status and receipt.")
                .inputSchema(McpJsonDefaults.getMapper(), """
                        {"type":"object","properties":{"dropId":{"type":"string"}},
                         "required":["dropId"],"additionalProperties":false}
                        """).build();
        return McpServer.sync(transport).serverInfo("fairdrop-spike", "1")
                .toolCall(tool, (exchange, request) -> {
                    if (!DROP.equals(request.arguments().get("dropId"))) {
                        return McpSchema.CallToolResult.builder().isError(true).addTextContent("Unknown drop").build();
                    }
                    calls.incrementAndGet();
                    System.out.println("MCP get_drop_status(" + DROP + ") -> " + STATUS);
                    return McpSchema.CallToolResult.builder()
                            .addTextContent(DROP + " " + STATUS + " " + receipt).build();
                }).build();
    }
}
