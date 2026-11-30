package com.fairdrop.ai.application;

import com.fairdrop.ai.domain.LlmFeature;

import java.util.Map;

public record LlmRequest(
        LlmFeature feature,
        String callKey,
        String refType,
        String refKey,
        String promptId,
        Map<String, String> variables,
        String evalRunId) {}
