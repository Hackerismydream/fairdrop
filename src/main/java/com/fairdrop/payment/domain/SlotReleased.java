package com.fairdrop.payment.domain;

public record SlotReleased(
        long dropId, String bucketKey, int slotNo, int slotCount, String reason) {}
