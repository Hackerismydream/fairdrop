package com.fairdrop.registration;

import com.fairdrop.config.FairdropProperties;
import com.fairdrop.drop.Drop;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.RedisOperations;
import org.springframework.data.redis.core.SessionCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/**
 * 登记在 Redis 这一侧的全部操作：预热登记窗口、执行 register.lua、读去重位、首次受理记录和 Redis 时钟。
 */
@Component
public class RegistrationGate {

    /** 用户 id 直接当 BitMap 偏移量。SETBIT 的偏移量上限是 2^32-1；以后换成雪花 id，要另发一个稠密的用户编号。 */
    static final long MAX_BIT_OFFSET = (1L << 32) - 1;

    @SuppressWarnings("rawtypes")
    private static final DefaultRedisScript<List> REGISTER_SCRIPT = new DefaultRedisScript<>();

    static {
        REGISTER_SCRIPT.setLocation(new ClassPathResource("lua/register.lua"));
        REGISTER_SCRIPT.setResultType(List.class);
    }

    private final StringRedisTemplate redis;
    private final ZoneId zone;
    private final RegistrationProperties config;

    public RegistrationGate(StringRedisTemplate redis, FairdropProperties properties, RegistrationProperties config) {
        this.redis = redis;
        this.zone = properties.zone();
        this.config = config;
    }

    public enum Verdict {
        /** 新登记：去重位刚从 0 变成 1。 */
        NEW,
        /** 去重位本来就在，这次选的款式和首次受理时一样。 */
        EXISTS,
        /** 去重位本来就在，这次选的款式和首次受理时不一样。 */
        SKU_LOCKED,
        NOT_OPEN, CLOSED, WINDOW_MISSING
    }

    /**
     * @param redisTimeMillis   脚本执行时 Redis 的时间
     * @param firstSkuId        首次受理的款式（NEW 时就是这次的款式）；NOT_OPEN / CLOSED 时为 0
     * @param firstAcceptedAtMs 首次受理时 Redis 的时间（NEW 时等于 redisTimeMillis），用作受理时间；
     *                          重发、回显都用它，不用这一次的时间
     * @param publishPermit     BROKER_CONFIRM 下这次能不能发消息：NEW 时总能；EXISTS 时只有抢到重发冷却才能
     * @param answeredAtNanos   脚本返回时本机的 System.nanoTime()：这次请求的确认截止时刻从这里算。
     *                          用单调时钟，不拿 Redis 时间和本机时钟相减，免得两边的时钟偏差变成超时
     */
    public record Result(Verdict verdict, long redisTimeMillis, long firstSkuId, long firstAcceptedAtMs,
                         boolean publishPermit, long answeredAtNanos) {
    }

    /** 首次受理记录：款式和受理时间（Redis 时钟，epoch 毫秒）。 */
    public record FirstAccept(long skuId, long acceptedAtMs) {
    }

    /**
     * 受理一次登记。窗口没预热时，用传进来的发售（刚从数据库读出来的）预热后再试一次。
     */
    public Result tryAccept(Drop drop, long userId, long skuId, AckMode mode) {
        if (userId < 1 || userId > MAX_BIT_OFFSET) {
            throw new IllegalArgumentException("用户 id 超出 BitMap 偏移量范围: " + userId);
        }
        Result result = run(drop.getId(), userId, skuId, mode);
        if (result.verdict() == Verdict.WINDOW_MISSING) {
            warm(drop);
            result = run(drop.getId(), userId, skuId, mode);
            if (result.verdict() == Verdict.WINDOW_MISSING) {
                throw new IllegalStateException("登记窗口预热后仍然读不到，dropId=" + drop.getId());
            }
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    private Result run(long dropId, long userId, long skuId, AckMode mode) {
        boolean stream = mode == AckMode.REDIS_STREAM;
        // BROKER_CONFIRM 只带同一场发售的 key，都用 {dropId} 作 hash tag，在 Redis Cluster 下落在同一个 slot。
        // 对照组多带一个所有发售共用的 Stream key，Cluster 下会报 CROSSSLOT，对照组只按单机 Redis 用
        List<String> keys = new ArrayList<>(List.of(RegistrationKeys.window(dropId), RegistrationKeys.bitmap(dropId),
                RegistrationKeys.firstAccept(dropId), RegistrationKeys.resendCooldown(dropId, userId)));
        if (stream) {
            keys.add(config.stream().key());
        }
        // 重发冷却和确认超时一样长：上一条发出去的消息到这时一定已经有结果（确认了，或者已经回了 202）
        List<Object> reply = redis.execute(REGISTER_SCRIPT, keys,
                Long.toString(userId), stream ? "stream" : "broker",
                Long.toString(dropId), Long.toString(skuId), Long.toString(config.confirmTimeout().toMillis()));
        long answeredAt = System.nanoTime();
        if (reply == null || reply.size() < 2) {
            throw new IllegalStateException("register.lua 返回值不对: " + reply);
        }
        long code = ((Number) reply.get(0)).longValue();
        long now = ((Number) reply.get(1)).longValue();
        Verdict verdict = switch ((int) code) {
            case 1 -> Verdict.NEW;
            case 0 -> Verdict.EXISTS;
            case -4 -> Verdict.SKU_LOCKED;
            case -1 -> Verdict.NOT_OPEN;
            case -2 -> Verdict.CLOSED;
            case -3 -> Verdict.WINDOW_MISSING;
            default -> throw new IllegalStateException("register.lua 返回了未知结果码: " + code);
        };
        if (code < 0 && code != -4) {
            return new Result(verdict, now, 0, 0, false, answeredAt);
        }
        if (reply.size() != 5) {
            throw new IllegalStateException("register.lua 返回值不对: " + reply);
        }
        return new Result(verdict, now, ((Number) reply.get(2)).longValue(), ((Number) reply.get(3)).longValue(),
                ((Number) reply.get(4)).longValue() == 1, answeredAt);
    }

    /**
     * 把发售的开放、截止时间写进 Redis（覆盖旧值），并给窗口、去重位、首次受理记录设上过期时间（截止后 redis-retention）。
     * 去重位顺手用 SETBIT 0 0 建出来、首次受理记录用一个 field 0 建出来，这样过期时间从一开始就在，
     * 脚本里往已有的 key 上写不会把过期时间弄丢；用户 id 从 1 开始，偏移量 0 和 field 0 不会被用到。
     */
    public void warm(Drop drop) {
        long opensAt = toEpochMillis(drop.getOpensAt());
        long closesAt = toEpochMillis(drop.getClosesAt());
        long expireAt = closesAt + config.redisRetention().toMillis();
        String window = RegistrationKeys.window(drop.getId());
        String bitmap = RegistrationKeys.bitmap(drop.getId());
        String first = RegistrationKeys.firstAccept(drop.getId());
        redis.execute(new SessionCallback<List<Object>>() {
            @Override
            @SuppressWarnings({"unchecked", "rawtypes"})
            public List<Object> execute(RedisOperations operations) throws DataAccessException {
                operations.multi();
                operations.opsForHash().put(window, "opensAtMs", Long.toString(opensAt));
                operations.opsForHash().put(window, "closesAtMs", Long.toString(closesAt));
                operations.expireAt(window, Instant.ofEpochMilli(expireAt));
                operations.opsForValue().setBit(bitmap, 0, false);
                operations.expireAt(bitmap, Instant.ofEpochMilli(expireAt));
                operations.opsForHash().put(first, "0", "");
                operations.expireAt(first, Instant.ofEpochMilli(expireAt));
                return operations.exec();
            }
        });
    }

    public boolean isMarked(long dropId, long userId) {
        return Boolean.TRUE.equals(redis.opsForValue().getBit(RegistrationKeys.bitmap(dropId), userId));
    }

    /** 首次受理记录；没有（没登记过，或者是这一版之前留下的去重位）就返回 null。 */
    public FirstAccept firstAccept(long dropId, long userId) {
        Object value = redis.opsForHash().get(RegistrationKeys.firstAccept(dropId), Long.toString(userId));
        if (value == null) {
            return null;
        }
        String text = value.toString();
        int sep = text.indexOf(':');
        return new FirstAccept(Long.parseLong(text.substring(0, sep)), Long.parseLong(text.substring(sep + 1)));
    }

    /** 去重位里 1 的个数。只用于监控对比，不是登记人数的事实来源：切主会丢位，确认失败的人也有位。 */
    public long bitCount(long dropId) {
        Long count = redis.execute((RedisCallback<Long>) c ->
                c.stringCommands().bitCount(RegistrationKeys.bitmap(dropId).getBytes(StandardCharsets.UTF_8)));
        return count == null ? 0 : count;
    }

    /** Redis 的当前时间（毫秒）。判断截止一律用它，和 register.lua 看的是同一个时钟。 */
    public long redisTimeMillis() {
        Long ms = redis.execute((RedisCallback<Long>) c -> c.serverCommands().time(TimeUnit.MILLISECONDS));
        if (ms == null) {
            throw new IllegalStateException("读不到 Redis TIME");
        }
        return ms;
    }

    public long toEpochMillis(LocalDateTime businessTime) {
        return businessTime.atZone(zone).toInstant().toEpochMilli();
    }

    public LocalDateTime toBusinessTime(long epochMillis) {
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMillis), zone);
    }
}
