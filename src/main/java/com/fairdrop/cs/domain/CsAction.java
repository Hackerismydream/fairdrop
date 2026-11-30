package com.fairdrop.cs.domain;

import com.fairdrop.common.BizException;

import java.time.LocalDateTime;

public record CsAction(
        String actionNo,
        long sessionId,
        long userId,
        int turnNo,
        String kind,
        String orderNo,
        String status,
        LocalDateTime expiresAt,
        String errorCode) {
    public void requireRepeatable() {
        switch (status) {
            case "DONE", "FAILED" -> {}
            case "CANCELLED" -> throw BizException.conflict("CS_ACTION_CANCELLED", "确认单已取消");
            case "EXPIRED" -> throw BizException.conflict("CS_ACTION_EXPIRED", "确认单过期了，可以再跟客服说一次");
            default -> throw BizException.conflict("CS_ACTION_IN_PROGRESS", "确认单处理中");
        }
    }
}
