package com.fairdrop.auth.sms;

import com.aliyun.dysmsapi20170525.Client;
import com.aliyun.teaopenapi.models.Config;
import org.springframework.core.env.Environment;
import com.fairdrop.common.BizException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/**
 * 短信通道的装配：dev 环境不发短信，验证码回显在响应里；prod 使用阿里云短信。
 */
@Configuration
public class SmsGatewayConfig {

    private static final Logger log = LoggerFactory.getLogger(SmsGatewayConfig.class);

    @Bean
    @Profile("dev")
    public SmsGateway devEchoSmsGateway() {
        log.warn("dev 短信通道：不发真实短信，验证码只放在 /api/auth/code 的响应里（devCode 字段），仅限本地开发");
        return new SmsGateway() {
            @Override
            public void sendLoginCode(String phone, String code) {
                // 什么都不做，也不打日志。验证码由 AuthService 放进响应。
            }

            @Override
            public boolean echoesCodeToClient() {
                return true;
            }
        };
    }

    @Bean
    @Profile("prod")
    public SmsGateway aliyunSmsGateway(Environment env) throws Exception {
        var config = new Config().setEndpoint("dysmsapi.aliyuncs.com")
                .setAccessKeyId(required(env, "FAIRDROP_SMS_ACCESS_KEY_ID"))
                .setAccessKeySecret(required(env, "FAIRDROP_SMS_ACCESS_KEY_SECRET"))
                .setConnectTimeout(2000).setReadTimeout(4000);
        return new AliyunSmsGateway(new Client(config), required(env, "FAIRDROP_SMS_SIGNATURE"),
                required(env, "FAIRDROP_SMS_TEMPLATE"));
    }

    private static String required(Environment env, String key) {
        String value = env.getRequiredProperty(key);
        if (value.isBlank()) throw new IllegalArgumentException(key + " 未配置");
        return value;
    }

    @Bean
    @Profile("!dev & !prod")
    public SmsGateway unconfiguredSmsGateway() {
        return (phone, code) -> {
            throw BizException.serviceUnavailable("SMS_NOT_CONFIGURED", "短信服务未配置，暂时无法发送验证码");
        };
    }
}
