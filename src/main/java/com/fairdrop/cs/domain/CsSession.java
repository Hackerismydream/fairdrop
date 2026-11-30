package com.fairdrop.cs.domain;

import com.fairdrop.common.BizException;

import java.time.LocalDateTime;

public record CsSession(
        long id,
        String sessionNo,
        long userId,
        String status,
        String closeReason,
        String dshSessionId,
        int turns,
        String turnState,
        String handoffReason,
        LocalDateTime handoffAt,
        LocalDateTime createdAt,
        LocalDateTime lastActiveAt,
        String evalRunId) {
    public void requireActive() {
        if ("HANDOFF".equals(status))
            throw BizException.conflict("CS_SESSION_HANDOFF", "已转人工，请开一个新对话");
        if ("CLOSED".equals(status)) throw BizException.conflict("CS_SESSION_CLOSED", "这个对话已结束");
    }

    public void requireAvailable(int maxTurns) {
        if ("RUNNING".equals(turnState)) throw BizException.conflict("CS_TURN_IN_PROGRESS", "正在回答");
        if (turns >= maxTurns) throw BizException.conflict("CS_TURN_LIMIT", "请开一个新对话");
    }
}
