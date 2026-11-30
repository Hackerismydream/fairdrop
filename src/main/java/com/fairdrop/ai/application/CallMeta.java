package com.fairdrop.ai.application;

import com.fairdrop.ai.domain.LlmFeature;

public record CallMeta(
        LlmFeature feature,
        String callKey,
        String refType,
        String refKey,
        String promptId,
        String promptVersion,
        String promptSha256,
        String inputSha256,
        String evalRunId) {}
