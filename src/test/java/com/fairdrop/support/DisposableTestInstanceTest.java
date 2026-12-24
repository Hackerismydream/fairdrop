package com.fairdrop.support;

import static org.assertj.core.api.Assertions.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.mock.env.MockEnvironment;

class DisposableTestInstanceTest {
    private final JsonNode routes = new ObjectMapper().createObjectNode()
            .put("mysql", 40001).put("redis", 40002).put("redisDirect", 40003)
            .put("rabbit", 40004).put("management", 40005);
    private final MockEnvironment environment = new MockEnvironment()
            .withProperty("spring.datasource.url", "jdbc:mysql://127.0.0.1:40001/fairdrop_test")
            .withProperty("spring.data.redis.host", "127.0.0.1")
            .withProperty("spring.data.redis.port", "40002")
            .withProperty("spring.data.redis.database", "1")
            .withProperty("spring.rabbitmq.host", "127.0.0.1")
            .withProperty("spring.rabbitmq.port", "40004")
            .withProperty("fairdrop.registration.management.url", "http://127.0.0.1:40005");

    @Test
    void usesTheVerifiedDatabaseAndBothPrivateRedisRoutes() {
        DisposableTestInstance.validate(Binder.get(environment), routes);
        environment.setProperty("spring.data.redis.port", "40003");
        DisposableTestInstance.validate(Binder.get(environment), routes);
    }

    @Test
    void childRechecksTheLiveLeaseAndExactDatabaseWithoutDocker() {
        var lease = new ObjectMapper().createObjectNode().put("project", "original-instance");
        lease.set("ports", routes);
        String pin = DisposableTestInstance.fingerprint(lease);
        String url = environment.getProperty("spring.datasource.url");
        DisposableTestInstance.requireChildDatabase(url, lease, pin);
        assertThatThrownBy(() -> DisposableTestInstance.requireChildDatabase(url + "_other", lease, pin))
                .isInstanceOf(IllegalStateException.class);
        lease.put("project", "different-instance");
        assertThatThrownBy(() -> DisposableTestInstance.requireChildDatabase(url, lease, pin))
                .isInstanceOf(IllegalStateException.class);
    }

    @ParameterizedTest
    @CsvSource({
        "spring.datasource.url,jdbc:mysql://127.0.0.1:40001/fairdrop",
        "spring.datasource.url,jdbc:mysql://127.0.0.1:40002/fairdrop_test",
        "spring.datasource.url,jdbc:mysql://localhost:40001/fairdrop_test",
        "spring.datasource.hikari.jdbc-url,jdbc:mysql://127.0.0.1:40006/fairdrop_test",
        "spring.datasource.hikari.catalog,fairdrop",
        "spring.datasource.hikari.data-source-properties.serverName,elsewhere",
        "spring.data.redis.url,redis://localhost",
        "spring.rabbitmq.addresses,localhost:5672",
        "fairdrop.registration.management.url,http://localhost:15672"
    })
    void rejectsOverridesBeforeTheContextCanInitializeItsServices(String key, String value) {
        environment.setProperty(key, value);
        assertThatThrownBy(() -> DisposableTestInstance.validate(Binder.get(environment), routes))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("test isolation");
    }
}
