package com.fairdrop.auth;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.data.redis.connection.ReturnType;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * 只给压测用（bench profile）：一次签发几万个登录 token。
 *
 * <p>{@link TokenStore#issue} 每签一个都要开一个 MULTI，没有连接池时每次都新建一条 Redis 连接，签 10 万个会把本机的
 * 临时端口耗尽。这里改成流水线，每个 token 用一个小脚本原子地写 Hash 和过期时间，和 issue 的效果一样：
 * key、字段、有效期都取自 {@link RedisKeys}、{@link LoginUser#toHash()}、{@link TokenStore#ttl()}，不另写一份格式。
 */
@Component
@Profile("bench")
public class BenchTokenIssuer {

    /** ARGV[1] 有效期毫秒，后面是 Hash 的字段和值交替排列。 */
    private static final byte[] SCRIPT = ("redis.call('HSET', KEYS[1], unpack(ARGV, 2)) "
            + "redis.call('PEXPIRE', KEYS[1], ARGV[1]) return 1").getBytes(StandardCharsets.UTF_8);
    private static final int CHUNK = 2000;

    private final StringRedisTemplate redis;
    private final TokenStore tokenStore;

    public BenchTokenIssuer(StringRedisTemplate redis, TokenStore tokenStore) {
        this.redis = redis;
        this.tokenStore = tokenStore;
    }

    /** @return 和 users 一一对应的 token */
    public List<String> issueAll(List<LoginUser> users) {
        byte[] ttlMs = Long.toString(tokenStore.ttl().toMillis()).getBytes(StandardCharsets.UTF_8);
        List<String> tokens = new ArrayList<>(users.size());
        for (int from = 0; from < users.size(); from += CHUNK) {
            List<LoginUser> chunk = users.subList(from, Math.min(users.size(), from + CHUNK));
            List<String> chunkTokens = new ArrayList<>(chunk.size());
            for (int i = 0; i < chunk.size(); i++) {
                chunkTokens.add(TokenStore.newToken());
            }
            redis.executePipelined((RedisCallback<Object>) connection -> {
                for (int i = 0; i < chunk.size(); i++) {
                    Map<String, String> fields = chunk.get(i).toHash();
                    byte[][] keysAndArgs = new byte[2 + fields.size() * 2][];
                    keysAndArgs[0] = RedisKeys.loginToken(chunkTokens.get(i)).getBytes(StandardCharsets.UTF_8);
                    keysAndArgs[1] = ttlMs;
                    int k = 2;
                    for (Map.Entry<String, String> e : fields.entrySet()) {
                        keysAndArgs[k++] = e.getKey().getBytes(StandardCharsets.UTF_8);
                        keysAndArgs[k++] = e.getValue().getBytes(StandardCharsets.UTF_8);
                    }
                    connection.scriptingCommands().eval(SCRIPT, ReturnType.INTEGER, 1, keysAndArgs);
                }
                return null;
            });
            tokens.addAll(chunkTokens);
        }
        return tokens;
    }
}
