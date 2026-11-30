package com.fairdrop.draw;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.function.ToIntFunction;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

public final class DrawAlgorithm {
    private DrawAlgorithm() {}

    public record Entry(long userId, String entryRef, String bucketKey, int seats) {
        String csv() {
            return entryRef + "," + bucketKey + "," + seats + "\n";
        }
    }

    public record Result(Entry entry, String score, int rank, boolean won) {}

    private record Scored(Entry entry, String score) {}

    public static String hash(String text) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(bytes(text)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    static Mac hmac(byte[] key) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    static String entryRef(Mac mac, long dropId, long userId) {
        return HexFormat.of().formatHex(mac.doFinal(bytes(dropId + ":" + userId)), 0, 8);
    }

    static List<Result> rank(
            long dropId, String seed, List<Entry> entries, ToIntFunction<String> quotas) {
        Mac mac = hmac(HexFormat.of().parseHex(seed));
        List<Scored> sorted = new ArrayList<>(entries.size());
        for (Entry e : entries) {
            String score = HexFormat.of().formatHex(mac.doFinal(bytes(dropId + ":" + e.entryRef)));
            sorted.add(new Scored(e, score));
        }
        sorted.sort(
                Comparator.comparing((Scored s) -> s.entry.bucketKey)
                        .thenComparing(Scored::score)
                        .thenComparing(s -> s.entry.entryRef));
        List<Result> results = new ArrayList<>(entries.size());
        String bucket = null;
        int rank = 0;
        int quota = 0;
        for (Scored s : sorted) {
            if (!s.entry.bucketKey.equals(bucket)) {
                bucket = s.entry.bucketKey;
                rank = 0;
                quota = quotas.applyAsInt(bucket);
            }
            rank++;
            results.add(new Result(s.entry, s.score, rank, rank <= quota));
        }
        return results;
    }
}
