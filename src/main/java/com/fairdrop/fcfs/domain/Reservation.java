package com.fairdrop.fcfs.domain;

import java.time.*;

public record Reservation(
        String orderNo,
        long saleId,
        long dropId,
        long userId,
        long skuId,
        String stockBucket,
        long acceptedAtMs) {
    public LocalDateTime acceptedAt() {
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(acceptedAtMs), Sale.OFFSET);
    }

    public record Entry(Reservation order, String state) {}

    public static Entry decode(Sale sale, long user, String bucket, String value) {
        String[] fields = value.split("\\|");
        return new Entry(
                new Reservation(
                        fields[0],
                        sale.id(),
                        sale.dropId(),
                        user,
                        Long.parseLong(fields[1]),
                        bucket,
                        Long.parseLong(fields[3])),
                fields[2]);
    }
}
