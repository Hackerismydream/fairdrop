package com.fairdrop.registration.readiness;

import com.fairdrop.registration.RegistrationProperties;
import java.util.Map;
import org.springframework.data.redis.connection.stream.StreamInfo.XInfoGroup;
import org.springframework.data.redis.connection.stream.StreamInfo.XInfoStream;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/** 查对照组 Stream 的积压：XINFO GROUPS（pending、lag）+ XINFO STREAM + 死信 Stream 的 XLEN。 */
@Component
public class StreamBacklogProbe {

    private final StringRedisTemplate redis;
    private final RegistrationProperties.Stream config;

    public StreamBacklogProbe(StringRedisTemplate redis, RegistrationProperties properties) {
        this.redis = redis;
        this.config = properties.stream();
    }

    public StreamBacklog backlog() {
        String key = config.key();
        String group = config.group();
        try {
            Long deadLength = redis.opsForStream().size(config.deadLetterKey());
            long dead = deadLength == null ? 0 : deadLength;
            if (!Boolean.TRUE.equals(redis.hasKey(key))) {
                // Stream 还没建过（消费者启动时会建），说明从没写进过东西
                return new StreamBacklog(key, group, 0, 0, 0, dead, null);
            }
            XInfoStream info = redis.opsForStream().info(key);
            XInfoGroup g = redis.opsForStream().groups(key).stream()
                    .filter(x -> group.equals(x.groupName()))
                    .findFirst()
                    .orElse(null);
            if (g == null) {
                // 有 Stream 没消费组：里面的条目一条都没被投递过
                return new StreamBacklog(key, group, info.streamLength(), 0, info.streamLength(), dead, null);
            }
            long undelivered = lag(g.getRaw(), g.lastDeliveredId(), info.lastGeneratedId());
            return new StreamBacklog(key, group, info.streamLength(), g.pendingCount(), undelivered, dead, null);
        } catch (RuntimeException e) {
            return StreamBacklog.failed(key, group, "读 Stream 信息失败: " + e.getClass().getSimpleName());
        }
    }

    /**
     * Redis 7 的 XINFO GROUPS 带 lag 字段：还没投递给这个组的条目数。Redis 算不出来时它是 nil，
     * 这时退一步：消费组读到的最后一条就是 Stream 最后生成的一条，说明没有未投递的；否则记为 -1（未知）。
     */
    static long lag(Map<String, Object> raw, String lastDeliveredId, String lastGeneratedId) {
        Object lag = raw.get("lag");
        if (lag instanceof Number n) {
            return n.longValue();
        }
        if (lag instanceof String s && !s.isEmpty()) {
            return Long.parseLong(s);
        }
        if (lag instanceof byte[] b && b.length > 0) {
            return Long.parseLong(new String(b, java.nio.charset.StandardCharsets.UTF_8));
        }
        return lastDeliveredId != null && lastDeliveredId.equals(lastGeneratedId) ? 0 : -1;
    }
}
