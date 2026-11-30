package com.fairdrop.ai.domain;

import java.time.Duration;
import java.util.List;

public interface ModelClient {
    record Message(String role, String content) {}

    record Reply(AttemptOutcome outcome, String content, TokenUsage usage, Duration retryAfter) {}

    Reply complete(
            String promptVersionTag, List<Message> messages, int maxTokens, Duration timeout);
}
