package com.fairdrop.pickup.domain;

import java.util.UUID;

public interface TicketCodes {
    UUID derive(String bookingId, int version);

    String lookup(UUID code);
}
