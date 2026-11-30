package com.fairdrop.ai.domain;

public record CircuitBreakerCheck(CircuitBreaker breaker) implements AdmissionCheck {
    @Override
    public Denial check(Admission admission) {
        CircuitBreaker.Permit permit = breaker.tryAcquire();
        if (permit == null) return new Denial(LlmStatus.CIRCUIT_OPEN, null);
        admission.permit(permit);
        admission.onRelease(() -> breaker.release(permit));
        return null;
    }
}
