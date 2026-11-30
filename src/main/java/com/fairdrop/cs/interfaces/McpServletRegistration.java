package com.fairdrop.cs.interfaces;

import com.fairdrop.common.*;
import com.fairdrop.cs.application.CsTools;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.server.*;
import io.modelcontextprotocol.server.transport.HttpServletStreamableServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.annotation.*;

import java.time.Duration;
import java.util.*;

@Configuration
@ConditionalOnProperty(name = "fairdrop.cs.enabled", havingValue = "true")
class McpServletRegistration {
    private static final String PATH = "/internal/cs/mcp";

    @Bean
    HttpServletStreamableServerTransportProvider csTransport() {
        return HttpServletStreamableServerTransportProvider.builder()
                .mcpEndpoint(PATH)
                .sessionSweepInterval(Duration.ofMinutes(5))
                .contextExtractor(
                        req ->
                                McpTransportContext.create(
                                        Map.of("hash", req.getAttribute("csTokenHash"))))
                .build();
    }

    @Bean
    ServletRegistrationBean<HttpServletStreamableServerTransportProvider> csServlet(
            HttpServletStreamableServerTransportProvider transport) {
        var registration = new ServletRegistrationBean<>(transport, PATH);
        registration.setAsyncSupported(true);
        return registration;
    }

    @Bean(destroyMethod = "close")
    McpSyncServer csMcp(
            HttpServletStreamableServerTransportProvider transport,
            CsTools tools,
            ObjectMapper json)
            throws Exception {
        var server = McpServer.sync(transport).serverInfo("fairdrop", "1");
        for (var entry : CsTools.LABELS.entrySet()) {
            String name = entry.getKey(), arg = CsTools.parameter(name);
            Map<String, Object> props = new HashMap<>();
            if ("dropId".equals(arg)) props.put(arg, Map.of("type", "integer", "minimum", 1));
            if ("orderNo".equals(arg))
                props.put(arg, Map.of("type", "string", "pattern", "^FD[a-z2-7]{16}$"));
            var schema =
                    Map.of(
                            "type",
                            "object",
                            "properties",
                            props,
                            "required",
                            List.copyOf(props.keySet()),
                            "additionalProperties",
                            false);
            var tool =
                    McpSchema.Tool.builder()
                            .name(name)
                            .description(entry.getValue())
                            .inputSchema(
                                    McpJsonDefaults.getMapper(), json.writeValueAsString(schema))
                            .build();
            server.toolCall(
                    tool,
                    (exchange, request) -> {
                        try {
                            var value =
                                    tools.call(
                                            (String) exchange.transportContext().get("hash"),
                                            name,
                                            request.arguments() == null
                                                    ? Map.of()
                                                    : request.arguments());
                            return McpSchema.CallToolResult.builder()
                                    .addTextContent(json.writeValueAsString(value))
                                    .build();
                        } catch (Exception e) {
                            String msg =
                                    e instanceof BizException b
                                            ? b.getMessage()
                                            : DependencyFailures.classify(e).isPresent()
                                                    ? "系统暂时忙，请稍后再问"
                                                    : "查询出错了";
                            return McpSchema.CallToolResult.builder()
                                    .isError(true)
                                    .addTextContent(msg)
                                    .build();
                        }
                    });
        }
        return server.build();
    }
}
