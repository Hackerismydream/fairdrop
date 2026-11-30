package com.fairdrop.draw;

import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.Optional;

@Component
public class FixedBeacon implements BeaconSource {
    private final DrawProperties properties;
    private final Clock clock;
    private final Chain chain;

    public FixedBeacon(DrawProperties properties, Clock clock) {
        this.clock = clock;
        this.properties = properties;
        String identity =
                "fixed:"
                        + properties.genesis()
                        + ":"
                        + properties.period()
                        + ":"
                        + properties.fixedSeed();
        chain =
                new Chain(
                        "fixed",
                        DrawAlgorithm.hash(identity),
                        properties.genesis(),
                        properties.period());
    }

    public Chain chain() {
        return chain;
    }

    public Optional<Value> read(Chain promised, long round) {
        if (!promised.equals(chain) || clock.instant().isBefore(promised.time(round)))
            return Optional.empty();
        return Optional.of(
                new Value(
                        DrawAlgorithm.hash("fixed:" + properties.fixedSeed() + ":" + round), null));
    }
}
