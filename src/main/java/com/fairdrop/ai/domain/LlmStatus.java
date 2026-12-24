package com.fairdrop.ai.domain;

public enum LlmStatus {
    PENDING,
    OK,
    TIMEOUT,
    ERROR,
    PARSE_FAILED,
    CIRCUIT_OPEN,
    CONCURRENCY_LIMITED,
    BUDGET_EXCEEDED,
    DISABLED,
    ABANDONED,
    IN_FLIGHT;

    public boolean terminal() {
        return this != PENDING && this != IN_FLIGHT;
    }
}
