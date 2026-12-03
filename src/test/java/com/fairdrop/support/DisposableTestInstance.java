package com.fairdrop.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;

import java.io.*;
import java.net.*;
import java.nio.channels.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/** The launcher owns the loopback sockets and routes them exclusively into its fresh network. */
public final class DisposableTestInstance {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final List<String> SERVICES = List.of("mysql", "redis-master", "redis-replica", "rabbitmq", "toxiproxy", "tunnel");
    private static JsonNode verified;

    private DisposableTestInstance() {}

    public static String ticket() {
        String ticket = System.getProperty("fairdrop.test.instance", System.getenv("FAIRDROP_TEST_INSTANCE"));
        if (ticket == null || ticket.isBlank()) throw unsafe("missing live instance");
        return ticket;
    }

    private static IllegalStateException unsafe(String reason) {
        return new IllegalStateException("FairDrop test isolation: " + reason + ". Run make test or scripts/test-instance.py mvn test");
    }

    private static JsonNode liveLease() {
        try (SocketChannel socket = SocketChannel.open(StandardProtocolFamily.UNIX)) {
            socket.connect(UnixDomainSocketAddress.of(ticket()));
            JsonNode lease = JSON.readTree(Channels.newInputStream(socket));
            if (lease == null || !lease.isObject()) throw unsafe("inactive instance");
            return lease;
        } catch (IOException e) {
            throw unsafe("cannot verify the disposable instance");
        }
    }

    private static synchronized JsonNode evidence() {
        JsonNode lease = liveLease();
        if (!lease.equals(verified)) {
            try {
                verifyContainers(lease);
            } catch (IOException e) {
                throw unsafe("cannot inspect the disposable containers");
            }
            verified = lease;
        }
        return lease;
    }

    public static String childPin() {
        return fingerprint(evidence());
    }

    static String fingerprint(JsonNode lease) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(lease.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    /** The fixture has a cleared environment. Pin the parent's verified lease without giving it Docker access. */
    public static void requireChildDatabase(String url) {
        requireChildDatabase(url, liveLease(), System.getProperty("fairdrop.test.parent-pin"));
    }

    static void requireChildDatabase(String url, JsonNode lease, String pin) {
        if (!fingerprint(lease).equals(pin)) throw unsafe("child instance differs from its parent's verified instance");
        requireDatabase(url, "jdbc:mysql://127.0.0.1:" + lease.required("ports").required("mysql").intValue()
                + "/fairdrop_test");
    }

    private static void verifyContainers(JsonNode lease) throws IOException {
        String project = lease.path("project").asText();
        if (!project.matches("fairdrop-test-[0-9a-f]{24}")) throw unsafe("invalid project");
        List<String> command = new ArrayList<>(List.of("docker", "inspect"));
        for (String service : SERVICES) {
            String id = lease.path("containers").path(service).asText();
            if (!id.matches("[0-9a-f]{64}")) throw unsafe("missing container identity");
            command.add(id);
        }
        Process process = new ProcessBuilder(command).start();
        JsonNode rows = JSON.readTree(process.getInputStream());
        try {
            if (process.waitFor() != 0 || rows == null || rows.size() != SERVICES.size()) throw unsafe("unknown containers");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw unsafe("verification interrupted");
        }
        for (int i = 0; i < SERVICES.size(); i++) {
            String name = SERVICES.get(i);
            JsonNode row = rows.get(i), labels = row.at("/Config/Labels");
            if (!row.path("Id").equals(lease.path("containers").path(name))
                    || !row.at("/State/Running").asBoolean()
                    || !project.equals(labels.path("com.docker.compose.project").asText())
                    || !name.equals(labels.path("com.docker.compose.service").asText())
                    || row.at("/NetworkSettings/Networks").size() != 1
                    || !row.at("/NetworkSettings/Networks").has(project + "_default"))
                throw unsafe("unexpected " + name + " identity or network");
            for (JsonNode bindings : row.at("/NetworkSettings/Ports")) {
                if (!bindings.isNull() && !bindings.isEmpty()) throw unsafe("service has a published port");
            }
            if (name.equals("mysql") && (!ticket().equals(labels.path("org.fairdrop.test.ticket").asText())
                    || !lease.path("ports").equals(JSON.readTree(labels.path("org.fairdrop.test.ports").asText()))))
                throw unsafe("routes do not belong to this instance");
        }
    }

    public static int port(String role) {
        int port = evidence().path("ports").path(role).asInt();
        if (port < 1 || port > 65535) throw unsafe("unknown test route " + role);
        return port;
    }

    public static String container(String service) {
        if (!SERVICES.contains(service)) throw unsafe("unknown test service");
        return evidence().path("containers").path(service).asText();
    }

    public static String jdbc(boolean proxy) {
        return "jdbc:mysql://127.0.0.1:" + port(proxy ? "redis" : "mysql") + "/fairdrop_test";
    }

    static void requireDatabase(String url, String expected) {
        if (!(expected.equals(url) || (expected + "?characterEncoding=UTF-8").equals(url)))
            throw unsafe("datasource host, port, database or connection options do not match");
    }

    public static class Guard implements ApplicationContextInitializer<ConfigurableApplicationContext> {
        @Override public void initialize(ConfigurableApplicationContext context) {
            // Runs after dynamic/test property sources are installed, before any bean or SQL initializer.
            context.addBeanFactoryPostProcessor(factory ->
                    validate(Binder.get(context.getEnvironment()), evidence().path("ports")));
        }
    }

    /** The bench fixture creates one fresh schema per run in its already verified container. */
    public static void guardCsFixture(ConfigurableApplicationContext context) {
        String database = System.getenv("FAIRDROP_CS_TEST_DATABASE");
        if (database == null || !database.matches("fd_cs_bench_[0-9a-f]{16}")) throw unsafe("invalid fixture database");
        context.addBeanFactoryPostProcessor(factory ->
                validate(Binder.get(context.getEnvironment()), evidence().path("ports"), database, 2));
    }

    static void validate(Binder b, JsonNode routes) {
        validate(b, routes, "fairdrop_test", 1);
    }

    private static void validate(Binder b, JsonNode routes, String database, int redisDatabase) {
        String mysql = "jdbc:mysql://127.0.0.1:" + routes.required("mysql").intValue() + "/" + database;
        requireDatabase(b.bind("spring.datasource.url", String.class).orElse(""), mysql);
        for (String unsafeKey : List.of("spring.datasource.jndi-name", "spring.datasource.type",
                "spring.datasource.driver-class-name", "spring.datasource.hikari.jdbc-url",
                "spring.datasource.hikari.data-source-class-name", "spring.datasource.hikari.data-source-jndi",
                "spring.datasource.hikari.driver-class-name", "spring.datasource.hikari.connection-init-sql",
                "spring.datasource.hikari.connection-test-query", "spring.datasource.hikari.catalog",
                "spring.datasource.hikari.schema",
                "spring.data.redis.url", "spring.rabbitmq.addresses")) {
            if (b.bind(unsafeKey, String.class).isBound()) throw unsafe("unsupported " + unsafeKey);
        }
        for (String prefix : List.of("spring.datasource.hikari.data-source-properties",
                "spring.data.redis.cluster", "spring.data.redis.sentinel")) {
            if (b.bind(prefix, Bindable.mapOf(String.class, Object.class)).isBound())
                throw unsafe("unsupported " + prefix);
        }
        int redis = b.bind("spring.data.redis.port", Integer.class).orElse(-1);
        if (!b.bind("spring.data.redis.host", String.class).orElse("").equals("127.0.0.1")
                || (redis != routes.required("redis").intValue() && redis != routes.required("redisDirect").intValue())
                || b.bind("spring.data.redis.database", Integer.class).orElse(-1) != redisDatabase
                || !b.bind("spring.rabbitmq.host", String.class).orElse("").equals("127.0.0.1")
                || b.bind("spring.rabbitmq.port", Integer.class).orElse(-1) != routes.required("rabbit").intValue()
                || !b.bind("fairdrop.registration.management.url", String.class).orElse("")
                    .equals("http://127.0.0.1:" + routes.required("management").intValue()))
            throw unsafe("middleware route is outside the instance");
    }
}
