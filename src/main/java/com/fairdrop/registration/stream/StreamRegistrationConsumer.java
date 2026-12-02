package com.fairdrop.registration.stream;

import com.fairdrop.common.DependencyFailures;
import com.fairdrop.registration.Registration;
import com.fairdrop.registration.RegistrationGate;
import com.fairdrop.registration.RegistrationProperties;
import com.fairdrop.registration.RegistrationWriter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.RedisSystemException;
import org.springframework.data.redis.connection.RedisStreamCommands.XClaimOptions;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.PendingMessage;
import org.springframework.data.redis.connection.stream.PendingMessages;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * REDIS_STREAM（对照组）的消费端：XREADGROUP 每次最多读 batch-size 条 → 批量写库 → XACK + XDEL。
 *
 * <ul>
 *   <li>读空了就睡 poll-interval 再读，所以一批最多等这么久。不用 XREADGROUP BLOCK：没有连接池时，
 *       Spring Data Redis 每次阻塞读都要新建一条专用连接。</li>
 *   <li>别的消费者（比如挂掉的实例）领走超过 claim-idle 还没确认的消息，用 XCLAIM 转给自己处理；
 *       投递超过 max-deliveries 次的直接进死信 Stream。</li>
 *   <li>写库时的数据类错误（坏行）写进死信 Stream，再从主 Stream 确认掉。库整体写不进去时不进死信：
 *       {@link RegistrationWriter} 在这个线程上退避重试，这批一直是 pending，库恢复后写进去再确认；
 *       消费者停止时放弃，这批留在 pending 里，之后被认领重试。</li>
 *   <li>确认之后 XDEL，Stream 不会无限变长（Redis 是 noeviction，满了写不进去）。只删已经投递过的条目，
 *       不影响 XINFO GROUPS 里 lag 的计算。</li>
 * </ul>
 * 两种确认模式下它都在跑：切换模式后，另一种模式留下的消息也能被消费掉。
 */
@Component
public class StreamRegistrationConsumer implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(StreamRegistrationConsumer.class);

    private final StringRedisTemplate redis;
    private final RegistrationWriter writer;
    private final RegistrationGate gate;
    private final RegistrationProperties.Stream config;
    private final int batchSize;
    private final boolean autoStartup;
    private final String consumerName = "consumer-" + UUID.randomUUID();

    private volatile boolean running;
    private Thread worker;
    private long nextClaimAt;

    public StreamRegistrationConsumer(StringRedisTemplate redis, RegistrationWriter writer, RegistrationGate gate,
                                      RegistrationProperties properties) {
        this.redis = redis;
        this.writer = writer;
        this.gate = gate;
        this.config = properties.stream();
        this.batchSize = properties.consumer().batchSize();
        this.autoStartup = properties.consumer().enabled();
    }

    @Override
    public synchronized void start() {
        if (running) {
            return;
        }
        boolean groupReady = initializeGroup();
        running = true;
        nextClaimAt = 0;
        worker = new Thread(() -> loop(groupReady), "registration-stream-consumer");
        worker.setDaemon(true);
        worker.start();
    }

    @Override
    public synchronized void stop() {
        running = false;
        Thread t = worker;
        if (t != null) {
            try {
                t.join(config.pollInterval().toMillis() + 5000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        worker = null;
        try {
            // 自己名下没有待确认的消息就把自己从消费组里删掉，免得消费者列表越积越长
            PendingMessages mine = redis.opsForStream().pending(config.key(),
                    Consumer.from(config.group(), consumerName), Range.unbounded(), 1);
            if (mine.isEmpty()) {
                redis.opsForStream().deleteConsumer(config.key(), Consumer.from(config.group(), consumerName));
            }
        } catch (RuntimeException e) {
            log.debug("退出时清理 Stream 消费者失败：{}", e.toString());
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public boolean isAutoStartup() {
        return autoStartup;
    }

    private boolean initializeGroup() {
        try {
            ensureGroup();
            return true;
        } catch (RuntimeException failure) {
            if (DependencyFailures.classify(failure)
                    .filter(m -> m.dependency() == DependencyFailures.Dependency.REDIS).isEmpty()) throw failure;
            log.warn("Stream 消费组暂不可用，消费线程稍后重试");
            return false;
        }
    }

    private void loop(boolean groupReady) {
        while (running) {
            try {
                if (!groupReady) {
                    ensureGroup();
                    groupReady = true;
                }
                if (System.currentTimeMillis() >= nextClaimAt) {
                    claimIdle();
                    nextClaimAt = System.currentTimeMillis() + config.claimInterval().toMillis();
                }
                @SuppressWarnings("unchecked")
                List<MapRecord<String, Object, Object>> records = redis.opsForStream().read(
                        Consumer.from(config.group(), consumerName),
                        StreamReadOptions.empty().count(batchSize),
                        StreamOffset.create(config.key(), ReadOffset.lastConsumed()));
                if (records == null || records.isEmpty()) {
                    Thread.sleep(config.pollInterval().toMillis());
                    continue;
                }
                process(records);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (RedisSystemException e) {
                if (String.valueOf(e.getMostSpecificCause().getMessage()).contains("NOGROUP")) {
                    // 下一轮在重试边界内重建组，期间再次断连仍会退避。
                    groupReady = false;
                } else {
                    backoff(e);
                }
            } catch (RuntimeException e) {
                backoff(e);
            }
        }
    }

    private void backoff(RuntimeException e) {
        log.warn("Stream 登记消费出错，1 秒后重试：{}", e.toString());
        try {
            Thread.sleep(1000);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            running = false;
        }
    }

    /** 处理一批：解析 → 写库 → 失败的进死信 → 全部 XACK + XDEL。 */
    void process(List<MapRecord<String, Object, Object>> records) throws InterruptedException {
        List<MapRecord<String, Object, Object>> parsed = new ArrayList<>(records.size());
        List<Registration> rows = new ArrayList<>(records.size());
        List<RecordId> done = new ArrayList<>(records.size());
        for (MapRecord<String, Object, Object> record : records) {
            try {
                rows.add(toRegistration(record.getValue()));
                parsed.add(record);
            } catch (IllegalArgumentException e) {
                deadLetter(record, "格式不对: " + e.getMessage());
                done.add(record.getId());
            }
        }
        RegistrationWriter.Outcome outcome;
        try {
            outcome = writer.write(rows, () -> running);
        } catch (RegistrationWriter.Abandoned e) {
            log.warn("消费者在停止，登记写库还没成功：这批 {} 条留在 pending 里，之后认领重试", rows.size());
            // 格式不对、已经写进死信的那几条照样确认掉
            acknowledgeAndDelete(done);
            return;
        }
        for (int i = 0; i < parsed.size(); i++) {
            if (outcome.failed().get(i)) {
                deadLetter(parsed.get(i), outcome.lastError());
            }
            done.add(parsed.get(i).getId());
        }
        acknowledgeAndDelete(done);
    }

    private void claimIdle() throws InterruptedException {
        PendingMessages pending = redis.opsForStream().pending(config.key(), config.group(), Range.unbounded(),
                batchSize);
        List<RecordId> claimable = new ArrayList<>();
        List<RecordId> exhausted = new ArrayList<>();
        for (PendingMessage p : pending) {
            if (p.getElapsedTimeSinceLastDelivery().compareTo(config.claimIdle()) < 0) {
                continue;
            }
            if (p.getTotalDeliveryCount() >= config.maxDeliveries()) {
                exhausted.add(p.getId());
            } else {
                claimable.add(p.getId());
            }
        }
        if (!exhausted.isEmpty()) {
            List<MapRecord<String, Object, Object>> poisoned = claim(exhausted);
            for (MapRecord<String, Object, Object> r : poisoned) {
                deadLetter(r, "投递超过 " + config.maxDeliveries() + " 次仍未确认");
            }
            acknowledgeAndDelete(exhausted);
        }
        if (!claimable.isEmpty()) {
            List<MapRecord<String, Object, Object>> claimed = claim(claimable);
            log.info("从别的 Stream 消费者接手 {} 条超时未确认的登记", claimed.size());
            if (!claimed.isEmpty()) {
                process(claimed);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private List<MapRecord<String, Object, Object>> claim(List<RecordId> ids) {
        return redis.opsForStream().claim(config.key(), config.group(), consumerName,
                XClaimOptions.minIdle(config.claimIdle()).ids(ids.toArray(RecordId[]::new)));
    }

    private void acknowledgeAndDelete(List<RecordId> ids) {
        if (ids.isEmpty()) {
            return;
        }
        RecordId[] array = ids.toArray(RecordId[]::new);
        redis.opsForStream().acknowledge(config.key(), config.group(), array);
        redis.opsForStream().delete(config.key(), array);
    }

    private void deadLetter(MapRecord<String, Object, Object> record, String reason) {
        Map<String, String> fields = new HashMap<>();
        record.getValue().forEach((k, v) -> fields.put(String.valueOf(k), String.valueOf(v)));
        fields.put("sourceId", record.getId().getValue());
        fields.put("error", reason == null ? "unknown" : reason);
        redis.opsForStream().add(config.deadLetterKey(), fields);
        log.warn("Stream 登记进死信：id={} 原因={}", record.getId().getValue(), reason);
    }

    private Registration toRegistration(Map<Object, Object> fields) {
        long dropId = parse(fields, "dropId");
        long userId = parse(fields, "userId");
        long skuId = parse(fields, "skuId");
        long acceptedAtMs = parse(fields, "acceptedAtMs");
        if (dropId < 1 || userId < 1 || skuId < 1 || acceptedAtMs < 1) {
            throw new IllegalArgumentException("字段不合法");
        }
        return Registration.of(dropId, userId, skuId, gate.toBusinessTime(acceptedAtMs));
    }

    private static long parse(Map<Object, Object> fields, String name) {
        Object v = fields.get(name);
        if (v == null) {
            throw new IllegalArgumentException("缺字段 " + name);
        }
        try {
            return Long.parseLong(v.toString());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("字段 " + name + " 不是整数");
        }
    }

    /** 建消费组（Stream 不存在就一起建）。从 0 开始读：建组之前已经写进去的登记也不会漏。 */
    private void ensureGroup() {
        try {
            redis.opsForStream().createGroup(config.key(), ReadOffset.from("0"), config.group());
        } catch (RedisSystemException e) {
            Throwable cause = e.getMostSpecificCause();
            if (cause.getMessage() == null || !cause.getMessage().contains("BUSYGROUP")) {
                throw e;
            }
        }
    }
}
