package com.fairdrop.support;

import com.fairdrop.auth.LoginUser;
import com.fairdrop.auth.TokenStore;
import com.fairdrop.user.User;
import com.fairdrop.user.UserMapper;
import com.fairdrop.user.UserRole;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/**
 * 管理接口测试的公共部分：直接往库里插用户并签 token（不走发码登录，快，也不会撞上发码冷却），
 * 以及按「方法 + 路径」造请求，给权限测试逐个接口地试。
 */
public abstract class AdminApiTestBase extends IntegrationTestBase {

    @Autowired
    private UserMapper users;
    @Autowired
    private TokenStore tokens;

    protected String adminToken() {
        return tokenFor(UserRole.ADMIN);
    }

    protected String userToken() {
        return tokenFor(UserRole.USER);
    }

    private String tokenFor(UserRole role) {
        User user = new User();
        user.setPhone(TestData.randomPhone());
        user.setNickname(role == UserRole.ADMIN ? "管理测试" : "普通用户");
        user.setRole(role);
        users.insert(user);
        return tokens.issue(new LoginUser(user.getId(), user.getNickname(), role));
    }

    /** 带 JSON 请求体（可以为 null）的请求。 */
    protected static MockHttpServletRequestBuilder request(String method, String path, String json) {
        MockHttpServletRequestBuilder builder = MockMvcRequestBuilders.request(HttpMethod.valueOf(method), path);
        if (json != null) {
            builder.contentType(MediaType.APPLICATION_JSON).content(json);
        }
        return builder;
    }
}
