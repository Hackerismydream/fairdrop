package com.fairdrop.draw;

import com.fairdrop.drop.DropQueryService;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.stream.Collectors;

@Service
public class DrawOutcomes {
    public record Bucket(String bucketKey, long skuId, int quota, int size) {}

    public record Winner(String bucketKey, int bucketRank, long userId) {}

    private record BucketSize(String bucketKey, int size) {}

    private final JdbcClient db;
    private final DrawConfiguration configs;
    private final DropQueryService drops;

    DrawOutcomes(JdbcClient db, DrawConfiguration configs, DropQueryService drops) {
        this.db = db;
        this.configs = configs;
        this.drops = drops;
    }

    public List<Long> publishedDropIds() {
        var ids =
                db.sql("SELECT drop_id FROM fd_draw WHERE status='PUBLISHED' AND round_no=1")
                        .query(Long.class)
                        .list();
        return List.copyOf(drops.statusesInActiveSkin(ids).keySet());
    }

    public DropConfigSnapshot pinnedSnapshot(long dropId) {
        return configs.stored(dropId).orElseThrow().snapshot();
    }

    public List<Bucket> buckets(long dropId) {
        Map<String, Integer> sizes =
                db
                        .sql(
                                """
                                SELECT bucket_key, COUNT(*) AS size FROM fd_draw_result
                                WHERE drop_id=? AND round_no=1 GROUP BY bucket_key
                                """)
                        .param(dropId)
                        .query(BucketSize.class)
                        .list()
                        .stream()
                        .collect(Collectors.toMap(BucketSize::bucketKey, BucketSize::size));
        return pinnedSnapshot(dropId).skus().stream()
                .map(
                        s -> {
                            String key = bucketKey(s.id());
                            return new Bucket(key, s.id(), s.quota(), sizes.getOrDefault(key, 0));
                        })
                .toList();
    }

    public static String bucketKey(long skuId) {
        return "sku:" + skuId;
    }

    public List<Winner> winners(long dropId) {
        return db.sql(
                        """
SELECT bucket_key,bucket_rank,user_id FROM fd_draw_result WHERE drop_id=? AND round_no=1
AND won=1 ORDER BY bucket_key,bucket_rank
""")
                .param(dropId)
                .query(Winner.class)
                .list();
    }

    public OptionalLong userAt(long dropId, String bucketKey, int rank) {
        return db
                .sql(
                        "SELECT user_id FROM fd_draw_result WHERE drop_id=? AND round_no=1 AND"
                            + " bucket_key=? AND bucket_rank=?")
                .params(dropId, bucketKey, rank)
                .query(Long.class)
                .optional()
                .stream()
                .mapToLong(Long::longValue)
                .findFirst();
    }
}
