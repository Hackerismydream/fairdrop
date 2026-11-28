package com.fairdrop.auth;

import com.fairdrop.auth.sms.SmsGateway;
import com.fairdrop.common.BizException;
import com.fairdrop.config.FairdropProperties;
import com.fairdrop.user.User;
import com.fairdrop.user.UserService;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

/**
 * 短信验证码登录。
 *
 * <p>和原版黑马点评相比改了这几处：同一手机号 60 秒内只能发一次；验证码不进日志；
 * 校验和删除在一个 Lua 脚本里原子完成，用过即失效；最多试错 5 次；登出会删 token。
 */
@Service
public class AuthService {

    public static final String DEV_CODE_NOTICE = "仅限 dev 环境：验证码直接放在响应里方便本地调试，其他环境不会返回该字段";

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final DefaultRedisScript<Long> VERIFY_CODE_SCRIPT = new DefaultRedisScript<>();

    static {
        // 文件名全小写：原版 unlock.lua / unLock.lua 大小写不一致，打成 jar 或在 Linux 上就找不到
        VERIFY_CODE_SCRIPT.setLocation(new ClassPathResource("lua/verify_login_code.lua"));
        VERIFY_CODE_SCRIPT.setResultType(Long.class);
    }

    private final StringRedisTemplate redis;
    private final SmsGateway smsGateway;
    private final TokenStore tokenStore;
    private final UserService userService;
    private final FairdropProperties.Auth config;

    public AuthService(StringRedisTemplate redis, SmsGateway smsGateway, TokenStore tokenStore,
                       UserService userService, FairdropProperties properties) {
        this.redis = redis;
        this.smsGateway = smsGateway;
        this.tokenStore = tokenStore;
        this.userService = userService;
        this.config = properties.auth();
    }

    public SendCodeResult sendCode(String phone) {
        String cooldownKey = RedisKeys.loginCodeCooldown(phone);
        Duration interval = config.codeResendInterval();
        // SET NX EX：判断「60 秒内发过没有」和「记下这次发送」是一条命令，并发请求只有一个能通过
        Boolean first = redis.opsForValue().setIfAbsent(cooldownKey, "1", interval);
        if (!Boolean.TRUE.equals(first)) {
            Long ttl = redis.getExpire(cooldownKey, TimeUnit.SECONDS);
            long retryAfter = ttl == null || ttl < 1 ? 1 : ttl;
            throw BizException.tooManyRequests("CODE_SEND_TOO_FREQUENT",
                    "验证码发送太频繁，请 " + retryAfter + " 秒后再试", retryAfter);
        }

        String code = String.format("%06d", RANDOM.nextInt(1_000_000));
        String codeKey = RedisKeys.loginCode(phone);
        redis.opsForValue().set(codeKey, code, config.codeTtl());
        redis.delete(RedisKeys.loginCodeAttempts(phone));
        try {
            smsGateway.sendLoginCode(phone, code);
        } catch (RuntimeException e) {
            // 没发出去就不占用冷却时间，让用户可以马上重试
            redis.delete(List.of(codeKey, cooldownKey));
            throw e;
        }
        String devCode = smsGateway.echoesCodeToClient() ? code : null;
        return new SendCodeResult(interval.toSeconds(), config.codeTtl().toSeconds(), devCode);
    }

    public LoginResult login(String phone, String code) {
        Long verdict = redis.execute(VERIFY_CODE_SCRIPT,
                List.of(RedisKeys.loginCode(phone), RedisKeys.loginCodeAttempts(phone)),
                code, String.valueOf(config.codeMaxAttempts()), String.valueOf(config.codeTtl().toSeconds()));
        if (verdict == null || verdict != 1L) {
            throw codeRejected(verdict);
        }
        User user = userService.findOrCreateByPhone(phone);
        LoginUser loginUser = new LoginUser(user.getId(), user.getNickname(), user.getRole());
        String token = tokenStore.issue(loginUser);
        return new LoginResult(token, tokenStore.ttl().toSeconds(), user);
    }

    public void logout(String token) {
        tokenStore.revoke(token);
    }

    private static BizException codeRejected(Long verdict) {
        if (verdict != null && verdict == -1L) {
            return BizException.badRequest("CODE_EXPIRED", "验证码已过期或未发送，请重新获取");
        }
        if (verdict != null && verdict == -2L) {
            return BizException.badRequest("CODE_ATTEMPTS_EXCEEDED", "验证码错误次数过多，请重新获取");
        }
        return BizException.badRequest("CODE_MISMATCH", "验证码错误");
    }

    /** @param devCode 仅 dev 环境有值 */
    public record SendCodeResult(long cooldownSeconds, long expiresInSeconds, String devCode) {
    }

    public record LoginResult(String token, long expiresInSeconds, User user) {
    }
}
