package com.fairdrop.ai.interfaces;

import com.fairdrop.ai.application.CsRunCounters;
import com.fairdrop.common.InternalCredential;

import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@Profile("bench")
class CsCountersController {
    private final InternalCredential credential;
    private final CsRunCounters counters;

    CsCountersController(InternalCredential credential, CsRunCounters counters) {
        this.credential = credential;
        this.counters = counters;
    }

    @GetMapping("/internal/bench/ai/cs/runs/{id}/counters")
    Map<String, Long> count(
            @PathVariable String id,
            @RequestHeader(value = "x-api-key", required = false) String token) {
        credential.require(token);
        return Map.of("reusedCalls", counters.read(id));
    }
}
