package com.fairdrop.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fairdrop.support.IntegrationTestBase;
import com.fairdrop.support.TestData;
import com.fairdrop.user.User;
import com.fairdrop.user.UserMapper;
import com.fairdrop.user.UserRole;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** 管理接口：匿名 401、普通用户 403、管理员 200。原版黑马点评里匿名用户能直接调管理接口。 */
class AdminAccessIntegrationTest extends IntegrationTestBase {

    @Autowired
    private UserMapper userMapper;

    @Test
    void anonymous_gets401() throws Exception {
        mvc.perform(get("/api/admin/drops"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    @Test
    void normalUser_gets403() throws Exception {
        String token = login(TestData.randomPhone());
        mvc.perform(bearer(get("/api/admin/drops"), token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    @Test
    void admin_gets200_afterReLogin() throws Exception {
        String phone = TestData.randomPhone();
        String oldToken = login(phone);
        promoteToAdmin(phone);

        // 角色在登录时写进 token，改了角色要重新登录才生效
        mvc.perform(bearer(get("/api/admin/drops"), oldToken)).andExpect(status().isForbidden());

        redis.delete(RedisKeys.loginCodeCooldown(phone));
        String newToken = login(phone);
        mvc.perform(bearer(get("/api/admin/drops"), newToken)).andExpect(status().isOk());
    }

    /** 路径变形不能绕过管理员检查：要么还是 403，要么根本路由不到（404），绝不能 200。 */
    @ParameterizedTest
    @ValueSource(strings = {
            "/api;x=1/admin/drops",
            "/api/admin;x=1/drops",
            "/api/admin/drops;x=1",
            "/api//admin/drops",
            "/api/admin/drops/",
            "/API/admin/drops"
    })
    void pathTricks_doNotBypassAdminCheck(String path) throws Exception {
        String token = login(TestData.randomPhone());
        int status = mvc.perform(bearer(get(path), token)).andReturn().getResponse().getStatus();
        assertThat(status).as(path).isIn(403, 404);
    }

    private void promoteToAdmin(String phone) {
        userMapper.update(null, new LambdaUpdateWrapper<User>()
                .set(User::getRole, UserRole.ADMIN)
                .eq(User::getPhone, phone));
    }
}
