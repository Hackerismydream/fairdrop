package com.fairdrop.ai.application;

import com.fairdrop.ai.domain.AttemptOutcome;
import com.fairdrop.ai.domain.LlmStatus;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.Optional;

/** 一次逻辑调用由一个调用线程独占。允许的票据只能结账一次。 */
public interface GuardedCall extends AutoCloseable {
    Optional<LlmResult> settled();

    AttemptTicket beginAttempt();

    AttemptTicket beginAttempt(long reserveMicroYuan);

    void endAttempt(AttemptTicket ticket, AttemptOutcome outcome, Usage usage);

    LlmResult finish(LlmStatus status, String errorCode, JsonNode output);

    boolean singleAttempt();

    @Override
    void close();
}
