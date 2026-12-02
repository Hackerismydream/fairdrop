package com.fairdrop.cache.infrastructure;

import com.fairdrop.cache.application.PageStorage;
import com.fairdrop.cache.domain.PageVersion;
import com.fairdrop.drop.DropView;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;

import org.slf4j.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Repository;

import java.time.Duration;
import java.util.List;
import java.util.function.Supplier;

@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
        name = "fairdrop.cache.enabled",
        matchIfMissing = true)
@Repository
class RedisPages implements PageStorage {
    private static final Logger log = LoggerFactory.getLogger(RedisPages.class);
    private static final Duration SHARED_TTL = Duration.ofMinutes(10);
    private final Cache<Long, DropView> local =
            Caffeine.newBuilder()
                    .maximumSize(4096)
                    .expireAfterWrite(Duration.ofSeconds(30))
                    .build();
    private static final DefaultRedisScript<Long> CHANGE =
            new DefaultRedisScript<>(
                    """
                    if ARGV[1] == '' then redis.call('DEL',KEYS[1])
                    else redis.call('HSET',KEYS[1],ARGV[5],ARGV[1])
                         redis.call('EXPIRE',KEYS[1],ARGV[2]) end
                    return redis.call('PUBLISH',ARGV[3],ARGV[4])
                    """,
                    Long.class);
    private static final DefaultRedisScript<Long> FILL =
            new DefaultRedisScript<>(
                    """
                    local inserted = redis.call('HSETNX',KEYS[1],ARGV[1],ARGV[2])
                    if inserted == 1 then redis.call('EXPIRE',KEYS[1],ARGV[3]) end
                    return inserted
                    """,
                    Long.class);
    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;
    private final String channel;

    RedisPages(
            StringRedisTemplate redis,
            ObjectMapper mapper,
            @Value("${spring.data.redis.database:0}") int db) {
        this.redis = redis;
        this.mapper = mapper;
        this.channel = "drop-page:changes:" + db;
    }

    private static String key(long id) {
        return "drop-page:v1:" + id;
    }

    private static String field(PageVersion version) {
        return version.skin() + ":" + version.status() + ":" + version.closesAt();
    }

    @Override
    public DropView read(long id, PageVersion version, Supplier<DropView> loader) {
        var hit = local.getIfPresent(id);
        if (matches(hit, id, version)) {
            log.debug("page local hit id={}", id);
            return hit;
        }
        try {
            String json = redis.<String, String>opsForHash().get(key(id), field(version));
            if (json != null) {
                hit = mapper.readValue(json, DropView.class);
                if (matches(hit, id, version)) {
                    log.debug("page shared hit id={}", id);
                    local.put(id, hit);
                    return hit;
                }
            }
        } catch (DataAccessException | JsonProcessingException ex) {
            log.debug("发售缓存读取失败 id={}", id, ex);
            return loader.get();
        }
        var fresh = loader.get();
        try {
            // 延迟的旧读取不能覆盖已预热的值。即使在 DEL 后回填，版本检查仍会拒绝旧值。
            redis.execute(
                    FILL,
                    List.of(key(id)),
                    field(version),
                    encode(fresh),
                    Long.toString(SHARED_TTL.toSeconds()));
        } catch (DataAccessException ex) {
            log.debug("发售缓存回填失败 id={}", id, ex);
        }
        local.put(id, fresh);
        return fresh;
    }

    private boolean matches(DropView hit, long id, PageVersion v) {
        return hit != null
                && hit.id() == id
                && hit.skin().equals(v.skin())
                && hit.status().name().equals(v.status())
                && hit.closesAt().equals(v.closesAt());
    }

    private String encode(DropView page) {
        try {
            return mapper.writeValueAsString(page);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException(ex);
        }
    }

    public void change(long id, DropView warm) {
        local.invalidate(id);
        try {
            redis.execute(
                    CHANGE,
                    List.of(key(id)),
                    warm == null ? "" : encode(warm),
                    Long.toString(SHARED_TTL.toSeconds()),
                    channel,
                    Long.toString(id),
                    warm == null
                            ? ""
                            : field(
                                    new PageVersion(
                                            warm.skin(), warm.status().name(), warm.closesAt())));
        } catch (DataAccessException ex) {
            log.warn("发售状态已提交，缓存未刷新 id={}", id);
        }
    }

    public void evictLocal(long id) {
        boolean resident = local.asMap().remove(id) != null;
        log.debug("page subscriber evicted id={} resident={}", id, resident);
    }
}
