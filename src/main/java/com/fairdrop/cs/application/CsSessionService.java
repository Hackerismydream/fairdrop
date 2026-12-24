package com.fairdrop.cs.application;

import com.fairdrop.ai.application.AiCallQueryService;
import com.fairdrop.common.*;
import com.fairdrop.cs.domain.*;
import com.fairdrop.user.UserService;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.*;

@Service
public class CsSessionService {
    private final CsProperties config;
    private final CsRepository repo;
    private final CsActionService actions;
    private final AgentGateway agent;
    private final TransactionTemplate tx;
    private final UserService users;
    private final AiCallQueryService calls;
    private final ObjectMapper json;

    public CsSessionService(
            CsProperties config,
            CsRepository repo,
            CsActionService actions,
            AgentGateway agent,
            TransactionTemplate tx,
            UserService users,
            AiCallQueryService calls,
            ObjectMapper json) {
        this.config = config;
        this.repo = repo;
        this.actions = actions;
        this.agent = agent;
        this.tx = tx;
        this.users = users;
        this.calls = calls;
        this.json = json;
    }

    public CsSession find(String no) {
        return repo.session(no).orElseThrow(CsSessionService::missing);
    }

    public CsSession mine(long user, String no) {
        var s = find(no);
        if (s.userId() != user) throw missing();
        return s;
    }

    static BizException missing() {
        return BizException.notFound("CS_SESSION_NOT_FOUND", "没有找到这个对话");
    }

    public synchronized Map<String, Object> create(long user, String run) {
        if (!agent.ownsDirectory()) throw BizException.serviceBusy();
        if (repo.countActive(user) >= config.maxOpenPerUser())
            throw BizException.conflict("CS_TOO_MANY_SESSIONS", "请先结束一个开着的对话");
        if (repo.countToday(user) >= config.dailyNewPerUser())
            throw BizException.tooManyRequests("CS_DAILY_LIMIT", "今天开的对话太多了，明天再来", 0);
        for (int i = 0; i < 3; i++) {
            String no = CsIds.number("CS");
            try {
                repo.create(user, no, run);
                return view(find(no));
            } catch (DuplicateKeyException e) {
                if (i == 2) throw e;
            }
        }
        throw new IllegalStateException();
    }

    public List<Map<String, Object>> mine(long user) {
        return repo.mine(user).stream().map(this::view).toList();
    }

    public Map<String, Object> view(CsSession s) {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("sessionNo", s.sessionNo());
        v.put("status", s.status());
        v.put("closeReason", s.closeReason());
        v.put("turns", s.turns());
        v.put("maxTurns", config.maxTurnsPerSession());
        v.put("turnState", s.turnState());
        v.put("createdAt", s.createdAt());
        v.put("lastActiveAt", s.lastActiveAt());
        v.put("handoffAt", s.handoffAt());
        return v;
    }

    public Map<String, Object> detail(CsSession s) {
        var v = view(s);
        v.put(
                "messages",
                repo.messages(s.id()).stream()
                        .map(
                                m -> {
                                    var node = json.valueToTree(m);
                                    if (m.tools() != null)
                                        try {
                                            ((com.fasterxml.jackson.databind.node.ObjectNode) node)
                                                    .set("tools", json.readTree(m.tools()));
                                        } catch (java.io.IOException e) {
                                            throw new IllegalStateException("无效的工具记录");
                                        }
                                    return node;
                                })
                        .toList());
        v.put("actions", repo.actions(s.id()).stream().map(actions::view).toList());
        v.put("serverTime", repo.now().atOffset(java.time.ZoneOffset.ofHours(8)));
        return v;
    }

    public Map<String, Object> change(CsSession s, String reason, String note) {
        String target = reason.equals("HANDOFF") ? "HANDOFF" : "CLOSED";
        String content =
                switch (reason) {
                    case "HANDOFF" -> "已转人工。工作人员会在站外联系你（按你的注册手机号），这个对话里不能再问 AI；要继续问，请开一个新对话。";
                    case "HANDOFF_RESOLVED" -> "工作人员已处理，这个对话已结束。";
                    default -> "这个对话已结束。";
                };
        boolean changed =
                Boolean.TRUE.equals(
                        tx.execute(
                                status -> {
                                    var current = find(s.sessionNo());
                                    if (reason.equals("HANDOFF_RESOLVED")
                                            && !current.status().equals("HANDOFF"))
                                        throw BizException.conflict(
                                                "CS_SESSION_NOT_HANDOFF", "会话未处于待人工状态");
                                    if (target.equals("HANDOFF")
                                            && current.status().equals("CLOSED"))
                                        current.requireActive();
                                    if (current.status().equals(target)) return false;
                                    if (!repo.change(
                                            s.id(), current.status(), target, reason, note))
                                        throw BizException.conflict(
                                                "CS_SESSION_CHANGED", "会话状态已改变");
                                    repo.message(
                                            s.id(),
                                            current.turns(),
                                            "SYSTEM",
                                            null,
                                            content,
                                            null,
                                            null,
                                            null);
                                    return true;
                                }));
        if (changed) {
            var current = find(s.sessionNo());
            if ("RUNNING".equals(current.turnState())) agent.cancel(current);
            else agent.detach(current);
        }
        return detail(find(s.sessionNo()));
    }

    public PageResult<Map<String, Object>> adminList(String status, int page, int size) {
        long offset = PageResult.offsetOf(page, size);
        return new PageResult<>(
                repo.page(status, offset, size).stream()
                        .map(
                                s -> {
                                    var v = view(s);
                                    v.put("userId", s.userId());
                                    v.put(
                                            "phone",
                                            users.require(s.userId())
                                                    .getPhone()
                                                    .replaceFirst("^(...).*?(....)$", "$1****$2"));
                                    v.put("handoffReason", s.handoffReason());
                                    return v;
                                })
                        .toList(),
                repo.count(status),
                page,
                size);
    }

    public Map<String, Object> adminDetail(String no) {
        var s = find(no);
        var v = detail(s);
        v.put("userId", s.userId());
        v.put("phone", users.require(s.userId()).getPhone());
        v.put("handoffReason", s.handoffReason());
        v.put("modelCalls", calls.csSummary(no));
        return v;
    }
}
