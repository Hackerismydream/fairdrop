package com.fairdrop.ai.interfaces;

import com.fairdrop.ai.application.*;
import com.fairdrop.ai.domain.*;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@Profile("bench")
@RequestMapping("/api/admin/bench/ai")
public class AiBenchController {
    public record Probe(
            @NotNull LlmFeature feature,
            @NotBlank @Size(max = 64) String runId,
            @NotNull @Min(0) Integer n,
            @NotNull @Size(max = 256) String token) {}

    public record Result(
            LlmStatus status,
            String errorCode,
            int attempts,
            Integer latencyMs,
            Long costMicroYuan,
            boolean reused,
            long callId) {}

    private final LlmGateway gateway;

    public AiBenchController(LlmGateway gateway) {
        this.gateway = gateway;
    }

    @PostMapping("/probe")
    public Result probe(@Valid @RequestBody Probe p) {
        LlmResult r =
                gateway.call(
                        new LlmRequest(
                                p.feature(),
                                "PROBE:" + p.runId() + ":" + p.n(),
                                "PROBE",
                                p.runId(),
                                "gateway-probe",
                                Map.of("token", p.token()),
                                null));
        return new Result(
                r.status(),
                r.errorCode(),
                r.attempts(),
                r.latencyMs(),
                r.costMicroYuan(),
                r.reused(),
                r.callId());
    }
}
