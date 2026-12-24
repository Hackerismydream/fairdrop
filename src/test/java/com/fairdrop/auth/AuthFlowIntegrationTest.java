package com.fairdrop.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fairdrop.support.IntegrationTestBase;
import com.fairdrop.support.TestData;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

/** 发码 → 登录 → 带 token 访问 → 续期 → 登出，全程走真实 Redis 和 MySQL。 */
class AuthFlowIntegrationTest extends IntegrationTestBase {

    @Test
    void sendCode_outsideDev_doesNotEchoCode() throws Exception {
        String phone = TestData.randomPhone();
        mvc.perform(post("/api/auth/code").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\":\"" + phone + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cooldownSeconds").value(60))
                .andExpect(jsonPath("$.expiresInSeconds").value(300))
                .andExpect(jsonPath("$.devCode").doesNotExist())
                .andExpect(jsonPath("$.devNotice").doesNotExist());
        assertThat(sms.lastCodeFor(phone)).matches("\\d{6}");
    }

    @Test
    void sendCode_twiceWithin60Seconds_isRejectedWith429() throws Exception {
        String phone = TestData.randomPhone();
        sendCode(phone);
        mvc.perform(post("/api/auth/code").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\":\"" + phone + "\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.code").value("CODE_SEND_TOO_FREQUENT"));
    }

    @Test
    void sendCode_invalidPhone_isRejected() throws Exception {
        mvc.perform(post("/api/auth/code").contentType(MediaType.APPLICATION_JSON).content("{\"phone\":\"12345\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.errors[0].field").value("phone"));
    }

    @Test
    void login_thenAccessProtectedEndpoint() throws Exception {
        String phone = TestData.randomPhone();
        String token = login(phone);

        mvc.perform(bearer(get("/api/users/me"), token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("USER"))
                .andExpect(jsonPath("$.phone").value(phone.substring(0, 3) + "****" + phone.substring(7)))
                .andExpect(jsonPath("$.realNameVerified").value(false));
    }

    @Test
    void protectedEndpoint_withoutValidToken_returns401() throws Exception {
        mvc.perform(get("/api/users/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        mvc.perform(bearer(get("/api/users/me"), "not-a-token")).andExpect(status().isUnauthorized());
        // 格式对、但 Redis 里没有
        mvc.perform(bearer(get("/api/users/me"), "A".repeat(43))).andExpect(status().isUnauthorized());
    }

    @Test
    void publicEndpoints_areOpenToAnonymous() throws Exception {
        mvc.perform(get("/api/drops")).andExpect(status().isOk()).andExpect(jsonPath("$.serverTime").exists());
        mvc.perform(get("/api/stores")).andExpect(status().isOk());
    }

    @Test
    void code_isSingleUse() throws Exception {
        String phone = TestData.randomPhone();
        String code = sendCode(phone);
        String body = "{\"phone\":\"" + phone + "\",\"code\":\"" + code + "\"}";
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CODE_EXPIRED"));
    }

    @Test
    void code_isInvalidatedAfterTooManyWrongAttempts() throws Exception {
        String phone = TestData.randomPhone();
        String code = sendCode(phone);
        String wrong = code.equals("000000") ? "111111" : "000000";
        for (int i = 1; i <= 4; i++) {
            mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                            .content("{\"phone\":\"" + phone + "\",\"code\":\"" + wrong + "\"}"))
                    .andExpect(jsonPath("$.code").value("CODE_MISMATCH"));
        }
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\":\"" + phone + "\",\"code\":\"" + wrong + "\"}"))
                .andExpect(jsonPath("$.code").value("CODE_ATTEMPTS_EXCEEDED"));
        // 第 5 次错过之后，正确的验证码也不能用了
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\":\"" + phone + "\",\"code\":\"" + code + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CODE_EXPIRED"));
    }

    @Test
    void tokenTtl_isRefreshed_onProtectedAndPublicRequests() throws Exception {
        String token = login(TestData.randomPhone());
        String key = RedisKeys.loginToken(token);

        redis.expire(key, 100, TimeUnit.SECONDS);
        mvc.perform(bearer(get("/api/users/me"), token)).andExpect(status().isOk());
        assertThat(redis.getExpire(key, TimeUnit.SECONDS)).isGreaterThan(1700);

        // 公开接口也会续期：第一层拦截器拦所有路径
        redis.expire(key, 100, TimeUnit.SECONDS);
        mvc.perform(bearer(get("/api/drops"), token)).andExpect(status().isOk());
        assertThat(redis.getExpire(key, TimeUnit.SECONDS)).isGreaterThan(1700);
    }

    @Test
    void threadLocal_isClearedAfterRequest() throws Exception {
        String token = login(TestData.randomPhone());
        // MockMvc 在当前线程里执行请求，请求结束后 ThreadLocal 应该已被 afterCompletion 清掉
        mvc.perform(bearer(get("/api/users/me"), token)).andExpect(status().isOk());
        assertThat(UserContext.get()).isNull();
    }

    @Test
    void logout_deletesTokenFromRedis() throws Exception {
        String token = login(TestData.randomPhone());
        assertThat(redis.hasKey(RedisKeys.loginToken(token))).isTrue();

        mvc.perform(bearer(post("/api/auth/logout"), token)).andExpect(status().isOk());

        assertThat(redis.hasKey(RedisKeys.loginToken(token))).isFalse();
        mvc.perform(bearer(get("/api/users/me"), token)).andExpect(status().isUnauthorized());
    }

    @Test
    void logout_requiresLogin() throws Exception {
        mvc.perform(post("/api/auth/logout")).andExpect(status().isUnauthorized());
    }
}
