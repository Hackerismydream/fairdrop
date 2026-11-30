package com.fairdrop.moderation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fairdrop.ai.application.AiProperties;
import com.fairdrop.ai.domain.*;
import com.fairdrop.ai.infrastructure.StubModelClient;
import com.fairdrop.auth.*;
import com.fairdrop.common.BizException;
import com.fairdrop.draw.*;
import com.fairdrop.drop.*;
import com.fairdrop.moderation.application.*;
import com.fairdrop.moderation.domain.*;
import com.fairdrop.support.*;
import com.fairdrop.user.*;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.*;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@DirtiesContext
@TestPropertySource(
        properties = {
            "fairdrop.moderation.relay.interval=1h",
            "fairdrop.moderation.lead.sync-interval=1h",
            "fairdrop.ai.features.post-moderation.breaker.window=2",
            "fairdrop.ai.features.post-moderation.breaker.min-calls=2",
            "fairdrop.ai.features.post-moderation.breaker.failure-rate=1",
            "fairdrop.ai.features.post-moderation.breaker.open-for=30s"
        })
@ExtendWith(OutputCaptureExtension.class)
class ModerationIntegrationTest extends ModerationTestBase {
    @Autowired JdbcClient db;
    @Autowired PostRepository posts;
    @Autowired ReviewRepository reviews;
    @Autowired LinkRepository links;
    @Autowired RuleCatalog rules;
    @Autowired UserDirectory users;
    @Autowired Clock clock;
    @Autowired TransactionTemplate tx;
    @Autowired ApplicationEventPublisher events;
    @Autowired PostJudge judge;
    @Autowired ModerationProperties config;
    @Autowired ModerationService moderate;
    @Autowired PostService service;
    @Autowired JudgeService human;
    @Autowired ModerationQueryService queries;
    @Autowired StubModelClient stub;
    @Autowired UserService userService;
    @Autowired UserMapper userMapper;
    @Autowired TokenStore tokens;
    @Autowired ConfigurableApplicationContext ctx;
    @Autowired AiProperties ai;
    @Autowired LeadSyncService sync;
    @Autowired ScalperLeadReadiness readiness;
    @Autowired ScalperLeadService decisions;
    @Autowired LeadAssessment assessment;
    @Autowired DrawExclusionQuery exclusion;
    @Autowired DrawRoster roster;
    @Autowired ObjectMapper json;
    @Autowired PostDispatchService dispatch;
    @Autowired org.springframework.amqp.core.AmqpAdmin rabbit;
    long drop;
    User author;
    LocalDateTime now;

    @BeforeEach
    void init() {
        now = LocalDateTime.now(clock);
        var key = new org.springframework.jdbc.support.GeneratedKeyHolder();
        db.sql(
                        "INSERT INTO"
                            + " fd_drop(title,skin,opens_at,closes_at,draw_at,payment_window_minutes,status)"
                            + " VALUES ('审核','trendy-toy',?,?,?,30,'PUBLISHED')")
                .params(now.minusDays(1), now.plusMinutes(5), now.plusDays(1))
                .update(key);
        drop = key.getKey().longValue();
        author = user();
    }

    User user() {
        var u = userService.findOrCreateByPhone(TestData.randomPhone());
        u.setRealNameHash(UUID.randomUUID().toString());
        userMapper.updateById(u);
        return u;
    }

    long post(String content) {
        return service.create(drop, false, author.getId(), content, UUID.randomUUID()).post().id();
    }

    long count(String sql, Object... args) {
        return db.sql(sql).params(args).query(Long.class).single();
    }

    Post get(long id) {
        return posts.get(id).orElseThrow();
    }

    void reply(String verdict) {
        stub.enqueue(() -> ok(verdict));
    }

    ModelClient.Reply ok(String verdict) {
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        return new ModelClient.Reply(
                AttemptOutcome.OK,
                "{\"verdict\":\"" + verdict + "\",\"categories\":[],\"evasion\":[]}",
                null,
                null);
    }

    void register(User u) {
        db.sql("INSERT INTO fd_registration(drop_id,user_id,sku_id,accepted_at) VALUES (?,?,1,?)")
                .params(drop, u.getId(), now)
                .update();
    }

    ModerationService with(PostRepository store, PostJudge gateway, Clock time) {
        return new ModerationService(
                store, links, reviews, rules, users, gateway, time, tx, events, config);
    }

    @Test
    void noInfrastructureCycleAndValidConfiguration() throws IOException {
        Set<String> seen = new HashSet<>();
        var work = new ArrayDeque<>(List.of("scalperLeadReadiness"));
        var bf = ctx.getBeanFactory();
        while (!work.isEmpty()) {
            var b = work.remove();
            if (seen.add(b)) work.addAll(Arrays.asList(bf.getDependenciesForBean(b)));
        }
        assertThat(seen).doesNotContain("drawRoster", "leadSyncService", "scalperLeadService");
        assertThat(Arrays.stream(bf.getDependenciesForBean("drawExclusionQuery")).map(ctx::getType))
                .allMatch(JdbcClient.class::isAssignableFrom);
        assertThat(bf.getDependenciesForBean("drawExclusionQuery")).hasSize(1);
        // Lazy injection could hide a dependency from the instantiated bean graph.
        try (var sources = Files.walk(Path.of("src/main/java"))) {
            for (var file : sources.filter(p -> p.toString().endsWith(".java")).toList()) {
                assertThat(Files.readString(file))
                        .as(file.toString())
                        .doesNotContain("@Lazy", "@org.springframework.context.annotation.Lazy");
            }
        }
        try (var configs = Files.walk(Path.of("src"))) {
            for (var file :
                    configs.filter(
                                    p ->
                                            p.getFileName()
                                                    .toString()
                                                    .matches(
                                                            "application(?:-.*)?\\.(?:ya?ml|properties)"))
                            .toList()) {
                assertThat(Files.readString(file))
                        .as(file.toString())
                        .doesNotContain("allow-circular-references");
            }
        }
        var f = ai.features().get(LlmFeature.POST_MODERATION);
        assertThat(config.modelClaimLease()).isGreaterThan(f.deadline());
        assertThat(config.inFlightRedispatchAfter()).isGreaterThan(ai.pendingStaleAfter());
        assertThat(config.consumer().concurrency()).isLessThanOrEqualTo(f.maxConcurrency());
    }

    @Test
    void createReadRetryCommentAndRateLimit() throws Exception {
        var token = tokens.issue(new LoginUser(author.getId(), "粉丝", UserRole.USER));
        var key = UUID.randomUUID();
        String uri = "/api/drops/" + drop + "/posts";
        String body =
                json.writeValueAsString(
                        Map.of("clientRequestId", key, "content", "😀".repeat(500)));
        mvc.perform(bearer(postRequest(uri, body), token))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PUBLISHED"));
        mvc.perform(bearer(postRequest(uri, body), token)).andExpect(status().isOk());
        long parent = posts.existing(author.getId(), key.toString()).orElseThrow().id();
        mvc.perform(getRequest(uri))
                .andExpect(jsonPath("$.items[0].authorNickname").exists())
                .andExpect(jsonPath("$.items[0].authorId").doesNotExist())
                .andExpect(jsonPath("$.items[0].status").doesNotExist());
        long hidden = post("代抽 私我");
        mvc.perform(getRequest("/api/posts/" + hidden + "/comments"))
                .andExpect(status().isNotFound());
        var comment = service.create(parent, true, author.getId(), "好看", UUID.randomUUID()).post();
        assertThat(comment.parentId()).isEqualTo(parent);
        assertThat(service.feed(parent, true, false, 1, 20).items()).hasSize(1);
        for (var invalid : List.of("  ", "😀".repeat(501), "a\u0001b"))
            assertThatThrownBy(() -> post(invalid)).isInstanceOf(BizException.class);
        human.judge(hidden, "SCALPER", PostStatus.QUEUED_HIDDEN, List.of(), 1);
        assertThat(service.feed(author.getId(), false, true, 1, 20).items())
                .anyMatch(v -> v.get("status").equals("REJECTED"));
        post("求助");
        post("求助");
        mvc.perform(
                        bearer(
                                postRequest(
                                        uri,
                                        json.writeValueAsString(
                                                Map.of(
                                                        "clientRequestId",
                                                        UUID.randomUUID(),
                                                        "content",
                                                        "再发"))),
                                token))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "60"));
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
            postRequest(String uri, String body) {
        return org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(uri)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
            getRequest(String uri) {
        return org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(uri);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 200, 1000})
    void duplicateDeliveriesShareClaimAndCreateOneReview(int delay) throws Exception {
        long id = post("问一下盒子尺寸");
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        stub.enqueue(
                () -> {
                    CompletableFuture.delayedExecutor(2, TimeUnit.SECONDS)
                            .execute(release::countDown);
                    entered.countDown();
                    try {
                        assertTrue(release.await(6, TimeUnit.SECONDS));
                    } catch (InterruptedException e) {
                        throw new AssertionError(e);
                    }
                    return ok("UNSURE");
                });
        var pool = Executors.newFixedThreadPool(3);
        try {
            var first = pool.submit(() -> moderate.moderate(id));
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            var second =
                    CompletableFuture.supplyAsync(
                            () -> moderate.moderate(id),
                            CompletableFuture.delayedExecutor(delay, TimeUnit.MILLISECONDS, pool));
            var third =
                    CompletableFuture.supplyAsync(
                            () -> moderate.moderate(id),
                            CompletableFuture.delayedExecutor(delay, TimeUnit.MILLISECONDS, pool));
            assertThat(second.get(3, TimeUnit.SECONDS))
                    .isEqualTo(ModerationService.Result.DEFERRED);
            assertThat(third.get(3, TimeUnit.SECONDS)).isEqualTo(ModerationService.Result.DEFERRED);
            assertThat(first.get(3, TimeUnit.SECONDS))
                    .isEqualTo(ModerationService.Result.CONCLUDED);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
        assertThat(get(id).status()).isEqualTo(PostStatus.IN_REVIEW);
        assertThat(get(id).modelAttempt()).isOne();
        assertThat(
                        count(
                                "SELECT COUNT(*) FROM fd_ai_call WHERE ref_type='POST' AND"
                                        + " ref_key=?",
                                String.valueOf(id)))
                .isOne();
        assertThat(
                        count(
                                "SELECT COUNT(*) FROM fd_post_review WHERE post_id=? AND"
                                        + " status='OPEN'",
                                id))
                .isOne();
    }

    @Test
    void manualRedispatchMakesDeferredPostDueImmediately() {
        long id = post("代抽 私我");
        assertThat(posts.defer(id, 0, now.plusHours(1))).isTrue();
        queries.redispatch(id);
        assertThat(get(id).nextDispatchAt()).isBeforeOrEqualTo(LocalDateTime.now(clock));
        moderate.moderate(id);
        assertThatThrownBy(() -> queries.redispatch(id))
                .extracting("code")
                .isEqualTo("POST_NOT_QUEUED");
        assertThatThrownBy(() -> queries.redispatch(-1))
                .extracting("code")
                .isEqualTo("POST_NOT_FOUND");
    }

    @Test
    void brokerConfirmCanArriveAfterConsumerFinishesOrDefers() {
        long id = post("代抽 私我");
        var observed =
                posts.due(now.plusDays(1), 10000).stream()
                        .filter(row -> row.id() == id)
                        .findFirst()
                        .orElseThrow();
        assertThat(moderate.moderate(id)).isEqualTo(ModerationService.Result.CONCLUDED);
        posts.dispatched(observed, now, null);
        posts.dispatched(observed, now, null);
        assertThat(get(id).dispatchCount()).isOne();
        assertThat(get(id).nextDispatchAt()).isNull();

        long deferred = post("晚点重试");
        var beforeLease =
                posts.due(now.plusDays(1), 10000).stream()
                        .filter(row -> row.id() == deferred)
                        .findFirst()
                        .orElseThrow();
        var leaseEnd = beforeLease.nextDispatchAt().plusMinutes(4);
        assertThat(posts.defer(deferred, 0, leaseEnd)).isTrue();
        posts.dispatched(beforeLease, now, null);
        assertThat(get(deferred).dispatchCount()).isOne();
        assertThat(get(deferred).nextDispatchAt()).isEqualTo(leaseEnd);
    }

    @Test
    void simultaneousClaimsStoreOneConclusion() throws Exception {
        long id = post("盒子配件");
        var gate = new CyclicBarrier(2);
        var store = mock(PostRepository.class, org.mockito.AdditionalAnswers.delegatesTo(posts));
        doAnswer(
                        call -> {
                            gate.await(4, TimeUnit.SECONDS);
                            return posts.claim(
                                    id,
                                    call.getArgument(1),
                                    call.getArgument(2),
                                    call.getArgument(3),
                                    call.getArgument(4));
                        })
                .when(store)
                .claim(eq(id), anyInt(), anyInt(), any(), any());
        var worker = with(store, judge, clock);
        reply("NORMAL");
        var pool = Executors.newFixedThreadPool(2);
        try {
            var left = pool.submit(() -> worker.moderate(id));
            var right = pool.submit(() -> worker.moderate(id));
            assertThat(List.of(left.get(5, TimeUnit.SECONDS), right.get(5, TimeUnit.SECONDS)))
                    .filteredOn(result -> result == ModerationService.Result.CONCLUDED)
                    .hasSize(1);
            assertThat(get(id).modelAttempt()).isOne();
            assertThat(
                            count(
                                    "SELECT COUNT(*) FROM fd_ai_call WHERE ref_type='POST' AND"
                                            + " ref_key=?",
                                    String.valueOf(id)))
                    .isOne();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void processDeathAndExhaustion() {
        long id = post("普通帖子");
        var fail = mock(PostRepository.class, org.mockito.AdditionalAnswers.delegatesTo(posts));
        doThrow(new IllegalStateException("结论写入中断")).when(fail).conclude(eq(id), any(), any());
        var time = Clock.fixed(clock.instant(), clock.getZone());
        reply("NORMAL");
        assertThrows(IllegalStateException.class, () -> with(fail, judge, time).moderate(id));
        assertThat(with(posts, judge, time).moderate(id))
                .isEqualTo(ModerationService.Result.DEFERRED);
        var p = get(id);
        assertThat(p.nextDispatchAt()).isEqualTo(p.modelClaimedAt().plus(config.modelClaimLease()));
        var later = Clock.offset(time, config.modelClaimLease().plusMillis(1));
        var deliveries = new ArrayList<Long>();
        var relay =
                new PostDispatchService(
                        posts,
                        (postId, dispatch, deadline) -> {
                            deliveries.add(postId);
                            return CompletableFuture.completedFuture(true);
                        },
                        ctx.getBean(ThrottleService.class),
                        config,
                        later);
        relay.dispatchDue();
        assertThat(deliveries).contains(id);
        reply("NORMAL");
        assertThat(with(posts, judge, later).moderate(id))
                .isEqualTo(ModerationService.Result.CONCLUDED);
        assertThat(get(id).modelAttempt()).isEqualTo(2);
        assertThat(get(id).status()).isEqualTo(PostStatus.VISIBLE);
        long exhausted = post("代跑");
        db.sql("UPDATE fd_post SET model_attempt=3,model_claimed_at=? WHERE id=?")
                .params(now, exhausted)
                .update();
        assertThat(moderate.moderate(exhausted)).isEqualTo(ModerationService.Result.DEFERRED);
        assertThat(
                        with(
                                        posts,
                                        r -> {
                                            throw new AssertionError();
                                        },
                                        Clock.offset(clock, Duration.ofMinutes(2)))
                                .moderate(exhausted))
                .isEqualTo(ModerationService.Result.CONCLUDED);
        assertThat(get(exhausted).modelStatus()).isEqualTo("ATTEMPTS_EXHAUSTED");
        assertThat(get(exhausted).keywordHit()).isTrue();
    }

    @Test
    void inFlightDefersAndDoesNotConclude() {
        long id = post("普通帖子");
        var time =
                Clock.fixed(
                        clock.instant().truncatedTo(java.time.temporal.ChronoUnit.MILLIS),
                        clock.getZone());
        assertThat(with(posts, r -> PostJudge.Result.unavailable("IN_FLIGHT"), time).moderate(id))
                .isEqualTo(ModerationService.Result.DEFERRED);
        assertThat(get(id).nextDispatchAt()).isEqualTo(LocalDateTime.now(time).plusMinutes(4));
        assertThat(get(id).autoOutcome()).isNull();
    }

    @Test
    @Order(Integer.MAX_VALUE)
    void timeoutsOpenBreakerAndProduceKeywordOutcomes() {
        var calls = new AtomicInteger();
        for (String content : List.of("代跑", "普通晒单")) {
            long id = post(content);
            stub.enqueue(
                    () -> {
                        calls.incrementAndGet();
                        return new ModelClient.Reply(AttemptOutcome.TIMEOUT, null, null, null);
                    });
            moderate.moderate(id);
            var p = get(id);
            assertThat(p.modelStatus()).isEqualTo("TIMEOUT");
            assertThat(p.autoStage()).isEqualTo("KEYWORD");
            assertThat(p.keywordHit()).isEqualTo(content.equals("代跑"));
        }
        long id = post("普通晒单");
        moderate.moderate(id);
        assertThat(get(id).modelStatus()).isEqualTo("CIRCUIT_OPEN");
        assertThat(calls.get()).isEqualTo(2);
        var stats =
                queries.stats(
                        new ModerationQueryService.Range(
                                now.minusSeconds(1), LocalDateTime.now(clock).plusSeconds(1)));
        assertThat(json.valueToTree(stats).path("degradedRate").asDouble()).isPositive();
    }

    @Test
    void reviewFeedbackAndNoModelRawText(CapturedOutput logs) throws Exception {
        String marker = "空盒测试标签13900009999";
        var range = new ModerationQueryService.Range(now.minusSeconds(1), now.plusMinutes(5));
        var before = json.valueToTree(queries.stats(range));
        long modelBefore = before.at("/human/rejudgedByStage/MODEL").asLong();
        long humanBefore = before.at("/human/rejudgedByStage/HUMAN").asLong();
        long id = post(marker);
        reply("UNSURE");
        moderate.moderate(id);
        human.judge(id, "SCALPER", PostStatus.IN_REVIEW, List.of("OTHER"), 1);
        assertThat(count("SELECT COUNT(*) FROM fd_scalper_link WHERE post_id=?", id)).isOne();
        assertThatThrownBy(() -> human.judge(id, "SCALPER", PostStatus.IN_REVIEW, List.of(), 1))
                .extracting("code")
                .isEqualTo("POST_STATUS_CHANGED");
        assertThatThrownBy(() -> human.judge(id, "SCALPER", PostStatus.REMOVED, List.of(), 1))
                .extracting("code")
                .isEqualTo("POST_SAME_VERDICT");
        human.judge(id, "NORMAL", PostStatus.REMOVED, List.of(), 1);
        assertThat(count("SELECT COUNT(*) FROM fd_scalper_link WHERE post_id=?", id)).isZero();
        long direct = post("排队");
        human.judge(direct, "NORMAL", PostStatus.QUEUED_VISIBLE, List.of(), 1);
        var stats = json.valueToTree(queries.stats(range));
        assertThat(stats.at("/human/byReason/MODEL_UNSURE/SCALPER").asLong()).isPositive();
        assertThat(stats.at("/human/rejudgedByStage/HUMAN").asLong()).isEqualTo(humanBefore + 1);
        assertThat(stats.at("/human/rejudgedByStage/MODEL").asLong()).isEqualTo(modelBefore);
        for (String initial : List.of("NORMAL", "SCALPER")) {
            long auto = post("普通讨论" + initial);
            reply(initial);
            moderate.moderate(auto);
            boolean visible = initial.equals("NORMAL");
            human.judge(auto, visible ? "SCALPER" : "NORMAL",
                    visible ? PostStatus.VISIBLE : PostStatus.REMOVED, List.of(), 1);
            human.judge(auto, initial, visible ? PostStatus.REMOVED : PostStatus.VISIBLE, List.of(), 1);
        }
        var after = json.valueToTree(queries.stats(range));
        assertThat(after.at("/human/rejudgedByStage/MODEL").asLong()).isEqualTo(modelBefore + 2);
        assertThat(after.at("/human/rejudgedByStage/HUMAN").asLong()).isEqualTo(humanBefore + 3);
        assertThat(stats.at("/human/direct").asLong()).isPositive();
        mvc.perform(bearer(getRequest("/api/admin/moderation/export"), userToken()))
                .andExpect(status().isForbidden());
        String nd =
                mvc.perform(bearer(getRequest("/api/admin/moderation/export"), adminToken()))
                        .andExpect(status().isOk())
                        .andExpect(header().string("Cache-Control", "no-store"))
                        .andReturn()
                        .getResponse()
                        .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(nd.lines().filter(line -> line.contains(marker)).toList())
                .singleElement()
                .asString()
                .contains("NORMAL");
        assertThat(
                        db.sql("SELECT * FROM fd_ai_call WHERE id=?")
                                .param(get(id).aiCallId())
                                .query()
                                .singleRow()
                                .toString())
                .doesNotContain(marker, "13900009999");
        assertThat(logs.getAll()).doesNotContain(marker, "13900009999");
    }

    @Test
    void postingRequiresVerifiedIdentityAndPublishedDrop() throws Exception {
        var path = "/api/drops/" + drop + "/posts";
        var payload =
                json.writeValueAsString(
                        Map.of("content", "好看", "clientRequestId", UUID.randomUUID()));
        mvc.perform(postRequest(path, payload)).andExpect(status().isUnauthorized());
        mvc.perform(bearer(postRequest(path, payload), userToken()))
                .andExpect(status().isForbidden());
        var token = tokens.issue(new LoginUser(author.getId(), "用户", UserRole.USER));
        for (String input : List.of("", "😀".repeat(501), "a\u0001b")) {
            String invalid =
                    json.writeValueAsString(
                            Map.of("content", input, "clientRequestId", UUID.randomUUID()));
            mvc.perform(bearer(postRequest(path, invalid), token))
                    .andExpect(status().isBadRequest());
        }
        db.sql("UPDATE fd_drop SET status='DRAFT' WHERE id=?").param(drop).update();
        mvc.perform(bearer(postRequest(path, payload), token)).andExpect(status().isNotFound());
    }

    @Test
    void publishingDuringWindowAndFailedWindowLookup() {
        var coord = mock(DropQueryService.class);
        var current = LocalDateTime.now(clock);
        var cfg =
                new ModerationProperties(
                        config.rulesVersion(),
                        config.contentMaxChars(),
                        config.rateLimit(),
                        config.maxModelAttempts(),
                        config.modelClaimLease(),
                        config.inFlightRedispatchAfter(),
                        config.relay(),
                        config.consumer(),
                        new ModerationProperties.Throttle(
                                true,
                                config.throttle().checkInterval(),
                                1,
                                2,
                                config.throttle().windows()),
                        config.lead(),
                        config.rabbit());
        var control = mock(ConsumerControl.class);
        when(coord.timesBetween(any(), any()))
                .thenReturn(
                        List.of(
                                new DropTimes(
                                        drop,
                                        current,
                                        current.plusHours(1),
                                        current.plusHours(4))));
        var throttle =
                new ThrottleService(
                        coord,
                        cfg,
                        control,
                        Clock.fixed(current.atZone(clock.getZone()).toInstant(), clock.getZone()));
        var writer =
                new PostService(
                        posts,
                        rules,
                        userService,
                        ctx.getBean(DropQueryService.class),
                        throttle,
                        cfg,
                        tx,
                        clock);
        throttle.refresh();
        verify(control).apply(1, 2);
        assertThat(
                        writer.create(drop, false, author.getId(), "玩具", UUID.randomUUID())
                                .post()
                                .status())
                .isEqualTo(PostStatus.QUEUED_HIDDEN);
        when(coord.timesBetween(any(), any())).thenReturn(List.of());
        throttle.refresh();
        verify(control).apply(4, 20);
        assertThat(
                        writer.create(drop, false, author.getId(), "玩具", UUID.randomUUID())
                                .post()
                                .status())
                .isEqualTo(PostStatus.QUEUED_VISIBLE);
        assertThat(
                        writer.create(drop, false, author.getId(), "代抽", UUID.randomUUID())
                                .post()
                                .status())
                .isEqualTo(PostStatus.QUEUED_HIDDEN);
        when(coord.timesBetween(any(), any())).thenThrow(new IllegalStateException());
        throttle.refresh();
        assertThat(throttle.state().sensitive()).isTrue();
    }

    @Test
    void concurrentClientRequestIdsHaveOneWinner() throws Exception {
        var key = UUID.randomUUID();
        var barrier = new CyclicBarrier(2);
        var pool = Executors.newFixedThreadPool(2);
        Callable<PostRepository.Created> create =
                () -> {
                    barrier.await();
                    return service.create(drop, false, author.getId(), "玩具", key);
                };
        try {
            var a = pool.submit(create);
            var b = pool.submit(create);
            var first = a.get(5, TimeUnit.SECONDS);
            var second = b.get(5, TimeUnit.SECONDS);
            assertThat(first.post().id()).isEqualTo(second.post().id());
            assertThat(first.fresh()).isNotEqualTo(second.fresh());
            assertThat(
                            count(
                                    "SELECT COUNT(*) FROM fd_post WHERE client_request_id=?",
                                    key.toString()))
                    .isOne();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void manualDecisionDuringGatewayCallCannotBeOverwritten() throws Exception {
        long id = post("普通玩具");
        var barrier = new CyclicBarrier(2);
        var allowReply = new CountDownLatch(1);
        stub.enqueue(
                () -> {
                    try {
                        barrier.await(3, TimeUnit.SECONDS);
                        assertTrue(allowReply.await(4, TimeUnit.SECONDS));
                    } catch (Exception e) {
                        throw new AssertionError(e);
                    }
                    return ok("NORMAL");
                });
        var pool = Executors.newSingleThreadExecutor();
        try {
            var work = pool.submit(() -> moderate.moderate(id));
            barrier.await(3, TimeUnit.SECONDS);
            human.judge(id, "SCALPER", PostStatus.QUEUED_VISIBLE, List.of(), 1);
            allowReply.countDown();
            assertThat(work.get(4, TimeUnit.SECONDS))
                    .isEqualTo(ModerationService.Result.ALREADY_DONE);
            assertThat(get(id).decidedBy()).isEqualTo("HUMAN");
            assertThat(get(id).autoOutcome()).isNull();
            assertThat(count("SELECT COUNT(*) FROM fd_post_review WHERE post_id=?", id)).isOne();
        } finally {
            allowReply.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void historicalRulesResolvePhoneAndStoredVerdict() throws Exception {
        var target = user();
        String encoded = target.getPhone().replace("1", "幺");
        long id = post("联系" + encoded);
        db.sql("UPDATE fd_post SET rule_verdict='BLOCK' WHERE id=?").param(id).update();
        var next =
                new com.fairdrop.moderation.infrastructure.FileRuleSetLoader(
                        new org.springframework.core.io.DefaultResourceLoader(),
                        json,
                        "classpath:moderation/fixtures/rules/",
                        "v2");
        var worker =
                new ModerationService(
                        posts,
                        links,
                        reviews,
                        next,
                        users,
                        req -> {
                            throw new AssertionError("已记录 BLOCK");
                        },
                        clock,
                        tx,
                        events,
                        config);
        worker.moderate(id);
        assertThat(
                        count(
                                "SELECT COUNT(*) FROM fd_scalper_link WHERE post_id=? AND user_id=?"
                                        + " AND `signal`='PHONE'",
                                id,
                                target.getId()))
                .isOne();
        assertThat(next.get(next.currentVersion()).evaluate(encoded).phones()).isEmpty();
    }
}
