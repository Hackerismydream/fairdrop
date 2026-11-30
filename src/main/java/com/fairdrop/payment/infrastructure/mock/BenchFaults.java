package com.fairdrop.payment.infrastructure.mock;

import com.fairdrop.payment.application.PaymentFaults;

import jakarta.validation.constraints.*;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;


@Component
@Profile("bench")
public class BenchFaults implements PaymentFaults {
    public record Rates(
            @DecimalMin("0") @DecimalMax("1") double closeAfterUpdate,
            @DecimalMin("0") @DecimalMax("1") double relayAfterConfirm,
            @Min(0) @Max(10) int extraCopies,
            @DecimalMin("0") @DecimalMax("1") double refundFailRate) {}

    private volatile Rates rates = new Rates(0, 0, 0, 0);
    private final Map<Long, Map<String, Long>> counts = new HashMap<>();

    public synchronized void reset(Rates r) {
        counts.clear();
        rates = r;
    }

    public synchronized Map<String, Object> view(Long dropId) {
        Map<String, Long> values = new LinkedHashMap<>();
        for (String key :
                List.of(
                        "closeAfterUpdate",
                        "relayAfterConfirm",
                        "extraCopies",
                        "refundFailedSkipped",
                        "refundFailedAfterExecute")) values.put(key, 0L);
        counts.forEach(
                (drop, countsForDrop) -> {
                    if (dropId == null || drop.equals(dropId))
                        countsForDrop.forEach((k, v) -> values.merge(k, v, Long::sum));
                });
        return dropId == null
                ? Map.of("rates", rates, "counts", values)
                : Map.of("dropId", dropId, "rates", rates, "counts", values);
    }

    private synchronized void increment(long dropId, String key) {
        counts.computeIfAbsent(dropId, k -> new HashMap<>()).merge(key, 1L, Long::sum);
    }

    private void inject(long dropId, String key, double rate) {
        if (ThreadLocalRandom.current().nextDouble() < rate) {
            increment(dropId, key);
            throw new IllegalStateException("演练故障 " + key);
        }
    }

    public void afterCloseUpdate(long dropId) {
        inject(dropId, "closeAfterUpdate", rates.closeAfterUpdate());
    }

    public void afterRelayConfirm(long dropId) {
        inject(dropId, "relayAfterConfirm", rates.relayAfterConfirm());
    }

    public int extraCopies() {
        return rates.extraCopies();
    }

    public void onExtraCopy(long dropId) {
        increment(dropId, "extraCopies");
    }

    enum RefundFault {
        NONE,
        SKIP,
        AFTER
    }

    RefundFault refundFault(long dropId) {
        if (ThreadLocalRandom.current().nextDouble() >= rates.refundFailRate())
            return RefundFault.NONE;
        boolean after = ThreadLocalRandom.current().nextBoolean();
        increment(dropId, after ? "refundFailedAfterExecute" : "refundFailedSkipped");
        return after ? RefundFault.AFTER : RefundFault.SKIP;
    }
}
