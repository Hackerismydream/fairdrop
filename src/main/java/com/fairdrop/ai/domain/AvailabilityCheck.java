package com.fairdrop.ai.domain;

public record AvailabilityCheck(boolean enabled, boolean hasCredentials) implements AdmissionCheck {
    public String reason() {
        if (!enabled) return "FEATURE_DISABLED";
        return hasCredentials ? null : "NO_API_KEY";
    }

    @Override
    public Denial check(Admission admission) {
        return reason() == null ? null : new Denial(LlmStatus.DISABLED, reason());
    }
}
