package com.fairdrop.ai.application;

import com.fairdrop.ai.domain.LlmStatus;
import com.fasterxml.jackson.databind.JsonNode;

public record LlmResult(
        LlmStatus status,
        JsonNode output,
        long callId,
        String promptVersion,
        int attempts,
        Integer latencyMs,
        Long costMicroYuan,
        String errorCode,
        boolean reused) {}
