package com.fairdrop.cs.interfaces;

import com.fairdrop.common.BizException;
import com.fairdrop.cs.application.*;
import com.fairdrop.cs.domain.AgentGateway;

import org.springframework.web.bind.annotation.*;

import java.util.Set;

@RestController
@RequestMapping("/api/admin/cs")
class AdminCsController {
    private final CsSessionService sessions;
    private final CsProperties config;
    private final AgentGateway pool;

    AdminCsController(CsSessionService sessions, CsProperties config, AgentGateway pool) {
        this.sessions = sessions;
        this.config = config;
        this.pool = pool;
    }

    private void enabled() {
        if (!config.enabled()) throw BizException.notFound("CS_DISABLED", "客服未开启");
    }

    @GetMapping("/sessions")
    Object list(
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        enabled();
        String filter = status == null ? "HANDOFF" : status;
        if (page < 1
                || size < 1
                || size > 100
                || !Set.of("", "ACTIVE", "CLOSED", "HANDOFF", "ALL").contains(filter))
            throw BizException.badRequest("INVALID_REQUEST", "筛选参数无效");
        return sessions.adminList(
                filter.isEmpty() || filter.equals("ALL") ? null : filter, page, size);
    }

    @GetMapping("/sessions/{no}")
    Object detail(@PathVariable String no) {
        enabled();
        return sessions.adminDetail(no);
    }

    @PostMapping("/sessions/{no}/resolve")
    Object resolve(@PathVariable String no) {
        enabled();
        sessions.change(sessions.find(no), "HANDOFF_RESOLVED", null);
        return sessions.adminDetail(no);
    }

    @GetMapping("/agents")
    Object agents() {
        enabled();
        return pool.slots();
    }
}
