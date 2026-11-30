package com.fairdrop.fcfs;

import static org.assertj.core.api.Assertions.*;

import com.fairdrop.fcfs.domain.*;

import org.junit.jupiter.api.Test;

class StockBucketsTest {
    @Test
    void distributionConservesEvenWhenQuotaPlusRestocksExceedsInt() {
        for (long qty :
                new long[] {
                    0, 1, 2, 31, 32, 33, Integer.MAX_VALUE, (long) Integer.MAX_VALUE + 1000000
                }) {
            for (int percent : new int[] {0, 20, 50}) {
                var buckets = StockBuckets.distribute(qty, 32, percent);
                assertThat(buckets.get("pool")).isEqualTo(qty * percent / 100);
                assertThat(buckets.values().stream().mapToLong(Long::longValue).sum())
                        .isEqualTo(qty);
                assertThat(buckets.get("0") - buckets.get("31")).isBetween(0L, 1L);
            }
        }
        assertThat(StockBuckets.sources(4, 2)).containsExactly("pool", "3", "0", "1");
        assertThatThrownBy(() -> StockBuckets.sellable(2, 1, 4))
                .isInstanceOf(IllegalStateException.class);
    }
}
