package com.fairdrop.draw;

import java.time.Instant;
import java.util.Optional;

public interface BeaconSource {
    record Chain(String source, String chainHash, long genesis, int period) {
        public Chain {
            if (period <= 0) throw new IllegalArgumentException("轮次周期必须大于零");
        }

        public long roundAtOrAfter(Instant instant) {
            long ceiling = instant.getEpochSecond() + (instant.getNano() == 0 ? 0 : 1);
            return 1 + Math.max(0, -Math.floorDiv(genesis - ceiling, period));
        }

        public Instant time(long round) {
            return Instant.ofEpochSecond(
                    Math.addExact(genesis, Math.multiplyExact(round - 1, period)));
        }
    }

    record Value(String randomness, String signature) {}

    Chain chain();

    /** 链或轮次不可用时返回 empty，调用方保留原承诺。 */
    Optional<Value> read(Chain chain, long round);
}
