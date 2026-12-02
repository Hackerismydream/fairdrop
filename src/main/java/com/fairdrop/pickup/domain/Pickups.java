package com.fairdrop.pickup.domain;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface Pickups {
    record Binding(
            String orderNo,
            long storeId,
            String bookingId,
            int codeVersion,
            String codeHash,
            String status) {}

    record Ticket(String orderNo, long storeId, String code, String status) {
        @Override
        public String toString() {
            return "Ticket[orderNo=" + orderNo + ",status=" + status + "]";
        }
    }

    record ScanResult(boolean firstRedemption, Receipt receipt) {}

    record Receipt(String orderNo, long storeId, long terminalId, LocalDateTime redeemedAt) {}

    Optional<Binding> ticket(String orderNo);

    void issue(Binding binding);

    Optional<Binding> lockCode(String hash, long storeId);

    Optional<Long> terminalStore(long userId);

    void bind(long userId, long storeId);

    void revoke(long userId);

    String bindRequest(long terminalId, String key, String orderNo);

    boolean consume(String orderNo);

    void record(String orderNo, long storeId, long terminalId);

    Receipt receipt(String orderNo);

    List<Receipt> recent();
}
