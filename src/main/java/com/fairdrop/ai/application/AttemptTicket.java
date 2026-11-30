package com.fairdrop.ai.application;

import com.fairdrop.ai.domain.LlmStatus;

import java.time.Duration;
import java.time.LocalDate;

public record AttemptTicket(
        boolean allowed,
        LlmStatus denyStatus,
        String denyCode,
        LocalDate budgetDay,
        long reservedMicroYuan,
        Duration remaining) {
    static AttemptTicket denied(LlmStatus status, String code) {
        return new AttemptTicket(false, status, code, null, 0, Duration.ZERO);
    }
}
