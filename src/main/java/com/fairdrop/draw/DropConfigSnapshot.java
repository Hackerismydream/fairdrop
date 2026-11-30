package com.fairdrop.draw;

import com.fairdrop.drop.Drop;
import com.fairdrop.drop.DropSku;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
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
    public record Sku(long id, String name, int quota) {}

    public record Beacon(BeaconSource.Chain chain, long round) {}

    static final ZoneOffset OFFSET = ZoneOffset.ofHours(8);
    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSSxxx");
    private static final JsonMapper JSON =
            JsonMapper.builder().enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY).build();

    public static DropConfigSnapshot of(
            Drop drop, List<DropSku> skus, BeaconSource.Chain chain, long leadMillis) {
        List<Sku> sorted =
                skus.stream()
                        .sorted(Comparator.comparing(DropSku::getId))
                        .map(s -> new Sku(s.getId(), s.getName(), s.getTotalQuota()))
                        .toList();
        return new DropConfigSnapshot(
                1,
                drop.getId(),
                drop.getSkin(),
                time(drop.getOpensAt()),
                time(drop.getClosesAt()),
                time(drop.getDrawAt()),
                drop.getPaymentWindowMinutes(),
                sorted,
                new Beacon(chain, chain.roundAtOrAfter(drop.getDrawAt().toInstant(OFFSET))),
                leadMillis);
    }

    public Instant freezeAt() {
        return beacon.chain.time(beacon.round).minusMillis(commitLeadMillis);
    }

    static String time(LocalDateTime local) {
        return TIME.format(local.atOffset(OFFSET));
    }

    static String time(Instant instant) {
        return TIME.format(instant.atOffset(OFFSET));
    }

    public String canonicalJson() {
        return json(this);
    }

    static String json(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    public static DropConfigSnapshot parse(String json) {
        try {
            return JSON.readValue(json, DropConfigSnapshot.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("发售的配置快照损坏", e);
        }
    }
}
