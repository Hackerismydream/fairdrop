package com.fairdrop.ai.interfaces;

import com.fairdrop.ai.application.*;
import com.fairdrop.common.*;
import com.fasterxml.jackson.databind.ObjectMapper;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.Optional;

@RestController
class InternalMessagesController {
    private static final org.slf4j.Logger LOG =
            org.slf4j.LoggerFactory.getLogger(InternalMessagesController.class);
    private final InternalPort port;
    private final InternalCredential credential;
    private final Optional<CsCallContextResolver> resolver;
    private final MessagesRelayService relay;
    private final ObjectMapper json;

    InternalMessagesController(
            InternalPort port,
            InternalCredential credential,
            Optional<CsCallContextResolver> resolver,
            MessagesRelayService relay,
            ObjectMapper json) {
        this.port = port;
        this.credential = credential;
        this.resolver = resolver;
        this.relay = relay;
        this.json = json;
    }

    @PostMapping(value = "/internal/ai/v1/messages", produces = "text/event-stream")
    SseEmitter messages(HttpServletRequest req) throws IOException {
        if (req.getLocalPort() != port.port() || resolver.isEmpty())
            throw BizException.notFound("NOT_FOUND", "没有此接口");
        credential.require(req.getHeader("x-api-key"));
        int limit = 2 * 1024 * 1024;
        byte[] raw = req.getInputStream().readNBytes(limit + 1);
        if (raw.length > limit)
            throw new BizException(HttpStatus.PAYLOAD_TOO_LARGE, "BODY_TOO_LARGE", "请求体过大");
        var body = json.readTree(raw);
        if (body == null || !body.isObject())
            throw BizException.badRequest("MISSING_POSITION", "缺少轮次信息");
        var pos = body.path("fairdrop_position");
        String session = req.getHeader("x-deepseek-harness-session-id");
        if (session == null
                || session.isBlank()
                || !pos.path("turn").canConvertToInt()
                || !pos.path("turn").isIntegralNumber()
                || pos.path("turn").asInt() <= 0
                || !pos.path("step").isIntegralNumber()
                || !pos.path("step").canConvertToInt()
                || pos.path("step").asInt() <= 0
                || !pos.path("promptVersion").asText("").matches("[a-zA-Z0-9._-]{1,32}")) {
            LOG.warn("客服模型请求缺少合法轮次");
            throw BizException.badRequest("MISSING_POSITION", "缺少轮次信息");
        }
        for (var tool : body.path("tools"))
            if (!tool.path("name").asText().startsWith("mcp__fairdrop__")) {
                String name = tool.path("name").asText();
                LOG.error(
                        "客服模型请求包含未开放工具 name={}",
                        name.matches("[A-Za-z0-9_-]{1,64}") ? name : "[invalid]");
                throw BizException.badRequest("TOOL_NOT_ALLOWED", "工具未开放");
            }
        var context =
                resolver.get()
                        .resolve(session)
                        .orElseThrow(
                                () -> {
                                    LOG.error("客服模型请求缺少运行中的会话");
                                    return BizException.badRequest("CS_NO_RUNNING_TURN", "当前没有提问");
                                });
        String version = req.getHeader("anthropic-version");
        resolver.get().observeTurn(context, pos.get("turn").intValue());
        return relay.relay(body, context, version == null ? "2023-06-01" : version);
    }
}
