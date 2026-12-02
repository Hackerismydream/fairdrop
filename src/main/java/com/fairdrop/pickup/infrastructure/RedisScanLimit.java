package com.fairdrop.pickup.infrastructure;

import com.fairdrop.pickup.domain.ScanLimit;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
class RedisScanLimit implements ScanLimit {
    private static final DefaultRedisScript<Long> COUNT =
            new DefaultRedisScript<>(
                    """
                    local n = redis.call('INCR',KEYS[1])
                    if n == 1 then redis.call('EXPIRE',KEYS[1],60) end
                    return n
                    """,
                    Long.class);
    private final StringRedisTemplate redis;

    RedisScanLimit(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public boolean allow(long userId) {
        return redis.execute(COUNT, List.of("pickup:scan:" + userId)) <= 120;
    }
}
