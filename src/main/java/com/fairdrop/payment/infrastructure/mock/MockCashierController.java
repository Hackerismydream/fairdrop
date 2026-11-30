package com.fairdrop.payment.infrastructure.mock;

import com.fairdrop.auth.UserContext;

import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@Profile({"dev", "test", "bench"})
public class MockCashierController {
    private final MockPaymentChannel mock;
    private final boolean bench;

    MockCashierController(MockPaymentChannel mock, Environment env) {
        this.mock = mock;
        this.bench = env.matchesProfiles("bench");
    }

    @PostMapping("/api/mock-channel/payments/{paymentNo}/succeed")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Map<String, String> succeed(
            @PathVariable String paymentNo,
            @RequestParam(defaultValue = "0") long delayMs,
            @RequestParam(defaultValue = "1") int repeat,
            @RequestParam(required = false) Long arriveAtMs,
            @RequestParam(defaultValue = "false") boolean force) {
        var actor = UserContext.require();
        return Map.of(
                "channelTxnId",
                mock.succeed(
                        paymentNo,
                        actor.id(),
                        bench && actor.isAdmin(),
                        delayMs,
                        repeat,
                        arriveAtMs,
                        force));
    }
}
