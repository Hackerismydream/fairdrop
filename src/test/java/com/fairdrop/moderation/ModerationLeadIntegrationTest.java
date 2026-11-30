package com.fairdrop.moderation;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fairdrop.common.BizException;
import com.fairdrop.draw.*;
import com.fairdrop.drop.*;
import com.fairdrop.moderation.application.*;
import com.fairdrop.moderation.domain.*;
import com.fairdrop.registration.readiness.DrawReadinessService;
import com.fairdrop.support.*;
import com.fairdrop.user.*;

import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;

@DirtiesContext
@TestPropertySource(
        properties = {
            "fairdrop.moderation.relay.interval=1h",
            "fairdrop.moderation.lead.sync-interval=1h",
            "fairdrop.registration.ack-mode=SYNC_DB",
            "fairdrop.registration.settle-after-close=0s"
        })
class ModerationLeadIntegrationTest extends ModerationTestBase {
    @Autowired JdbcClient db;
    @Autowired JudgeService judge;
    @Autowired LeadSyncService sync;
    @Autowired PostService posts;
    @Autowired ModerationService moderate;
    @Autowired LeadAssessment assessment;
    @Autowired ScalperLeadReadiness checks;
    @Autowired ScalperLeadQuery query;
    @Autowired ScalperLeadService review;
    @Autowired DrawRoster roster;
    @Autowired DrawExclusionQuery exclusions;
    @Autowired DrawReadinessService readiness;
    @Autowired DrawConfiguration configuration;
    @Autowired DrawPublication publication;
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean Clock clock;
    @Autowired UserMapper userMapper;
    @Autowired UserService users;
    @Autowired DrawRunner runner;
    @org.springframework.boot.test.web.server.LocalServerPort int port;
    User author;
    long drop, sku;
    LocalDateTime close;

    @BeforeEach
    void fixture() {
        for (String table :
                List.of("fd_scalper_lead", "fd_scalper_link", "fd_post_review", "fd_post"))
            db.sql("DELETE FROM " + table).update();
        author = user();
        drop = drop();
    }

    User user() {
        var u = users.findOrCreateByPhone(TestData.randomPhone());
        u.setRealNameHash(UUID.randomUUID().toString());
        userMapper.updateById(u);
        return u;
    }

    long drop() {
        close = LocalDateTime.now(clock).minusMinutes(10);
        var key = new org.springframework.jdbc.support.GeneratedKeyHolder();
        db.sql(
                        "INSERT INTO"
                            + " fd_drop(title,skin,opens_at,closes_at,draw_at,payment_window_minutes,status)"
                            + " VALUES ('复核','trendy-toy',?,?,?,30,'PUBLISHED')")
                .params(close.minusHours(2), close, close.plusMinutes(1))
                .update(key);
        long id = key.getKey().longValue();
        var sk = new org.springframework.jdbc.support.GeneratedKeyHolder();
        db.sql("INSERT INTO fd_drop_sku(drop_id,name,total_quota) VALUES (?,'单款',1)")
                .param(id)
                .update(sk);
        sku = sk.getKey().longValue();
        configuration.pinPublished(id);
        return id;
    }

    void register(long user) {
        db.sql("INSERT INTO fd_registration(drop_id,user_id,sku_id,accepted_at) VALUES (?,?,?,?)")
                .params(drop, user, sku, close.minusSeconds(7))
                .update();
    }

    long post(String text, boolean before) {
        long id = posts.create(drop, false, author.getId(), text, UUID.randomUUID()).post().id();
        if (before)
            db.sql("UPDATE fd_post SET created_at=? WHERE id=?")
                    .params(close.minusSeconds(1), id)
                    .update();
        return id;
    }

    ScalperLeadQuery.LeadView lead(long user) {
        return query.page(drop, null).items().stream()
                .filter(l -> l.userId() == user)
                .findFirst()
                .orElseThrow();
    }

    void decide(long user, boolean exclude) {
        var l = lead(user);
        review.decide(drop, l.id(), l.status(), exclude, l.latestLinkId(), null, 1);
    }

    @Test
    void liveEvidenceAndReviewHistory() {
        var target = user();
        String phone = target.getPhone().replace("0", "零");
        long p = post("代抽，电话" + phone, true);
        register(author.getId());
        assertThat(checks.check(drop)).anyMatch(s -> s.contains("排队"));
        moderate.moderate(p);
        Await.until(
                Duration.ofSeconds(5),
                "提交后同步作者",
                () -> query.page(drop, null).items(),
                items -> items.size() == 1);
        register(target.getId());
        assertThat(assessment.assess(drop, close).unreviewed())
                .containsExactlyInAnyOrder(author.getId(), target.getId());
        sync.refresh(drop);
        assertThat(lead(target.getId()).evidence())
                .singleElement()
                .extracting("signal")
                .isEqualTo("PHONE");
        decide(author.getId(), false);
        decide(target.getId(), false);
        assertThat(checks.check(drop)).isEmpty();
        long fresh = post("包中，微信abcdef7，电话" + phone, true);
        moderate.moderate(fresh);
        sync.refresh(drop);
        assertThat(lead(target.getId()).status()).isEqualTo(LeadStatus.PENDING);
        judge.judge(p, "NORMAL", PostStatus.REMOVED, List.of(), 1);
        judge.judge(fresh, "NORMAL", PostStatus.REMOVED, List.of(), 1);
        sync.refresh(drop);
        assertThat(lead(target.getId()).status()).isEqualTo(LeadStatus.WITHDRAWN);
        long late = post("代抽 手机" + phone, false);
        moderate.moderate(late);
        sync.refresh(drop);
        assertThat(lead(author.getId()).status()).isEqualTo(LeadStatus.PENDING);
        assertThat(lead(target.getId()).status()).isEqualTo(LeadStatus.WITHDRAWN);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void withdrawnEvidenceBlocksFreezeUntilResolved(boolean manual) {
        var target = user();
        register(target.getId());
        long p = post("包中，电话" + target.getPhone(), true);
        moderate.moderate(p);
        sync.refresh(drop);
        if (manual)
            roster.exclude(
                    drop,
                    new DrawRoster.Exclusion(target.getId(), DrawRoster.Reason.MANUAL, null, 1));
        decide(target.getId(), true);
        var lead = lead(target.getId());
        assertThat(lead.exclusionReason()).isEqualTo(manual ? "MANUAL" : "SCALPER_LEAD");
        assertThat(checks.check(drop)).isEmpty();
        judge.judge(p, "NORMAL", PostStatus.REMOVED, List.of(), 1);
        sync.refresh(drop);
        assertThat(checks.check(drop)).anyMatch(s -> s.contains("证据已撤销"));
        assertThatThrownBy(() -> roster.freeze(drop, false))
                .extracting("code")
                .isEqualTo("DRAW_NOT_READY");
        assertThatThrownBy(
                        () -> review.decide(drop, lead.id(), LeadStatus.EXCLUDED, true, 0, null, 1))
                .extracting("code")
                .isEqualTo("LEAD_NO_EVIDENCE");
        if (manual) {
            roster.removeManual(drop, target.getId());
            assertThatThrownBy(() -> roster.freeze(drop, false))
                    .extracting("code")
                    .isEqualTo("DRAW_NOT_READY");
            sync.refresh(drop);
            assertThat(lead(target.getId()).status()).isEqualTo(LeadStatus.WITHDRAWN);
        } else {
            decide(target.getId(), false);
        }
        assertThat(checks.check(drop)).isEmpty();
        assertThat(exclusions.exclusionReasons(drop, List.of(target.getId()))).isEmpty();
    }

    @Test
    void manualDeletionAndLateEvidence() {
        register(author.getId());
        long p = post("代抽 私我", false);
        moderate.moderate(p);
        sync.refresh(drop);
        roster.exclude(
                drop, new DrawRoster.Exclusion(author.getId(), DrawRoster.Reason.MANUAL, null, 1));
        decide(author.getId(), true);
        roster.removeManual(drop, author.getId());
        assertThat(checks.check(drop)).anyMatch(s -> s.contains("没复核"));
        sync.refresh(drop);
        assertThat(lead(author.getId()).status()).isEqualTo(LeadStatus.PENDING);
        decide(author.getId(), true);
        roster.freeze(drop, false);
        assertThatThrownBy(() -> decide(author.getId(), false))
                .extracting("code")
                .isEqualTo("DRAW_FROZEN");
        var second = user();
        register(second.getId());
        author = second;
        moderate.moderate(post("代抽 私我", false));
        sync.refresh(drop);
        assertThat(lead(second.getId()).status()).isEqualTo(LeadStatus.LATE);
        assertThat(exclusions.exclusionReasons(drop, List.of(second.getId()))).isEmpty();
    }

    @Test
    void timedFreezeAndVerify() throws Exception {
        var fixed = clock.instant();
        doReturn(fixed).when(clock).instant();
        doReturn(fixed.toEpochMilli()).when(clock).millis();
        register(author.getId());
        moderate.moderate(post("代抽 私我", false));
        sync.refresh(drop);
        runner.tick();
        assertThat(exclusions.isFrozen(drop)).isFalse();
        decide(author.getId(), true);
        runner.tick();
        assertThat(exclusions.isFrozen(drop)).isTrue();
        var publishedAt = fixed.plusSeconds(20);
        doReturn(publishedAt).when(clock).instant();
        doReturn(publishedAt.toEpochMilli()).when(clock).millis();
        Await.until(
                Duration.ofSeconds(25),
                "补冻并公布",
                () -> {
                    runner.tick();
                    return publication.document(drop);
                },
                d -> d.status().equals("PUBLISHED"));
        assertThat(publication.document(drop).commitment().lateCommit()).isTrue();
        assertThat(publication.exclusions(drop)).contains("SCALPER_LEAD");
        var p =
                new ProcessBuilder(
                                "python3",
                                "-BI",
                                "tools/draw-verify/verify_draw.py",
                                "--base-url",
                                "http://127.0.0.1:" + port,
                                "--drop",
                                String.valueOf(drop))
                        .redirectErrorStream(true)
                        .start();
        String output = new String(p.getInputStream().readAllBytes());
        assertThat(p.waitFor()).as(output).isZero();
    }

    @Test
    void noPostsSkipsRegistrationAndReadinessFailsClosed() {
        var lookup = mock(RegistrationLookup.class);
        var catalog = mock(LinkRepository.class);
        var leads = mock(LeadRepository.class);
        var assessment =
                new LeadAssessment(
                        leads,
                        catalog,
                        lookup,
                        exclusions,
                        ctx.getBean(ModerationProperties.class));
        var contributor =
                new ScalperLeadReadiness(
                        ctx.getBean(DropQueryService.class),
                        ctx.getBean(PostRepository.class),
                        ctx.getBean(ReviewRepository.class),
                        lookup,
                        assessment,
                        ctx.getBean(ModerationProperties.class));
        assertThat(contributor.check(drop)).isEmpty();
        verifyNoInteractions(lookup);
        var guarded =
                new DrawReadinessService(
                        ctx.getBean(DropMapper.class),
                        ctx.getBean(com.fairdrop.registration.RegistrationMapper.class),
                        ctx.getBean(com.fairdrop.registration.RegistrationGate.class),
                        ctx.getBean(com.fairdrop.registration.readiness.RabbitQueueProbe.class),
                        ctx.getBean(com.fairdrop.registration.readiness.StreamBacklogProbe.class),
                        ctx.getBean(com.fairdrop.registration.RegistrationProperties.class),
                        clock,
                        List.of(
                                id -> {
                                    throw new IllegalStateException("fixture");
                                }));
        var result = guarded.check(drop);
        assertThat(result.ready()).isFalse();
        assertThat(result.reasons()).anyMatch(reason -> reason.contains("检查失败"));
    }

    @Autowired org.springframework.context.ApplicationContext ctx;

    @Test
    void openReviewsOnlyBlockRegisteredCandidatesBeforeClose() {
        register(author.getId());
        long id = post("普通玩具", true);
        var stub = ctx.getBean(com.fairdrop.ai.infrastructure.StubModelClient.class);
        stub.enqueue(
                () ->
                        new com.fairdrop.ai.domain.ModelClient.Reply(
                                com.fairdrop.ai.domain.AttemptOutcome.OK,
                                "{\"verdict\":\"UNSURE\",\"categories\":[],\"evasion\":[]}",
                                null,
                                null));
        moderate.moderate(id);
        assertThat(checks.check(drop)).anyMatch(reason -> reason.contains("待人工审核"));
        judge.judge(id, "NORMAL", PostStatus.IN_REVIEW, List.of(), 1);
        assertThat(checks.check(drop)).isEmpty();
        long late = post("普通玩具", false);
        assertThat(checks.check(drop)).isEmpty();
    }

    @Test
    void guardManualApiAndSkin() throws Exception {
        register(author.getId());
        moderate.moderate(post("代抽 私我", false));
        sync.refresh(drop);
        String uri = "/api/admin/drops/" + drop + "/draw/exclusions";
        String admin = adminToken();
        mvc.perform(
                        bearer(
                                request(
                                        "POST",
                                        uri,
                                        "{\"userId\":"
                                                + author.getId()
                                                + ",\"reasonCode\":\"SCALPER_LEAD\"}"),
                                admin))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        decide(author.getId(), true);
        mvc.perform(bearer(delete(uri).param("userId", author.getId().toString()), admin))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("EXCLUSION_FROM_LEAD"));
        var l = lead(author.getId());
        db.sql("UPDATE fd_drop SET skin='concert' WHERE id=?").param(drop).update();
        assertThatThrownBy(
                        () ->
                                review.decide(
                                        drop,
                                        l.id(),
                                        LeadStatus.EXCLUDED,
                                        false,
                                        l.latestLinkId(),
                                        null,
                                        1))
                .extracting("code")
                .isEqualTo("DROP_NOT_FOUND");
    }

    @Test
    void exclusionAndFreezeSeeTheSameRoster() throws Exception {
        var pool = Executors.newFixedThreadPool(2);
        try {
            for (int i = 0; i < 20; i++) {
                if (i > 0) drop = drop();
                author = user();
                register(author.getId());
                moderate.moderate(post("代抽 私我", false));
                sync.refresh(drop);
                decide(author.getId(), false);
                var reviewed = lead(author.getId());
                var together = new CyclicBarrier(2);
                var exclude =
                        pool.submit(
                                () -> {
                                    together.await();
                                    try {
                                        review.decide(
                                                drop,
                                                reviewed.id(),
                                                LeadStatus.DISMISSED,
                                                true,
                                                reviewed.latestLinkId(),
                                                null,
                                                1);
                                        return true;
                                    } catch (BizException changed) {
                                        assertThat(changed.code()).isEqualTo("DRAW_FROZEN");
                                        return false;
                                    }
                                });
                var freeze =
                        pool.submit(
                                () -> {
                                    together.await();
                                    roster.freeze(drop, false);
                                    return true;
                                });
                boolean excluded = exclude.get(6, TimeUnit.SECONDS);
                assertThat(freeze.get(6, TimeUnit.SECONDS)).isTrue();
                assertThat(lead(author.getId()).status())
                        .isEqualTo(excluded ? LeadStatus.EXCLUDED : LeadStatus.DISMISSED);
                assertThat(publication.exclusions(drop).contains("SCALPER_LEAD"))
                        .isEqualTo(excluded);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void manualRemovalAndFreezeRace() throws Exception {
        var pool = Executors.newFixedThreadPool(2);
        try {
            for (int iteration = 0; iteration < 20; iteration++) {
                if (iteration > 0) drop = drop();
                author = user();
                register(author.getId());
                moderate.moderate(post("代抽 私我", false));
                sync.refresh(drop);
                var l = lead(author.getId());
                var gate = new CyclicBarrier(2);
                var one =
                        pool.submit(
                                () -> {
                                    gate.await();
                                    review.decide(
                                            drop,
                                            l.id(),
                                            LeadStatus.PENDING,
                                            true,
                                            l.latestLinkId(),
                                            null,
                                            1);
                                    return true;
                                });
                var two =
                        pool.submit(
                                () -> {
                                    gate.await();
                                    try {
                                        roster.removeManual(drop, author.getId());
                                    } catch (BizException denied) {
                                        assertThat(denied.code()).isEqualTo("EXCLUSION_FROM_LEAD");
                                    }
                                    return true;
                                });
                assertThat(one.get(5, TimeUnit.SECONDS)).isTrue();
                two.get(5, TimeUnit.SECONDS);
                assertThat(exclusions.exclusionReasons(drop, List.of(author.getId())))
                        .containsEntry(author.getId(), "SCALPER_LEAD");
                var barrier = new CyclicBarrier(2);
                var freeze =
                        pool.submit(
                                () -> {
                                    barrier.await();
                                    roster.freeze(drop, false);
                                    return true;
                                });
                var dismiss =
                        pool.submit(
                                () -> {
                                    barrier.await();
                                    try {
                                        review.decide(
                                                drop,
                                                l.id(),
                                                LeadStatus.EXCLUDED,
                                                false,
                                                l.latestLinkId(),
                                                null,
                                                1);
                                        return true;
                                    } catch (BizException e) {
                                        assertThat(e.code()).isEqualTo("DRAW_FROZEN");
                                        return false;
                                    }
                                });
                freeze.get(5, TimeUnit.SECONDS);
                boolean dismissed = dismiss.get(5, TimeUnit.SECONDS);
                assertThat(exclusions.isFrozen(drop)).isTrue();
                assertThat(lead(author.getId()).status())
                        .isEqualTo(dismissed ? LeadStatus.DISMISSED : LeadStatus.EXCLUDED);
                assertThat(exclusions.exclusionReasons(drop, List.of(author.getId())).isEmpty())
                        .isEqualTo(dismissed);
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
