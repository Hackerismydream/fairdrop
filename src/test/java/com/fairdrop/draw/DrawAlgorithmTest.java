package com.fairdrop.draw;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fairdrop.drop.Drop;
import com.fairdrop.drop.DropSku;
import com.fairdrop.drop.PublishingDrop;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

class DrawAlgorithmTest {
    @Test
    void ranksMatchIndependentVector() throws Exception {
        var mac = DrawAlgorithm.hmac(DrawAlgorithm.bytes("vector-pepper"));
        var entries = new ArrayList<DrawAlgorithm.Entry>();
        for (long user = 11; user <= 14; user++) {
            entries.add(
                    new DrawAlgorithm.Entry(
                            user,
                            DrawAlgorithm.entryRef(mac, 42, user),
                            user < 14 ? "sku:1" : "sku:2",
                            1));
        }
        var results = DrawAlgorithm.rank(42, "0123456789abcdef".repeat(4), entries, key -> 1);
        String csv =
                results.stream()
                        .map(
                                r ->
                                        String.join(
                                                        ",",
                                                        r.entry().bucketKey(),
                                                        Integer.toString(r.rank()),
                                                        r.entry().entryRef(),
                                                        r.score(),
                                                        Boolean.toString(r.won()))
                                                + "\n")
                        .collect(Collectors.joining());
        assertThat(csv)
                .isEqualTo(Files.readString(Path.of("src/test/resources/draw/v1-results.csv")));
    }

    @Test
    void unavailableOrReconfiguredBeaconCannotSubstituteForPromisedRound() {
        var props =
                new DrawProperties(
                        "vector-pepper", "seed-a", 100, 3, java.time.Duration.ofSeconds(5), java.time.Duration.ofSeconds(2), "fixed", java.time.Duration.ofSeconds(1));
        var t = java.time.Clock.fixed(Instant.ofEpochMilli(102999), java.time.ZoneOffset.UTC);
        var before = new FixedBeacon(props, t);
        assertThat(before.read(before.chain(), 2)).isEmpty();
        var boundary = java.time.Clock.offset(t, java.time.Duration.ofMillis(1));
        var available = new FixedBeacon(props, boundary);
        assertThat(available.read(before.chain(), 2))
                .hasValue(new BeaconSource.Value(DrawAlgorithm.hash("fixed:seed-a:2"), null));
        var replacement =
                new FixedBeacon(
                        new DrawProperties("vector-pepper", "seed-b", 100, 3, props.commitLead(), props.freezeMargin(), "fixed", props.cancelGuard()),
                        boundary);
        assertThat(replacement.read(before.chain(), 2)).isEmpty();
    }

    @Test
    void canonicalSnapshotPinsSortedSkusAndFirstEligibleRound() {
        var chain = new BeaconSource.Chain("fixed", "fixture", 100, 3);
        assertThat(chain.roundAtOrAfter(Instant.ofEpochMilli(103000))).isEqualTo(2);
        assertThat(chain.roundAtOrAfter(Instant.ofEpochMilli(103001))).isEqualTo(3);
        var drop = new Drop();
        drop.setId(42L);
        drop.setSkin("trendy-toy");
        var at = LocalDateTime.ofInstant(Instant.ofEpochMilli(103001), DropConfigSnapshot.OFFSET);
        drop.setDrawAt(at);
        drop.setClosesAt(at.minusSeconds(1));
        drop.setOpensAt(at.minusSeconds(2));
        drop.setPaymentWindowMinutes(30);
        var b = DropSku.of(42L, "乙", 2, 1999);
        b.setId(2L);
        var a = DropSku.of(42L, "甲", 1, 230);
        a.setId(1L);
        var view = PublishingDrop.of(drop, List.of(b, a));
        assertThat(view.skus()).extracting(PublishingDrop.Sku::id).containsExactly(1L, 2L);
        var snapshot = DropConfigSnapshot.of(view, chain, 5000);
        String json = snapshot.canonicalJson();
        String expected =
                """
                        {"beacon":{"chain":{"chainHash":"fixture","genesis":100,"period":3,"source":"fixed"},"round":3},"closesAt":"1970-01-01T08:01:42.001+08:00","commitLeadMillis":5000,"drawAt":"1970-01-01T08:01:43.001+08:00","dropId":42,"opensAt":"1970-01-01T08:01:41.001+08:00","paymentWindowMinutes":30,"schemaVersion":1,"skin":"trendy-toy","skus":[{"id":1,"name":"甲","quota":1},{"id":2,"name":"乙","quota":2}]}""";
        assertThat(DropConfigSnapshot.parse(expected).canonicalJson()).isEqualTo(expected);
        assertThat(DrawAlgorithm.hash(expected)).isEqualTo("43e7daeddb46a0b0c4412dd7382d55764c613b576e7aeb6fb59ab67a1c590384");
        expected = """
                {"beacon":{"chain":{"chainHash":"fixture","genesis":100,"period":3,"source":"fixed"},"round":3},"closesAt":"1970-01-01T08:01:42.001+08:00","commitLeadMillis":5000,"drawAt":"1970-01-01T08:01:43.001+08:00","dropId":42,"opensAt":"1970-01-01T08:01:41.001+08:00","paymentWindowMinutes":30,"schemaVersion":2,"skin":"trendy-toy","skus":[{"id":1,"name":"甲","priceCents":230,"quota":1},{"id":2,"name":"乙","priceCents":1999,"quota":2}]}""";
        assertThat(json).isEqualTo(expected);
        assertThat(DrawAlgorithm.hash(json)).isEqualTo("35ca28aaf3d4b76da70478ac98381690bc789ba41d361b93e55aded250795b0d");
        assertThat(DropConfigSnapshot.parse(json)).isEqualTo(snapshot);
        assertThatThrownBy(() -> DropConfigSnapshot.parse("{"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("发售的配置快照损坏");

        var unordered = new PublishingDrop(view.id(), view.skin(), view.opensAt(), view.closesAt(),
                view.drawAt(), view.paymentWindowMinutes(), List.of(view.skus().get(1), view.skus().get(0)));
        String directJson = DropConfigSnapshot.of(unordered, chain, 5000).canonicalJson();
        assertThat(directJson).isEqualTo(expected);
        assertThat(DrawAlgorithm.hash(directJson)).isEqualTo(DrawAlgorithm.hash(json));
    }
}
