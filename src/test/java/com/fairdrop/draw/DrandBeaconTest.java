package com.fairdrop.draw;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

class DrandBeaconTest {
    private final Clock clock = mock(Clock.class);
    private final Instant now = Instant.ofEpochSecond(4_000_000);
    private final ObjectMapper json = new ObjectMapper();
    private final AtomicInteger first = new AtomicInteger(), second = new AtomicInteger();
    private final CountDownLatch release = new CountDownLatch(1);
    private final java.util.concurrent.ExecutorService pool = Executors.newCachedThreadPool();
    private volatile String mode = "ok";
    private String fixture;
    private volatile boolean unavailable;
    private HttpServer server;
    private DrandBeacon beacon;
    private DrandProperties props;

    @BeforeEach
    void start() throws Exception {
        fixture = Files.readString(Path.of("src/test/resources/draw/drand-quicknet-1000000.json"));
        when(clock.instant()).thenReturn(now);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(pool);
        server.createContext(
                "/",
                x -> {
                    try (x) {
                        boolean primary = x.getRequestURI().getPath().startsWith("/a/");
                        (primary ? first : second).incrementAndGet();
                        if (!x.getRequestURI()
                                .getPath()
                                .endsWith("/" + "a".repeat(64) + "/public/1000000")) {
                            x.sendResponseHeaders(404, -1);
                            return;
                        }
                        String behavior = primary ? mode : "ok";
                        if (unavailable || behavior.equals("500")) {
                            x.sendResponseHeaders(unavailable ? 425 : 500, -1);
                            return;
                        }
                        byte[] body =
                                switch (behavior) {
                                    case "round" ->
                                            fixture.replace("1000000", "1000001").getBytes();
                                    case "hash" -> fixture.replace("b22aad", "a22aad").getBytes();
                                    case "invalid" -> "{".getBytes();
                                    case "signature" -> fixture.replace("83ad29", "x").getBytes();
                                    default -> fixture.getBytes();
                                };
                        x.sendResponseHeaders(200, body.length);
                        if ("timeout".equals(behavior)) {
                            try {
                                release.await(5, java.util.concurrent.TimeUnit.SECONDS);
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                            }
                        }
                        x.getResponseBody().write(body);
                    }
                });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        props =
                new DrandProperties(
                        "a".repeat(64),
                        0,
                        3,
                        List.of(URI.create(base + "/a"), URI.create(base + "/b")),
                        Duration.ofMillis(300),
                        Duration.ofMillis(500),
                        Duration.ofSeconds(2),
                        Duration.ofSeconds(4));
        beacon = new DrandBeacon(props, clock, json);
    }

    @AfterEach
    void stop() {
        release.countDown();
        if (server != null) server.stop(0);
        pool.shutdownNow();
    }

    @ParameterizedTest
    @ValueSource(strings = {"ok", "round", "hash", "500", "timeout", "invalid", "signature"})
    void triesRelaysUntilRecordedResponsePasses(String failure) throws Exception {
        mode = failure;
        var recorded = json.readTree(fixture);
        assertThat(beacon.read(beacon.chain(), 1000000))
                .contains(
                        new BeaconSource.Value(
                                recorded.get("randomness").asText(),
                                recorded.get("signature").asText()));
        assertThat(first.get()).isOne();
        assertThat(second.get()).isEqualTo(mode.equals("ok") ? 0 : 1);
    }

    @Test
    void futureAndDifferentChainsDoNotContactRelay() {
        assertThat(beacon.read(new BeaconSource.Chain("fixed", "a", 0, 3), 1)).isEmpty();
        assertThat(beacon.read(beacon.chain(), 2000000)).isEmpty();
        assertThat(first.get() + second.get()).isZero();
    }

    @Test
    void backsOffAcrossRoundsCapsAndResetsAfterSuccess() {
        unavailable = true;
        assertThat(beacon.read(beacon.chain(), 1000000)).isEmpty();
        assertThat(beacon.read(beacon.chain(), 1000001)).isEmpty();
        when(clock.instant()).thenReturn(now.plusMillis(1999));
        assertThat(beacon.read(beacon.chain(), 1000000)).isEmpty();
        assertThat(first.get()).isOne();
        when(clock.instant()).thenReturn(now.plusSeconds(2));
        assertThat(beacon.read(beacon.chain(), 1000000)).isEmpty();
        when(clock.instant()).thenReturn(now.plusSeconds(5));
        assertThat(beacon.read(beacon.chain(), 1000000)).isEmpty();
        assertThat(first.get()).isEqualTo(2);
        when(clock.instant()).thenReturn(now.plusSeconds(6));
        assertThat(beacon.read(beacon.chain(), 1000000)).isEmpty();
        unavailable = false;
        when(clock.instant()).thenReturn(now.plusSeconds(10));
        assertThat(beacon.read(beacon.chain(), 1000000)).isPresent();
        unavailable = true;
        assertThat(beacon.read(beacon.chain(), 1000000)).isEmpty();
        unavailable = false;
        when(clock.instant()).thenReturn(now.plusSeconds(12));
        assertThat(beacon.read(beacon.chain(), 1000000)).isPresent();
    }

    @org.springframework.boot.context.properties.EnableConfigurationProperties({DrawProperties.class, DrandProperties.class})
    static class Settings {}

    private void failsToStart(String setting, String expectedMessage) {
        new org.springframework.boot.test.context.runner.ApplicationContextRunner()
                .withUserConfiguration(Settings.class)
                .withInitializer(new org.springframework.boot.test.context.ConfigDataApplicationContextInitializer())
                .withPropertyValues("fairdrop.draw.entry-pepper=test-only", "fairdrop.draw.commit-lead=5s",
                        "fairdrop.draw.freeze-margin=2s", "fairdrop.draw.cancel-guard=1s", setting)
                .run(ctx -> assertThat(ctx.getStartupFailure()).hasRootCauseInstanceOf(IllegalArgumentException.class)
                        .rootCause().hasMessageContaining(expectedMessage));
    }

    @Test
    void rejectsLeaseBudgetAt25Seconds() {
        // 4 * (2s + 4.25s) = 25s.
        failsToStart("fairdrop.draw.drand.read-timeout=4250ms", "中继总超时");
    }

    @Test
    void lookupUsesEntirePromisedIdentityAndCurrentSetting() {
        for (String selected : List.of("drand", "fixed")) {
            var p =
                    new DrawProperties(
                            "pepper",
                            "fixed",
                            0,
                            3,
                            Duration.ofSeconds(5),
                            Duration.ofSeconds(2),
                            selected,
                            Duration.ofSeconds(1));
            var fixed = new FixedBeacon(p, clock);
            var registry = new ConfiguredBeacons(List.of(fixed, beacon), p);
            assertThat(registry.current().source()).isEqualTo(selected);
            assertThat(registry.forChain(fixed.chain())).contains(fixed);
            assertThat(registry.forChain(beacon.chain())).contains(beacon);
            assertThat(registry.forChain(new BeaconSource.Chain("drand", props.chainHash(), 1, 3)))
                    .isEmpty();
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 5, 6})
    void guardMustBePositiveAndBelowLead(int guard) {
        failsToStart("fairdrop.draw.cancel-guard=" + guard + "s", "取消余量");
    }
}
