package com.fairdrop.config;

import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration(proxyBeanMethods = false)
@Profile("prod & (dev | bench | test)")
class ProductionProfileGuard {
    // Reject mixed profiles before SQL initialization, listeners or seed runners can execute.
    @Bean
    static BeanFactoryPostProcessor rejectMixedProfiles() {
        return factory -> { throw new IllegalStateException("prod cannot run with dev, bench or test"); };
    }
}
