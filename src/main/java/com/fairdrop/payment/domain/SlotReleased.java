package com.fairdrop.payment.domain;

public record SlotReleased(long dropId, String bucketKey, int slotNo, String reason) {}
