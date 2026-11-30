package com.fairdrop.ai.application;

import com.fairdrop.ai.domain.*;

import java.util.List;
import java.util.Map;

public record FeatureGuards(Map<LlmFeature, Checks> byFeature) {
    public record Checks(
            AvailabilityCheck availability,
            CircuitBreakerCheck circuit,
            ConcurrencyCheck concurrency,
            ReservePolicy reserve) {
        public List<AdmissionCheck> chain() {
            return List.of(availability, circuit, concurrency);
        }
    }
}
