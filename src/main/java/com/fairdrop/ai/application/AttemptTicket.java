package com.fairdrop.ai.application;

import com.fairdrop.ai.domain.AttemptOutcome;
import com.fairdrop.ai.domain.LlmStatus;

import java.time.Duration;
import java.time.LocalDate;

/**
 * 拒绝后的默认终态由 denyStatus 和 denyCode 给出。若 lastOutcome 是 OK，表示先前已收到 2xx
 * 但输出尚未完成，知道具体解析错误的调用方可以用自己的错误码结束调用。
 */
public record AttemptTicket(
        boolean allowed,
        LlmStatus denyStatus,
        String denyCode,
        LocalDate budgetDay,
        long reservedMicroYuan,
        Duration remaining,
        AttemptOutcome lastOutcome) {
    static AttemptTicket blockedAfter(AttemptOutcome last) {
        if (last == null) return denied(LlmStatus.CIRCUIT_OPEN, null);
        boolean incomplete = last == AttemptOutcome.OK;
        return new AttemptTicket(
                false,
                incomplete ? LlmStatus.ERROR : last.terminalStatus(),
                incomplete ? "INCOMPLETE_OUTPUT" : last.errorCode(),
                null,
                0,
                Duration.ZERO,
                last);
    }

    static AttemptTicket denied(LlmStatus status, String code) {
        return new AttemptTicket(false, status, code, null, 0, Duration.ZERO, null);
    }
}
