package com.fairdrop.fcfs.infrastructure;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.fairdrop.fcfs.domain.*;

import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.*;
import org.springframework.data.redis.core.script.*;
import org.springframework.stereotype.Component;

import java.time.*;
import java.util.*;

@Component
class RedisStockStore implements StockStore {
    private final StringRedisTemplate redis;

    RedisStockStore(StringRedisTemplate redis) {
        this.redis = redis;
    }

    private static <T> RedisScript<T> script(String name, Class<T> type) {
        var script = new DefaultRedisScript<T>();
        script.setLocation(new ClassPathResource("lua/fcfs_" + name + ".lua"));
        script.setResultType(type);
        return script;
    }

    private static final RedisScript<String> PURCHASE = script("purchase", String.class),
            TRANSITION = script("transition", String.class);
    private static final RedisScript<Long> TRANSFER = script("transfer", Long.class),
            WARM = script("warm", Long.class);
    private static final RedisScript<Long> NOW =
            RedisScript.of(
                    "local t=redis.call('TIME');return t[1]*1000+math.floor(t[2]/1000)",
                    Long.class);
    private static final RedisScript<Long> UNLOCK =
            RedisScript.of(
                    "if redis.call('GET',KEYS[1])==ARGV[1] then return redis.call('DEL',KEYS[1])"
                            + " end return 0",
                    Long.class);

    private String base(long s, String b) {
        return "fcfs:{" + s + ":" + b + "}:";
    }

    private String marker(long s, long sku) {
        return "fcfs:{" + s + "}:soldout:" + sku;
    }

    private static final RedisScript<List> SNAPSHOT = script("snapshot", List.class);

    public BucketSnapshot snapshot(Sale sale, String bucket) {
        String k = base(sale.id(), bucket);
        List<?> result = redis.execute(SNAPSHOT, List.of(k + "stock", k + "resv"));
        List<?> stocks = (List<?>) result.get(0), reservations = (List<?>) result.get(1);
        Map<Long, Long> quantities = new HashMap<>();
        for (int i = 0; i < stocks.size(); i += 2)
            quantities.put(
                    Long.valueOf(stocks.get(i).toString()),
                    Long.valueOf(stocks.get(i + 1).toString()));
        var entries = new ArrayList<Reservation.Entry>();
        for (int i = 0; i < reservations.size(); i += 2)
            entries.add(
                    Reservation.decode(
                            sale,
                            Long.parseLong(reservations.get(i).toString()),
                            bucket,
                            reservations.get(i + 1).toString()));
        return new BucketSnapshot(bucket, quantities, entries);
    }

    public Instant now() {
        return Instant.ofEpochMilli(redis.execute(NOW, List.of()));
    }

    public void warm(Sale s, String b, Map<Long, Long> counts, List<Long> users) {
        String base = base(s.id(), b), expiry = "" + s.expiry();
        var keys = List.of(base + "win", base + "stock", base + "dedupe");
        var args =
                new ArrayList<String>(
                        List.of(
                                "stock",
                                expiry,
                                "" + s.opensAt().toInstant(Sale.OFFSET).toEpochMilli(),
                                "" + s.closesAt().toInstant(Sale.OFFSET).toEpochMilli()));
        for (var e : counts.entrySet()) {
            args.add(e.getKey().toString());
            args.add(e.getValue().toString());
        }
        if (redis.execute(WARM, keys, args.toArray()) == 0) return;
        for (int i = 0; i < users.size(); i += 1000) {
            args = new ArrayList<>(List.of("users", expiry));
            for (long u : users.subList(i, Math.min(users.size(), i + 1000))) args.add("" + u);
            redis.execute(WARM, keys, args.toArray());
        }
        redis.execute(WARM, keys, "ready", expiry);
    }

    public void cancel(Sale s) {
        for (int i = 0; i < s.stockBuckets(); i++) {
            String k = base(s.id(), "" + i) + "win";
            redis.opsForHash().put(k, "cancelled", "1");
            redis.expireAt(k, Instant.ofEpochSecond(s.expiry()));
        }
    }

    public String reserve(Sale s, long user, long sku, String no) {
        String k = base(s.id(), s.bucket(user));
        return redis.execute(
                PURCHASE,
                List.of(k + "win", k + "stock", k + "dedupe", k + "resv"),
                "" + user,
                "" + sku,
                no);
    }

    public String transition(Reservation r, String action, long grace) {
        String k = base(r.saleId(), r.stockBucket());
        return redis.execute(
                TRANSITION,
                List.of(k + "resv", k + "stock", k + "dedupe", k + "receipts", k + "reclaims"),
                "" + r.userId(),
                r.orderNo(),
                action,
                "" + grace,
                "" + r.skuId());
    }

    public List<Reservation.Entry> scan(Sale s, String b) {
        var entries = new LinkedHashMap<String, Reservation.Entry>();
        try (var cursor =
                redis.opsForHash()
                        .scan(
                                base(s.id(), b) + "resv",
                                ScanOptions.scanOptions().count(500).build())) {
            cursor.forEachRemaining(
                    e ->
                            entries.put(
                                    e.getKey().toString(),
                                    Reservation.decode(
                                            s,
                                            Long.parseLong(e.getKey().toString()),
                                            b,
                                            e.getValue().toString())));
        }
        return List.copyOf(entries.values());
    }

    public Set<Long> availableSkus(Sale sale) {
        var reply =
                redis.executePipelined(
                        (RedisCallback<Object>)
                                connection -> {
                                    for (String bucket :
                                            StockBuckets.distribute(0, sale.stockBuckets(), 0)
                                                    .keySet()) {
                                        connection
                                                .hashCommands()
                                                .hGetAll(
                                                        (base(sale.id(), bucket) + "stock")
                                                                .getBytes(UTF_8));
                                    }
                                    return null;
                                });
        Set<Long> available = new HashSet<>();
        for (Object values : reply)
            ((Map<?, ?>) values)
                    .forEach(
                            (sku, n) -> {
                                if (Long.parseLong(n.toString()) > 0)
                                    available.add(Long.valueOf(sku.toString()));
                            });
        return Set.copyOf(available);
    }

    public List<Reservation> pending(Collection<Sale> sales, long user) {
        var list = List.copyOf(sales);
        if (list.isEmpty()) return List.of();
        var values =
                redis.executePipelined(
                        (RedisCallback<Object>)
                                connection -> {
                                    for (var s : list)
                                        connection
                                                .hashCommands()
                                                .hGet(
                                                        (base(s.id(), s.bucket(user)) + "resv")
                                                                .getBytes(UTF_8),
                                                        Long.toString(user).getBytes(UTF_8));
                                    return null;
                                });
        var result = new ArrayList<Reservation>();
        for (int i = 0; i < list.size(); i++)
            if (values.get(i) != null) {
                var s = list.get(i);
                result.add(
                        Reservation.decode(s, user, s.bucket(user), values.get(i).toString())
                                .order());
            }
        return result;
    }

    public Long remaining(long s, String b, long sku) {
        Object n = redis.opsForHash().get(base(s, b) + "stock", "" + sku);
        return n == null ? null : Long.valueOf(n.toString());
    }

    public boolean soldOut(long s, long sku) {
        return Boolean.TRUE.equals(redis.hasKey(marker(s, sku)));
    }

    public void soldOutBriefly(long s, long sku) {
        redis.opsForValue().set(marker(s, sku), "1", Duration.ofSeconds(1));
    }

    public boolean lock(long s, String b, long sku, String token) {
        return Boolean.TRUE.equals(
                redis.opsForValue()
                        .setIfAbsent(base(s, b) + "xlock:" + sku, token, Duration.ofSeconds(2)));
    }

    public void unlock(long s, String b, long sku, String token) {
        redis.execute(UNLOCK, List.of(base(s, b) + "xlock:" + sku), token);
    }

    private long transfer(Transfer t, String b, long n, String action) {
        String k = base(t.saleId(), b);
        return redis.execute(
                TRANSFER,
                List.of(k + "stock", k + "xfer"),
                t.transferNo(),
                "" + t.skuId(),
                "" + n,
                action);
    }

    private static final RedisScript<String> SEQUENCE = script("sequence", String.class);

    public String nextSequence(Sale sale, String bucket, long minimum) {
        return redis.execute(
                SEQUENCE,
                List.of(base(sale.id(), bucket) + "xseq"),
                Long.toString(minimum),
                Long.toString(sale.expiry()));
    }

    public long take(Transfer t) {
        return transfer(
                t,
                t.fromBucket(),
                t.requested(),
                t.fromBucket().equals("pool") ? "pool" : "bucket");
    }

    public void give(Transfer t, long n) {
        transfer(t, t.toBucket(), n, "give");
    }
}
