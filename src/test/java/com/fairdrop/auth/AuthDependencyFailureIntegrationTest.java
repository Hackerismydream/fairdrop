package com.fairdrop.auth;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fairdrop.support.IntegrationTestBase;
import com.fairdrop.support.TestData;
import com.fairdrop.support.Toxiproxy;
import io.lettuce.core.RedisCommandExecutionException;
import io.lettuce.core.RedisCommandTimeoutException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.RedisSystemException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

@DirtiesContext
class AuthDependencyFailureIntegrationTest extends IntegrationTestBase {
    @MockitoSpyBean TokenStore tokens;
    @MockitoSpyBean StringRedisTemplate redisTemplate;

    private static QueryTimeoutException timeout() {
        return new QueryTimeoutException("redis", new RedisCommandTimeoutException("command"));
    }

    private void checkRoutes(String token) throws Exception {
        for (String path : new String[]{"/api/users/me", "/api/admin/stores"}) {
            mvc.perform(bearer(get(path), token)).andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("SERVICE_BUSY"))
                    .andExpect(jsonPath("$.detail").value("服务繁忙，请稍后重试"))
                    .andExpect(header().string("Retry-After", "1"));
        }
        mvc.perform(bearer(get("/api/stores"), token)).andExpect(status().isOk());
        mvc.perform(get("/api/users/me")).andExpect(status().isUnauthorized());
    }

    @Test
    void tokenLookupTimeoutDistinguishesProtectedAndPublicRoutes() throws Exception {
        doThrow(timeout()).when(tokens).findAndRefresh(anyString());
        checkRoutes("A".repeat(43));
    }

    @Test
    void delayedRedisRepliesStillAllowAnonymousBrowsing() throws Exception {
        String token = login(TestData.randomPhone());
        Toxiproxy.addDownstreamLatency(Toxiproxy.REDIS_APP_PROXY, "auth-latency", 2500);
        try {
            checkRoutes(token);
        } finally {
            Toxiproxy.removeToxic(Toxiproxy.REDIS_APP_PROXY, "auth-latency");
        }
    }

    @Test
    void tokenLookupWrongTypeRemainsAnInternalError() throws Exception {
        doThrow(new RedisSystemException("command", new RedisCommandExecutionException("WRONGTYPE")))
                .when(tokens).findAndRefresh(anyString());
        mvc.perform(bearer(get("/api/stores"), "A".repeat(43))).andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"));
    }

    @Test
    void successfulLookupSurvivesExpiryTimeout() throws Exception {
        String token = login(TestData.randomPhone());
        var ttl = tokens.ttl();
        String key = RedisKeys.loginToken(token);
        // 签发 token 时也会 EXPIRE；这里只核对本次请求里的续期。
        clearInvocations(redisTemplate);
        doThrow(timeout()).when(redisTemplate).expire(key, ttl);
        mvc.perform(bearer(get("/api/users/me"), token)).andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("USER"));
        verify(redisTemplate).expire(key, ttl);
    }

    @Test
    void loginReportsUnavailableAfterConsumingTheCode() throws Exception {
        String phone = TestData.randomPhone();
        String code = sendCode(phone);
        doThrow(timeout()).when(tokens).issue(any());
        String body = "{\"phone\":\"" + phone + "\",\"code\":\"" + code + "\"}";
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("SERVICE_BUSY"))
                .andExpect(header().string("Retry-After", "1"));
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(jsonPath("$.code").value("CODE_EXPIRED"));
    }
}
