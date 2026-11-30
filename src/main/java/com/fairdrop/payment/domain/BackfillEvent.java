package com.fairdrop.payment.domain;

public record BackfillEvent(long dropId, String bucketKey, int slotNo, int nextRound) {}
