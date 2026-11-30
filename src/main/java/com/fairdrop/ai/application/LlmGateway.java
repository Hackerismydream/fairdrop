package com.fairdrop.ai.application;

public interface LlmGateway {
    LlmResult call(LlmRequest request);
}
