package com.fairdrop.payment.domain;

import java.util.*;

public interface BackfillRepository {
    record SlotState(int slotNo, int slotCount, int round, String status) {}

    record LostRank(long dropId, String bucketKey, int bucketRank) {}

    Set<Long> issued();

    void claim(long dropId, int winners, long windowMs);

    Optional<Issue> issue(long dropId);

    void addCursor(long dropId, String bucket, int quota, int size);

    Cursor lock(long dropId, String bucket);

    List<Cursor> cursors(long dropId);

    boolean deadlinePassed(long dropId);

    boolean gateOpen(long dropId);

    void awaitInFlight(long dropId);

    void advance(long dropId, String bucket, long next);

    void exhaust(long dropId, String bucket, String reason);

    void release(
            long dropId, String bucket, int slot, int slotCount, Integer lastRound, String reason);

    boolean released(BackfillEvent e);

    Optional<Order> round(BackfillEvent e, int round);

    List<SlotState> slots(long dropId, String bucket);

    int releaseCount(long dropId, String bucket);

    List<LostRank> lost(Collection<LostRank> keys, long graceMillis);
}
