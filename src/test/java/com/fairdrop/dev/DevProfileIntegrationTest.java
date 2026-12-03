package com.fairdrop.dev;

import org.springframework.test.context.ContextConfiguration;
import com.fairdrop.support.DisposableTestInstance;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fairdrop.drop.Drop;
import com.fairdrop.drop.DropMapper;
import com.fairdrop.store.StoreMapper;
import com.fairdrop.user.User;
import com.fairdrop.user.UserMapper;
import com.fairdrop.user.UserRole;
import com.jayway.jsonpath.JsonPath;
import java.sql.Connection;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 打开 dev profile 时的行为：验证码回显在响应里但不进日志、种子数据齐全且幂等。
 * profile 顺序是 dev 在前、test 在后，所以连接信息仍然是 application-test.yml 里的测试库。
 *
 * <p>这个类用单独的 Spring 上下文，跑完就关掉（@DirtiesContext）：它也带着登记消费者，
 * 留在后台的话，会和别的测试抢同一条测试队列里的消息。
 */
@Tag("integration")
@ContextConfiguration(initializers = DisposableTestInstance.Guard.class)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles({"dev", "test"})
@ExtendWith(OutputCaptureExtension.class)
@DirtiesContext
class DevProfileIntegrationTest {

    private static final String ADMIN_PHONE = "13800000000";

    @Autowired
    private MockMvc mvc;
    @Autowired
    private StringRedisTemplate redis;
    @Autowired
    private DataSource dataSource;
    @Autowired
    private StoreMapper storeMapper;
    @Autowired
    private UserMapper userMapper;
    @Autowired
    private DropMapper dropMapper;
    @Autowired
    private JdbcClient db;
    @Autowired
    private DevDataInitializer initializer;

    @BeforeEach
    void clearAdminCodeState() {
        // 管理员手机号是固定的，清掉上一次运行留下的发码冷却，60 秒内重跑也不会被 429 挡住
        redis.delete(List.of("login:code:{" + ADMIN_PHONE + "}", "login:code-attempts:{" + ADMIN_PHONE + "}",
                "login:code-cooldown:{" + ADMIN_PHONE + "}"));
    }

    @Test
    void runsAgainstTestDatabase() throws Exception {
        try (Connection c = dataSource.getConnection()) {
            assertThat(c.getCatalog()).isEqualTo("fairdrop_test");
        }
    }

    @Test
    void devCode_isEchoedInResponse_butNeverLogged(CapturedOutput output) throws Exception {
        String body = mvc.perform(post("/api/auth/code").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\":\"" + ADMIN_PHONE + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.devCode").isString())
                .andExpect(jsonPath("$.devNotice").isString())
                .andReturn().getResponse().getContentAsString();
        String code = JsonPath.read(body, "$.devCode");
        String notice = JsonPath.read(body, "$.devNotice");
        assertThat(code).matches("\\d{6}");
        assertThat(notice).contains("仅限 dev");
        assertThat(output.getAll()).doesNotContain(code);

        // 用回显的验证码登录种子管理员，访问管理接口
        String login = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\":\"" + ADMIN_PHONE + "\",\"code\":\"" + code + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.role").value("ADMIN"))
                .andReturn().getResponse().getContentAsString();
        String token = JsonPath.read(login, "$.token");
        mvc.perform(get("/api/admin/drops").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk());
        assertThat(output.getAll()).doesNotContain(code).doesNotContain(token);
    }

    @Test
    void seedData_isPresent() throws Exception {
        assertThat(storeMapper.selectCount(null)).isGreaterThanOrEqualTo(3);
        User admin = userMapper.selectOne(new LambdaQueryWrapper<User>().eq(User::getPhone, ADMIN_PHONE));
        assertThat(admin.getRole()).isEqualTo(UserRole.ADMIN);

        String body = mvc.perform(get("/api/drops"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.drops[0].skin").value("trendy-toy"))
                .andExpect(jsonPath("$.drops[0].phase").value("OPEN"))
                .andExpect(jsonPath("$.drops[0].skus.length()").value(2))
                .andReturn().getResponse().getContentAsString();
        Number seedId = JsonPath.read(body, "$.drops[0].id");
        assertThat(db.sql("SELECT config_hash FROM fd_drop WHERE id=?")
                .param(seedId.longValue()).query(String.class).single()).matches("[0-9a-f]{64}");
    }

    @Test
    void seeding_isIdempotent() {
        long stores = storeMapper.selectCount(null);
        long users = userMapper.selectCount(null);
        long drops = dropMapper.selectCount(new LambdaQueryWrapper<Drop>());

        initializer.run(null);

        assertThat(storeMapper.selectCount(null)).isEqualTo(stores);
        assertThat(userMapper.selectCount(null)).isEqualTo(users);
        assertThat(dropMapper.selectCount(new LambdaQueryWrapper<Drop>())).isEqualTo(drops);
    }
}
