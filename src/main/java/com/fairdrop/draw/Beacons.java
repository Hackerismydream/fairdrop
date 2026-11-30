package com.fairdrop.draw;

import java.util.Optional;

public interface Beacons {
    BeaconSource.Chain current();

    Optional<BeaconSource> forChain(BeaconSource.Chain promised);
}
