package com.fairdrop.registration;

import com.fairdrop.config.FairdropProperties;
import com.fairdrop.drop.Drop;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/**
 * 登记在 Redis 这一侧的全部操作：预热登记窗口、执行 register.lua、读去重位、首次受理记录和 Redis 时钟，
 * 以及核对模式的状态、按库重建、退出（见 {@link RegistrationVerifyRecovery}）。
 */
@Component
public class RegistrationGate {

    private static final Logger log = LoggerFactory.getLogger(RegistrationGate.class);
    /** 按库重建时每批写多少人（一批一个 pipeline）。 */
    private static final int RESTORE_CHUNK = 1000;

    /** 用户 id（稠密的自增编号）直接当 BitMap 偏移量，SETBIT 的偏移量上限是 2^32-1。项目不换分布式 ID，不需要另发稠密编号。 */
    static final long MAX_BIT_OFFSET = (1L << 32) - 1;

    @SuppressWarnings("rawtypes")
    private static final DefaultRedisScript<List> REGISTER_SCRIPT = new DefaultRedisScript<>();

    private static final DefaultRedisScript<Long> WARM_SCRIPT = new DefaultRedisScript<>();
    private static final DefaultRedisScript<Long> LEAVE_VERIFY_SCRIPT = new DefaultRedisScript<>();

    static {
        REGISTER_SCRIPT.setLocation(new ClassPathResource("lua/register.lua"));
        REGISTER_SCRIPT.setResultType(List.class);
        WARM_SCRIPT.setLocation(new ClassPathResource("lua/warm_window.lua"));
        WARM_SCRIPT.setResultType(Long.class);
        LEAVE_VERIFY_SCRIPT.setLocation(new ClassPathResource("lua/verify_leave.lua"));
        LEAVE_VERIFY_SCRIPT.setResultType(Long.class);
    }

    private final StringRedisTemplate redis;
    private final ZoneId zone;
    private final RegistrationProperties config;
    private final RegistrationMapper registrationMapper;

    public RegistrationGate(StringRedisTemplate redis, FairdropProperties properties, RegistrationProperties config,
                            RegistrationMapper registrationMapper) {
        this.redis = redis;
        this.zone = properties.zone();
        this.config = config;
        this.registrationMapper = registrationMapper;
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
     * @param verify            这场发售在核对模式（只有 BROKER_CONFIRM）：执行脚本的 Redis 进程不是预热它的那个，
     *                          可能缺了最近的写入。这时「新登记」和首次受理记录都不能拿来回答成功，只认库里的行
     * @param enteredVerify     这一次执行刚让这场发售进入核对模式
     */
    public record Result(Verdict verdict, long redisTimeMillis, long firstSkuId, long firstAcceptedAtMs,
                         boolean publishPermit, long answeredAtNanos, boolean verify, boolean enteredVerify) {
    }

    /**
     * 核对模式的状态，给退出流程用。
     *
     * @param verifySince 最近一次进入核对模式（换进程）时 Redis 的时间，原样的字符串，退出时用它做比较；
     *                    不在核对模式时是 null
     * @param windowRunId 登记窗口里记的 runId
     * @param redisNowMs  Redis 当前时间（不在核对模式时没读，是 0）
     * @param runId       当前这个 Redis 进程的 run_id（不在核对模式时没读，是 null）
     */
    public record VerifyState(String verifySince, String windowRunId, long redisNowMs, String runId) {
        public boolean verifying() {
            return verifySince != null;
        }

        public long verifySinceMs() {
            return Long.parseLong(verifySince);
        }

        /** 窗口记的就是当前进程：verifySince 是从这个进程接手时算的。不是的话，要等下一次登记脚本重记。 */
        public boolean stampedByCurrentProcess() {
            return runId.equals(windowRunId);
        }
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
                Long.toString(dropId), Long.toString(skuId), Long.toString(config.confirmTimeout().toMillis()),
                config.verify().restartExemption() ? "1" : "0");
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
            return new Result(verdict, now, 0, 0, false, answeredAt, false, false);
        }
        if (reply.size() != 6) {
            throw new IllegalStateException("register.lua 返回值不对: " + reply);
        }
        long verify = ((Number) reply.get(5)).longValue();
        if (verify == 2) {
            log.warn("登记进入核对模式：dropId={} 执行脚本的 Redis 进程不是预热这场发售的那个（切过主或者重启过），"
                    + "它可能缺了最近的去重位和首次受理记录。退出之前，登记只按库里的行回答成功", dropId);
        }
        return new Result(verdict, now, ((Number) reply.get(2)).longValue(), ((Number) reply.get(3)).longValue(),
                ((Number) reply.get(4)).longValue() == 1, answeredAt, verify != 0, verify == 2);
    }

    /**
     * 把发售的开放、截止时间写进 Redis（覆盖旧值），并给窗口、去重位、首次受理记录设上过期时间（截止后 redis-retention）。
     * 窗口第一次建出来时记下当前 Redis 进程的 run_id，之后的预热不改它（见 warm_window.lua）。
     * 窗口原来不在、库里却已经有这场发售的登记：从核对模式开始。
     */
    public void warm(Drop drop) {
        long opensAt = toEpochMillis(drop.getOpensAt());
        long closesAt = toEpochMillis(drop.getClosesAt());
        long expireAt = closesAt + config.redisRetention().toMillis();
        boolean hasRows = registrationMapper.existsByDrop(drop.getId());
        Long entered = redis.execute(WARM_SCRIPT,
                List.of(RegistrationKeys.window(drop.getId()), RegistrationKeys.bitmap(drop.getId()),
                        RegistrationKeys.firstAccept(drop.getId())),
                Long.toString(opensAt), Long.toString(closesAt), Long.toString(expireAt), hasRows ? "1" : "0");
        if (entered != null && entered == 1) {
            log.warn("登记进入核对模式：dropId={} Redis 里没有登记窗口，库里却已经有登记，这个 Redis 丢过这场发售的数据",
                    drop.getId());
        }
    }

    /** 这场发售是不是在核对模式。 */
    public boolean isVerifying(long dropId) {
        return redis.opsForHash().hasKey(RegistrationKeys.window(dropId), "verifySince");
    }

    /** 不在核对模式时只读一次窗口；在的话再读 Redis 时间和当前进程的 run_id。 */
    public VerifyState verifyState(long dropId) {
        List<Object> fields = redis.opsForHash().multiGet(RegistrationKeys.window(dropId),
                List.of("verifySince", "runId"));
        String since = text(fields.get(0));
        if (since == null) {
            return new VerifyState(null, text(fields.get(1)), 0, null);
        }
        return new VerifyState(since, text(fields.get(1)), redisTimeMillis(), currentRunId());
    }

    private static String text(Object value) {
        return value == null ? null : value.toString();
    }

    /**
     * 按库重建：库里每一行，把去重位设上、首次受理记录改成库里的款式和受理时间（覆盖 Redis 里原来的）。
     * 库里的一行写进去就不会再变，所以拿它覆盖总是对的。
     */
    public void restoreFromDb(long dropId, List<Registration> rows) {
        byte[] bitmap = bytes(RegistrationKeys.bitmap(dropId));
        byte[] first = bytes(RegistrationKeys.firstAccept(dropId));
        for (int from = 0; from < rows.size(); from += RESTORE_CHUNK) {
            List<Registration> chunk = rows.subList(from, Math.min(rows.size(), from + RESTORE_CHUNK));
            redis.executePipelined((RedisCallback<Object>) c -> {
                for (Registration r : chunk) {
                    c.stringCommands().setBit(bitmap, r.getUserId(), true);
                    c.hashCommands().hSet(first, bytes(Long.toString(r.getUserId())),
                            bytes(r.getSkuId() + ":" + toEpochMillis(r.getAcceptedAt())));
                }
                return null;
            });
        }
    }

    /** 退出核对模式。verifySince、当前进程、窗口记的进程都和开始检查时一样才退出，见 verify_leave.lua。 */
    public boolean leaveVerify(long dropId, String verifySince, String runId) {
        Long done = redis.execute(LEAVE_VERIFY_SCRIPT, List.of(RegistrationKeys.window(dropId)), verifySince, runId);
        return done != null && done == 1;
    }

    /** 当前连着的这个 Redis 进程的 run_id。 */
    public String currentRunId() {
        Properties info = redis.execute((RedisCallback<Properties>) c -> c.serverCommands().info("server"));
        String runId = info == null ? null : info.getProperty("run_id");
        if (runId == null) {
            throw new IllegalStateException("读不到 Redis 的 run_id");
        }
        return runId;
    }

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    public boolean isMarked(long dropId, long userId) {
        return Boolean.TRUE.equals(redis.opsForValue().getBit(RegistrationKeys.bitmap(dropId), userId));
    }

    /** 首次受理记录；没有（没登记过，或者是加首次受理记录之前留下的去重位）就返回 null。 */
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
