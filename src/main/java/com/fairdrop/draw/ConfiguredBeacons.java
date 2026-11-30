package com.fairdrop.draw;

import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;

@Component
class ConfiguredBeacons implements Beacons {
    private final List<BeaconSource> sources;
    private final BeaconSource.Chain current;

    ConfiguredBeacons(List<BeaconSource> sources, DrawProperties properties) {
        this.sources = List.copyOf(sources);
        current =
                sources.stream()
                        .map(BeaconSource::chain)
                        .filter(c -> c.source().equals(properties.beacon()))
                        .findFirst()
                        .orElseThrow();
    }

    public BeaconSource.Chain current() {
        return current;
    }

    public Optional<BeaconSource> forChain(BeaconSource.Chain promised) {
        return sources.stream().filter(s -> s.chain().equals(promised)).findFirst();
    }
}
