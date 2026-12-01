package com.fairdrop.fcfs.domain;

import java.util.*;

public final class StockBuckets {
    public static long sellable(long released, long restocks, long live) {
        long result = Math.subtractExact(Math.addExact(released, restocks), live);
        if (result < 0) throw new IllegalStateException("可售数量为负");
        return result;
    }

    public static Map<String, Long> distribute(long quantity, int buckets, int percent) {
        long pool = quantity / 100 * percent + quantity % 100 * percent / 100;
        long rest = quantity - pool;
        var result = new LinkedHashMap<String, Long>();
        result.put("pool", pool);
        for (int i = 0; i < buckets; i++)
            result.put(Integer.toString(i), rest / buckets + (i < rest % buckets ? 1 : 0));
        return result;
    }

    public static List<String> sources(int n, int target) {
        var sources = new ArrayList<String>();
        sources.add("pool");
        for (int i = 1; i < n; i++) sources.add(Integer.toString((target + i) % n));
        return sources;
    }

    private StockBuckets() {}
}
