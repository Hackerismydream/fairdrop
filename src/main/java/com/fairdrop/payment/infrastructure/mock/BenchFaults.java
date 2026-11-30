package com.fairdrop.payment.infrastructure.mock;

import com.fairdrop.payment.application.PaymentFaults;

import jakarta.validation.constraints.*;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.LongAdder;

@Component
@Profile("bench")
public class BenchFaults implements PaymentFaults {
    public record Rates(
            @DecimalMin("0") @DecimalMax("1") double closeAfterUpdate,
            @DecimalMin("0") @DecimalMax("1") double relayAfterConfirm,
            @Min(0) @Max(10) int extraCopies,
            @DecimalMin("0") @DecimalMax("1") double refundFailRate) {}

    private volatile Rates rates = new Rates(0, 0, 0, 0);
    private final Map<String, LongAdder> counts = new LinkedHashMap<>();

    BenchFaults() {
        for (String k :
                List.of(
                        "closeAfterUpdate",
                        "relayAfterConfirm",
                        "extraCopies",
                        "refundFailedSkipped",
                        "refundFailedAfterExecute")) counts.put(k, new LongAdder());
    }

    public void reset(Rates r) {
        counts.values().forEach(LongAdder::reset);
        rates = r;
    }

    public Map<String, Object> view() {
        Map<String, Long> values = new LinkedHashMap<>();
        counts.forEach((k, v) -> values.put(k, v.sum()));
        return Map.of("rates", rates, "counts", values);
    }

    private void inject(String key, double rate) {
        if (ThreadLocalRandom.current().nextDouble() < rate) {
            counts.get(key).increment();
            throw new IllegalStateException("演练故障 " + key);
        }
    }

    public void afterCloseUpdate() {
        inject("closeAfterUpdate", rates.closeAfterUpdate());
    }

    public void afterRelayConfirm() {
        inject("relayAfterConfirm", rates.relayAfterConfirm());
    }

    public int extraCopies() {
        return rates.extraCopies();
    }

    public void onExtraCopy() {
        counts.get("extraCopies").increment();
    }

    enum RefundFault {
        NONE,
        SKIP,
        AFTER
    }

    RefundFault refundFault() {
        if (ThreadLocalRandom.current().nextDouble() >= rates.refundFailRate())
            return RefundFault.NONE;
        boolean after = ThreadLocalRandom.current().nextBoolean();
        counts.get(after ? "refundFailedAfterExecute" : "refundFailedSkipped").increment();
        return after ? RefundFault.AFTER : RefundFault.SKIP;
    }
}
