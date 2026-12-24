package com.fairdrop.support;

import org.springframework.test.context.ContextConfiguration;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * 集成测试基类：真实的 MySQL（fairdrop_test 库）、Redis（db 1）、RabbitMQ（名字以 .test 结尾的队列），
 * 由 make test 提供一次性实例。只跑单元测试可用 make unit-test。
 *
 * <p>起真实端口的 Tomcat（RANDOM_PORT）：登记接口是异步的，并发测试要走真实的 HTTP 和 Servlet 异步分派。
 * MockMvc 照样可用。所有子类共用同一个 Spring 上下文；要换配置的子类自己加 @DirtiesContext，
 * 跑完就关掉，免得它的消费者留在后台抢消息（{@link TestContextIsolationTest} 会查漏加的）。
 */
@Tag("integration")
@ContextConfiguration(initializers = DisposableTestInstance.Guard.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(IntegrationTestBase.SmsConfig.class)
public abstract class IntegrationTestBase {

    @Autowired
    protected MockMvc mvc;

    @Autowired
    protected CapturingSmsGateway sms;

    @Autowired
    protected StringRedisTemplate redis;

    @TestConfiguration
    static class SmsConfig {
        @Bean
        @Primary
        CapturingSmsGateway capturingSmsGateway() {
            return new CapturingSmsGateway();
        }
    }

    /** 发码并返回测试短信通道收到的验证码。 */
    protected String sendCode(String phone) throws Exception {
        mvc.perform(post("/api/auth/code").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\":\"" + phone + "\"}"))
                .andExpect(status().isOk());
        return sms.lastCodeFor(phone);
    }

    /** 发码 + 登录，返回 token。 */
    protected String login(String phone) throws Exception {
        String code = sendCode(phone);
        String body = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phone\":\"" + phone + "\",\"code\":\"" + code + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.token");
    }

    protected static MockHttpServletRequestBuilder bearer(MockHttpServletRequestBuilder builder, String token) {
        return builder.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
    }
}
