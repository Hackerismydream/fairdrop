package com.fairdrop.skin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fairdrop.support.IntegrationTestBase;
import com.fairdrop.support.TestData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * GET /api/skin 是给前端选外壳用的公开接口。加了它之后，管理接口的鉴权不能跟着放宽：
 * 匿名照样 401，普通用户照样 403，路径变形照样绕不过去。
 */
class SkinApiIntegrationTest extends IntegrationTestBase {

    @Test
    void anonymous_getsTheConfiguredSkin() throws Exception {
        mvc.perform(get("/api/skin"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.skin").value("trendy-toy"))
                // 只回外壳 id，不带别的配置
                .andExpect(jsonPath("$.length()").value(1));
    }

    @Test
    void invalidToken_stillGetsTheSkin() throws Exception {
        mvc.perform(bearer(get("/api/skin"), "not-a-real-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.skin").value("trendy-toy"));
    }

    @Test
    void adminRoutes_stillRequireLogin() throws Exception {
        mvc.perform(get("/api/admin/drops"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        mvc.perform(post("/api/admin/stores"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/drops/1/draw-readiness"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void adminRoutes_stillRequireAdmin() throws Exception {
        String token = login(TestData.randomPhone());
        mvc.perform(bearer(get("/api/admin/stores"), token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mvc.perform(bearer(get("/api/admin/drops/1/draw-readiness"), token))
                .andExpect(status().isForbidden());
    }

    /** 匿名用户的路径变形：要么 401，要么根本路由不到（404），绝不能 200。普通用户的见 AdminAccessIntegrationTest。 */
    @ParameterizedTest
    @ValueSource(strings = {
            "/api;x=1/admin/drops",
            "/api/admin;x=1/drops",
            "/api/admin/drops;x=1",
            "/api//admin/drops",
            "/api/admin/drops/",
            "/API/admin/drops",
            "/api;x=1/admin/stores",
            "/api//admin/stores"
    })
    void anonymousPathTricks_doNotBypassAdminCheck(String path) throws Exception {
        int status = mvc.perform(get(path)).andReturn().getResponse().getStatus();
        assertThat(status).as(path).isIn(401, 404);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/api;x=1/admin/stores",
            "/api//admin/stores",
            "/api/admin/stores;x=1",
            "/api//admin/drops/1/draw-readiness"
    })
    void userPathTricks_onOtherAdminRoutes_doNotBypassAdminCheck(String path) throws Exception {
        String token = login(TestData.randomPhone());
        int status = mvc.perform(bearer(get(path), token)).andReturn().getResponse().getStatus();
        assertThat(status).as(path).isIn(403, 404);
    }
}
