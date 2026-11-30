package com.fairdrop.ai.domain;

public enum AttemptOutcome {
    OK,
    TIMEOUT,
    CONNECT,
    HTTP_429,
    HTTP_5XX,
    HTTP_400,
    HTTP_401,
    HTTP_403,
    HTTP_422,
    HTTP_OTHER;

    public boolean retryable() {
        return this == TIMEOUT || this == CONNECT || this == HTTP_429 || this == HTTP_5XX;
    }

    public boolean breakerFailure() {
        return retryable() || this == HTTP_401 || this == HTTP_403;
    }

    public String errorCode() {
        return this == TIMEOUT ? "ATTEMPT_TIMEOUT" : name();
    }
}
