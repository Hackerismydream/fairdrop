package com.fairdrop.draw;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.security.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

@DirtiesContext
class DrandDrawIntegrationTest extends DrawApiTestBase {
    private static HttpServer server;
    private static volatile boolean unavailable;
    private static final AtomicInteger requests = new AtomicInteger();
    private static volatile long missingRound;
    private static volatile CountDownLatch receiving = new CountDownLatch(0), release = new CountDownLatch(0);
    @MockitoSpyBean ConfiguredBeacons beacons;
    @Autowired FixedBeacon fixed;
    @MockitoSpyBean DrandBeacon drand;

    @DynamicPropertySource
    static void relay(DynamicPropertyRegistry registry) throws IOException {
        if (server == null) {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", DrandDrawIntegrationTest::serveRound);
            server.start();
        }
        registry.add("fairdrop.draw.beacon", () -> "drand");
        registry.add(
                "fairdrop.draw.drand.base-urls",
                () -> "http://127.0.0.1:" + server.getAddress().getPort());
    }

    private static void serveRound(com.sun.net.httpserver.HttpExchange exchange) throws IOException {
        try (exchange) {
            requests.incrementAndGet();
            if (unavailable) {
                exchange.sendResponseHeaders(503, -1);
                return;
            }
            long round = Long.parseLong(exchange.getRequestURI().getPath().replaceFirst(".*/", ""));
            if (round == missingRound) {
                exchange.sendResponseHeaders(404, -1);
                return;
            }
            receiving.countDown();
            try {
                if (!release.await(3, TimeUnit.SECONDS)) throw new IOException("测试等待超时");
                byte[] signature = new byte[48];
                new SecureRandom().nextBytes(signature);
                var hex = HexFormat.of();
                String randomness = hex.formatHex(MessageDigest.getInstance("SHA-256").digest(signature));
                byte[] reply = DrawAlgorithm.bytes(DrawJson.canonical(Map.of(
                        "round", round, "signature", hex.formatHex(signature), "randomness", randomness)));
                exchange.sendResponseHeaders(200, reply.length);
                exchange.getResponseBody().write(reply);
            } catch (InterruptedException | NoSuchAlgorithmException e) {
                throw new IOException(e);
            }
        }
    }

    @BeforeEach
    void onlyUsesLocalRelay(@Autowired DrandProperties properties) {
        assertThat(properties.baseUrls()).containsExactly(java.net.URI.create("http://127.0.0.1:" + server.getAddress().getPort()));
    }

    @AfterAll
    static void stop() {
        if (server != null) server.stop(0);
    }

    @Test
    void outagePreservesCommitmentThenRecoversWithoutHoldingDropLock() throws Exception {
        long id = create(false).id();
        roster.freeze(id, false);
        at(produced(id));
        unavailable = true;
        int before = requests.get();
        advance(id);
        assertThat(requests.get()).isEqualTo(before + 1);
        assertThat(publication.document(id).waitingForRandomness()).isTrue();
        unavailable = false;
        at(produced(id).plusSeconds(3));
        receiving = new CountDownLatch(1);
        release = new CountDownLatch(1);
        var pool = Executors.newSingleThreadExecutor();
        try {
            var seed = pool.submit(() -> advance(id));
            assertThat(receiving.await(5, TimeUnit.SECONDS)).isTrue();
            tx.executeWithoutResult(
                    s ->
                            assertThat(
                                            db.sql(
                                                            "SELECT id FROM fd_drop WHERE id=? FOR"
                                                                + " UPDATE NOWAIT")
                                                    .param(id)
                                                    .query(Long.class)
                                                    .single())
                                    .isEqualTo(id));
            release.countDown();
            seed.get(5, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
        advance(id);
        advance(id);
        var doc = json.readTree(download("/api/drops/" + id + "/draw"));
        assertThat(doc.get("status").asText()).isEqualTo("PUBLISHED");
        assertThat(doc.get("signature").asText()).hasSize(96);
        assertThat(
                        exportAndVerify(
                                id, doc, List.of("entries.csv", "exclusions.csv", "results.csv")))
                .contains("行一致");
    }

    @Test
    @DirtiesContext(methodMode = DirtiesContext.MethodMode.AFTER_METHOD)
    void oneSlowScanOnlyTriesAnUnavailableChainOnce() {
        long first = create(true).id(), second = create(false).id();
        roster.freeze(first, false);
        roster.freeze(second, false);
        Instant due = produced(second).plusSeconds(120);
        at(due);
        unavailable = true;
        doAnswer(call -> {
            Object result = call.callRealMethod();
            // 模拟扫描中处理其他场次的时间超过链的退避上限。
            at(due.plusSeconds(90));
            return result;
        }).when(drand).attempt(any(), anyLong());
        int before = requests.get();
        try {
            runner.tick();
            assertThat(requests.get() - before).isEqualTo(1);
            runner.tick();
            assertThat(requests.get() - before).isEqualTo(2);
            assertThat(publication.document(first).status()).isEqualTo("COMMITTED");
            assertThat(publication.document(second).status()).isEqualTo("COMMITTED");
        } finally {
            unavailable = false;
        }
    }

    @Test
    @DirtiesContext(methodMode = DirtiesContext.MethodMode.AFTER_METHOD)
    void aMissingRoundCannotStarveAnotherReadyRound() {
        long first = create(true).id(), second = create(false).id();
        roster.freeze(first, false);
        roster.freeze(second, false);
        missingRound = publication.document(first).commitment().beaconRound();
        assertThat(publication.document(second).commitment().beaconRound()).isGreaterThan(missingRound);
        Instant due = produced(second);
        at(due);
        int before = requests.get();
        try {
            runner.tick();
            assertThat(requests.get() - before).isOne();
            assertThat(publication.document(second).status()).isEqualTo("COMMITTED");
            // 退避期内扫描多次，仍由另一个已到期的轮次先尝试。
            runner.tick();
            runner.tick();
            assertThat(requests.get() - before).isOne();
            at(due.plusSeconds(3));
            runner.tick();
            assertThat(publication.document(second).status()).isEqualTo("SEEDED");
            runner.tick();
            runner.tick();
            assertThat(publication.document(second).status()).isEqualTo("PUBLISHED");
            assertThat(publication.document(first).status()).isEqualTo("COMMITTED");
        } finally {
            missingRound = 0;
        }
    }

    @Test
    void changingDefaultPreservesPublishedFixedChainIncludingBenchClose() {
        doReturn(fixed.chain()).when(beacons).current();
        var first = create(false);
        var second = create(false);
        doCallRealMethod().when(beacons).current();
        assertThat(beacons.current().source()).isEqualTo("drand");
        assertThat(roster.closeForBench(second.id(), second.closesAt().minusMinutes(1))).isTrue();
        assertThat(
                        DropConfigSnapshot.parse(publication.document(second.id()).configSnapshot())
                                .beacon()
                                .chain())
                .isEqualTo(fixed.chain());
        int before = requests.get();
        roster.freeze(first.id(), false);
        at(produced(first.id()));
        for (int i = 0; i < 3; i++) advance(first.id());
        assertThat(publication.document(first.id()).status()).isEqualTo("PUBLISHED");
        assertThat(requests.get()).isEqualTo(before);
    }
}
