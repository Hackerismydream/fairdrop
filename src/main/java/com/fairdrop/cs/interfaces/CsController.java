package com.fairdrop.cs.interfaces;

import com.fairdrop.auth.*;
import com.fairdrop.common.BizException;
import com.fairdrop.cs.application.*;

import jakarta.servlet.http.HttpServletResponse;

import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.*;

@RestController
@RequestMapping("/api/cs")
class CsController {
    private final CsSessionService sessions;
    private final CsActionService actions;
    private final CsTurnService turns;
    private final CsProperties config;
    private final Environment env;

    CsController(
            CsSessionService sessions,
            CsActionService actions,
            CsTurnService turns,
            CsProperties config,
            Environment env) {
        this.sessions = sessions;
        this.actions = actions;
        this.turns = turns;
        this.config = config;
        this.env = env;
    }

    @PublicApi
    @GetMapping("/status")
    Map<String, Boolean> status() {
        return Map.of("enabled", config.enabled());
    }

    private long user() {
        if (!config.enabled()) throw BizException.notFound("CS_DISABLED", "客服未开启");
        return UserContext.require().id();
    }

    @PostMapping("/sessions")
    @ResponseStatus(HttpStatus.CREATED)
    Object create(@RequestHeader(value = "X-Fairdrop-Eval-Run", required = false) String run) {
        return sessions.create(
                user(),
                env.acceptsProfiles(Profiles.of("bench"))
                                && run != null
                                && run.matches("[A-Za-z0-9_-]{1,64}")
                        ? run
                        : null);
    }

    @GetMapping("/sessions")
    Object mine() {
        return sessions.mine(user());
    }

    @GetMapping("/sessions/{no}")
    Object detail(@PathVariable String no) {
        return sessions.detail(sessions.mine(user(), no));
    }

    record Message(String clientMessageId, String text) {}

    @PostMapping("/sessions/{no}/messages")
    SseEmitter send(@PathVariable String no, @RequestBody Message msg, HttpServletResponse res) {
        var stream = turns.send(user(), no, msg.clientMessageId(), msg.text());
        res.setContentType("text/event-stream");
        res.setHeader("Cache-Control", "no-cache");
        res.setHeader("X-Accel-Buffering", "no");
        return stream;
    }

    record Reason(String reason) {}

    @PostMapping("/sessions/{no}/handoff")
    Object handoff(@PathVariable String no, @RequestBody(required = false) Reason why) {
        var s = sessions.mine(user(), no);
        String reason = why == null ? null : why.reason();
        if (reason != null && reason.codePointCount(0, reason.length()) > 200)
            throw BizException.badRequest("INVALID_REQUEST", "原因最多 200 字");
        return sessions.change(s, "HANDOFF", reason);
    }

    @PostMapping("/sessions/{no}/close")
    Object close(@PathVariable String no) {
        return sessions.change(sessions.mine(user(), no), "USER", null);
    }

    @PostMapping("/actions/{no}/confirm")
    Object confirm(@PathVariable String no) {
        return actions.confirm(user(), no);
    }

    @PostMapping("/actions/{no}/cancel")
    Object cancel(@PathVariable String no) {
        return actions.cancel(user(), no);
    }
}
