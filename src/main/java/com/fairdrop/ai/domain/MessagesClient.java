package com.fairdrop.ai.domain;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.time.Duration;

public interface MessagesClient {
    interface Receiver {
        void accept(JsonNode event) throws IOException;
    }

    record Reply(AttemptOutcome outcome, Duration retryAfter) {
        public Reply(AttemptOutcome outcome) {
            this(outcome, null);
        }
    }

    Reply stream(
            byte[] payload,
            String version,
            Duration first,
            Duration idle,
            Duration deadline,
            Receiver receiver);
}
