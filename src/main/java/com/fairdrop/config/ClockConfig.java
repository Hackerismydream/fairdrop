package com.fairdrop.config;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 全应用唯一的时钟。业务代码一律 LocalDateTime.now(clock)，不直接调 LocalDateTime.now()：
 * 一是时区固定为业务时区，不随部署机器变化；二是测试可以换成固定时钟。
 * 登记的截止判断（BROKER_CONFIRM、REDIS_STREAM）不用它，用 Redis TIME，见 register.lua；SYNC_DB 下用它。
 */
@Configuration
public class ClockConfig {

    @Bean
    public Clock clock(FairdropProperties properties) {
        return Clock.system(properties.zone());
    }
}
