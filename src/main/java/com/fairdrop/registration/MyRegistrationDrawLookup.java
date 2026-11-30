package com.fairdrop.registration;

import java.util.Collection;
import java.util.Map;

public interface MyRegistrationDrawLookup {
    Map<Long, RegistrationDraw> forUser(long userId, Collection<Long> dropIds);

    record DrawResult(
            String outcome, Integer bucketRank, Integer waitlistPosition, String reasonCode) {}

    record RegistrationDraw(String entryRef, String outcome, Integer bucketRank, Integer waitlistPosition, String reasonCode) {
        DrawResult drawResult() {
            return outcome == null ? null : new DrawResult(outcome, bucketRank, waitlistPosition, reasonCode);
        }
    }
}
