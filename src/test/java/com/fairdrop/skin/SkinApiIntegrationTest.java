package com.fairdrop.skin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fairdrop.support.IntegrationTestBase;
import com.fairdrop.support.TestData;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.web.server.LocalServerPort;

/**
 * GET /api/skin 是给前端选外壳用的公开接口。加了它之后，管理接口的鉴权不能跟着放宽：
 * 匿名照样 401，普通用户照样 403，路径变形照样绕不过去。
 */
class SkinApiIntegrationTest extends IntegrationTestBase {

    @LocalServerPort
    private int port;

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

    /**
     * 上面两组走 MockMvc，不经过 Tomcat 自己的 URL 处理（去分号参数、双斜杠、. 和 ..）。这里用真实 HTTP 再打一遍：
     * 路径原样发出去，匿名的要么 401 要么 404，普通用户的要么 403 要么 404，绝不能 2xx。
     */
    @ParameterizedTest
    @ValueSource(strings = {
            "/api;x=1/admin/drops",
            "/api/admin;x=1/stores",
            "/api/admin/drops;x=1",
            "/api//admin/drops",
            "/api//admin/stores",
            "/api/./admin/drops",
            "/api/x/../admin/stores",
            "/api/%2e/admin/drops"
    })
    void pathTricksOverRealHttp_doNotBypassAdminCheck(String path) throws Exception {
        String token = login(TestData.randomPhone());
        HttpClient http = HttpClient.newHttpClient();
        URI uri = URI.create("http://localhost:" + port + path);

        int anonymous = http.send(HttpRequest.newBuilder(uri).GET().build(),
                HttpResponse.BodyHandlers.discarding()).statusCode();
        assertThat(anonymous).as("匿名 " + path).isIn(401, 404);

        int user = http.send(HttpRequest.newBuilder(uri).header("Authorization", "Bearer " + token).GET().build(),
                HttpResponse.BodyHandlers.discarding()).statusCode();
        assertThat(user).as("普通用户 " + path).isIn(403, 404);
    }
}
