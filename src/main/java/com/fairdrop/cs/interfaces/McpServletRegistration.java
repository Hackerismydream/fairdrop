package com.fairdrop.cs.interfaces;

import com.fairdrop.common.*;
import com.fairdrop.cs.application.CsTools;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.server.*;
import io.modelcontextprotocol.spec.McpSchema;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.annotation.*;

import java.util.*;

@Configuration
@ConditionalOnProperty(name = "fairdrop.cs.enabled", havingValue = "true")
class McpServletRegistration {
    private static final String PATH = "/internal/cs/mcp";
    private static final org.slf4j.Logger LOG =
            org.slf4j.LoggerFactory.getLogger(McpServletRegistration.class);
    private static final Map<String, String> DESCRIPTIONS =
            Map.of(
                    "list_drops", "查询粉丝可见的发售与登记时间，以获取发售编号。",
                    "get_drop_rules", "按发售编号查询公开的登记时间、抽签、款式名额和取货门店。",
                    "get_fcfs_status",
                            "查询公开发售的先到先得状态。无 sale 表示当前没有场次。有场次时按 phase 判断开售阶段，按各款式 soldOut"
                                + " 判断是否售罄。quantity 是场次名额。",
                    "get_my_registration", "查询本账号在指定发售是否登记、登记款式与受理时间。",
                    "list_my_registrations", "列出本账号最近二十条登记与已公布的抽签结果。",
                    "get_my_draw", "查询本账号抽签结果、原候补位次和该场递补订单。",
                    "get_my_orders", "查询本账号的订单号、来源、金额、付款截止和实际状态。",
                    "request_forfeit", "粉丝明确要放弃本人待付款订单时生成确认单，由粉丝二次确认后执行。");

    @Bean(destroyMethod = "destroy")
    CsMcpTransport csTransport() {
        return new CsMcpTransport(System::nanoTime);
    }

    @Bean
    ServletRegistrationBean<CsMcpTransport> csServlet(CsMcpTransport transport) {
        var registration = new ServletRegistrationBean<>(transport, PATH);
        registration.setAsyncSupported(true);
        return registration;
    }

    @Bean(destroyMethod = "close")
    McpSyncServer csMcp(CsMcpTransport transport, CsTools tools, ObjectMapper json)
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
                            .description(DESCRIPTIONS.get(name))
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
                            String msg;
                            if (e instanceof BizException b) msg = b.getMessage();
                            else if (DependencyFailures.classify(e).isPresent()) {
                                LOG.warn(
                                        "客服工具依赖暂时不可用 tool={} type={}",
                                        name,
                                        e.getClass().getSimpleName());
                                msg = "系统暂时忙，请稍后再问";
                            } else {
                                LOG.error(
                                        "客服工具查询失败 tool={} type={}",
                                        name,
                                        e.getClass().getSimpleName());
                                msg = "查询出错了";
                            }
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
