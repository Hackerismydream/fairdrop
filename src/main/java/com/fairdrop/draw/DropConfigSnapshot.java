package com.fairdrop.draw;

import com.fairdrop.drop.PublishingDrop;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;

public record DropConfigSnapshot(
        int schemaVersion,
        long dropId,
        String skin,
        String opensAt,
        String closesAt,
        String drawAt,
        int paymentWindowMinutes,
        List<Sku> skus,
        Beacon beacon,
        long commitLeadMillis) {
    public record Sku(long id, String name, int quota,
                      @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Integer priceCents) {}

    public record Beacon(BeaconSource.Chain chain, long round) {}

    static final ZoneOffset OFFSET = ZoneOffset.ofHours(8);
    public static DropConfigSnapshot of(
            PublishingDrop drop, BeaconSource.Chain chain, long leadMillis) {
        List<Sku> sorted =
                drop.skus().stream()
                        .sorted(Comparator.comparingLong(PublishingDrop.Sku::id))
                        .map(s -> new Sku(s.id(), s.name(), s.totalQuota(), s.priceCents()))
                        .toList();
        return new DropConfigSnapshot(
                2,
                drop.id(),
                drop.skin(),
                time(drop.opensAt()),
                time(drop.closesAt()),
                time(drop.drawAt()),
                drop.paymentWindowMinutes(),
                sorted,
                new Beacon(chain, chain.roundAtOrAfter(drop.drawAt().toInstant(OFFSET))),
                leadMillis);
    }

    public Instant freezeAt() {
        return beacon.chain.time(beacon.round).minusMillis(commitLeadMillis);
    }

    static String time(LocalDateTime local) {
        return DrawJson.time(local.toInstant(OFFSET));
    }

    static String time(Instant instant) {
        return DrawJson.time(instant);
    }

    public String canonicalJson() {
        return json(this);
    }

    static String json(Object value) {
        return DrawJson.canonical(value);
    }

    public static DropConfigSnapshot parse(String json) {
        try {
            var snapshot = DrawJson.parse(json, DropConfigSnapshot.class);
            if ((snapshot.schemaVersion != 1 && snapshot.schemaVersion != 2) || snapshot.skus.stream().anyMatch(s ->
                    snapshot.schemaVersion == 1 ? s.priceCents != null : s.priceCents == null || s.priceCents < 0 || s.priceCents > 10_000_000)) {
                throw new IllegalArgumentException("快照版本或价格无效");
            }
            return snapshot;
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("发售的配置快照损坏", e);
        }
    }
}
