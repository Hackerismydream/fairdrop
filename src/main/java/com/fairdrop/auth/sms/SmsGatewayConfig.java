package com.fairdrop.auth.sms;

import com.fairdrop.common.BizException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/**
 * 短信通道的装配：dev 环境不发短信，验证码回显在响应里；其他环境在接入真实短信服务之前，发码接口返回 503。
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
    @Profile("!dev")
    public SmsGateway unconfiguredSmsGateway() {
        return (phone, code) -> {
            throw BizException.serviceUnavailable("SMS_NOT_CONFIGURED", "短信服务未配置，暂时无法发送验证码");
        };
    }
}
