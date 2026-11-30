package com.fairdrop.auth;

import com.fairdrop.common.DependencyFailures;

import com.fairdrop.config.FairdropProperties;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.RedisOperations;
import org.springframework.data.redis.core.SessionCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** 登录 token 的签发、查询续期和吊销。token 是不透明的随机串，服务端在 Redis 里查它对应谁。 */
@Component
public class TokenStore {

    private static final Logger log = LoggerFactory.getLogger(TokenStore.class);
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();

    private final StringRedisTemplate redis;
    private final Duration ttl;

    public TokenStore(StringRedisTemplate redis, FairdropProperties properties) {
        this.redis = redis;
        this.ttl = properties.auth().tokenTtl();
    }

    /** 签发新 token。HSET 和 EXPIRE 放在同一个 MULTI 里，不会留下没有过期时间的 token。 */
    public String issue(LoginUser user) {
        String token = newToken();
        String key = RedisKeys.loginToken(token);
        Map<String, String> fields = user.toHash();
        redis.execute(new SessionCallback<List<Object>>() {
            @Override
            @SuppressWarnings({"unchecked", "rawtypes"})
            public List<Object> execute(RedisOperations operations) throws DataAccessException {
                operations.multi();
                operations.opsForHash().putAll(key, fields);
                operations.expire(key, ttl);
                return operations.exec();
            }
        });
        return token;
    }

    /** 32 字节随机数，base64url 编码。压测的批量签发（{@link BenchTokenIssuer}）也用它，两边格式一致。 */
    static String newToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return ENCODER.encodeToString(bytes);
    }

    /** 查 token 对应的用户；查到就把有效期续满。 */
    public Optional<LoginUser> findAndRefresh(String token) {
        String key = RedisKeys.loginToken(token);
        Map<Object, Object> hash = redis.opsForHash().entries(key);
        if (hash.isEmpty()) {
            return Optional.empty();
        }
        Optional<LoginUser> user = LoginUser.fromHash(hash);
        if (user.isPresent()) {
            // 如果这期间 token 刚被登出删除，EXPIRE 对不存在的 key 不起作用，不会把它“救活”
            try {
                redis.expire(key, ttl);
            } catch (RuntimeException ex) {
                var match = DependencyFailures.classify(ex).orElseThrow(() -> ex);
                log.warn("{}", DependencyFailures.describe(match, ex, DependencyFailures.requestOperation()));
            }
        }
        return user;
    }

    /** 吊销 token（登出）。删除后同一个 token 立即失效。 */
    public void revoke(String token) {
        redis.delete(RedisKeys.loginToken(token));
    }

    public Duration ttl() {
        return ttl;
    }
}
