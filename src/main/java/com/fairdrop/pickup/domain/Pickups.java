package com.fairdrop.pickup.domain;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface Pickups {
    record Ticket(String orderNo, long storeId, String code, String status) {
        public Ticket visible() {
            return "READY".equals(status) ? this : new Ticket(orderNo, storeId, null, status);
        }
    }

    record Receipt(String orderNo, long storeId, long terminalId, LocalDateTime redeemedAt) {}

    Optional<Ticket> ticket(String orderNo);

    void issue(String orderNo, long storeId, String code);

    Optional<Ticket> lockCode(String code, long storeId);

    Optional<Long> terminalStore(long userId);

    void bind(long userId, long storeId);

    void revoke(long userId);

    String bindRequest(long terminalId, String key, String orderNo);

    boolean consume(String orderNo);

    void record(String orderNo, long storeId, long terminalId);

    Receipt receipt(String orderNo);

    List<Receipt> recent();
}
