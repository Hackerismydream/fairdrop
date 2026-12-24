package com.fairdrop.config;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class ProductionProfileGuardTest {
    @ParameterizedTest
    @ValueSource(strings = {"prod,dev", "test,prod", "prod,bench"})
    void rejectsLocalProfilesBeforeCreatingApplicationBeans(String profiles) {
        new ApplicationContextRunner().withUserConfiguration(ProductionProfileGuard.class)
                .withPropertyValues("spring.profiles.active=" + profiles)
                .run(context -> assertThat(context.getStartupFailure())
                        .hasMessageContaining("prod cannot run with dev, bench or test"));
    }
}
