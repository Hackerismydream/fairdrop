package com.fairdrop.fcfs;

import static org.assertj.core.api.Assertions.assertThat;

import com.fairdrop.fcfs.domain.*;

import org.junit.jupiter.api.Test;

import java.util.*;

class OrderBalanceTest {
    @Test
    void inFlightReturnsDoNotMasqueradeAsLostOrders() {
        var facts =
                List.of(
                        new Ledger.OrderFact("live", 1, 42, null),
                        new Ledger.OrderFact("new", 2, 42, "NEW"),
                        new Ledger.OrderFact("counted", 3, 42, "COUNTED"),
                        new Ledger.OrderFact("done", 4, 42, "DONE"));
        var expected = Set.of("live", "new", "counted");
        assertThat(OrderBalance.compare(42, 2, facts, Set.of("live"), expected).matches()).isTrue();
        var wrongSold = OrderBalance.compare(42, 3, facts, Set.of("live"), expected);
        assertThat(wrongSold.expected()).isEqualTo(2);
        assertThat(wrongSold.actual()).isEqualTo(3);
        var swapped =
                OrderBalance.compare(
                        42, 2, facts, Set.of("live"), Set.of("done", "new", "counted"));
        assertThat(swapped.differentOrders()).containsExactlyInAnyOrder("live", "done");
        assertThat(swapped.matches()).isFalse();
    }
}
