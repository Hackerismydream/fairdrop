package com.fairdrop.draw;

import java.util.Collection;
import java.util.Set;

public interface WaitlistLookup {
    record WaitlistKey(long dropId, String bucketKey, int bucketRank) {}

    Set<WaitlistKey> lost(Collection<WaitlistKey> keys);
}
