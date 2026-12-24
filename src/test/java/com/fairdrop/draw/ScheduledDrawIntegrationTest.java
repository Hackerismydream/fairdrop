package com.fairdrop.draw;

import static org.assertj.core.api.Assertions.assertThat;

import com.fairdrop.drop.AdminDropService;
import com.fairdrop.drop.DropForm;
import com.fairdrop.registration.RegistrationService;
import com.fairdrop.registration.readiness.DrawReadinessService;
import com.fairdrop.support.Await;
import com.fairdrop.support.IntegrationTestBase;
import com.fairdrop.support.TestData;
import com.fairdrop.user.User;
import com.fairdrop.user.UserMapper;
import com.fairdrop.user.UserRole;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.TimeUnit;

@DirtiesContext
@TestPropertySource(properties = "fairdrop.draw.scheduled=true")
class ScheduledDrawIntegrationTest extends IntegrationTestBase {
    @Autowired AdminDropService drops;
    @Autowired UserMapper users;
    @Autowired RegistrationService registrations;
    @Autowired DrawPublication publication;
    @Autowired DrawReadinessService readiness;
    @Autowired DrawRunner runner;
    @Autowired DrawProperties properties;
    @MockitoSpyBean Clock clock;

    @Test
    void dueIdsIncludesTheExactApplicationClockMarginBoundary() {
        // 真实登记窗口尚未截止，即使后台扫描到候选，readiness 也不会让它冻结。
        var close = LocalDateTime.now(clock).plusHours(1);
        var draft = drops.createDraft(new DropForm("扫描余量", close.minusHours(2), close,
                close.plusMinutes(10), 30, List.of(new DropForm.SkuForm("款式", 1))));
        long id = drops.publish(draft.id()).id();
        var snapshot = DropConfigSnapshot.parse(publication.document(id).configSnapshot());
        var start = snapshot.freezeAt().minus(properties.freezeMargin());
        org.mockito.Mockito.doReturn(start.minusMillis(1)).when(clock).instant();
        assertThat(runner.dueIds()).doesNotContain(id);
        org.mockito.Mockito.doReturn(start).when(clock).instant();
        assertThat(runner.dueIds()).contains(id);
    }

    @Test
    void scheduledFreezeUsesPublishedRoundWhenReadyBeforeMargin() {
        // Redis 的真实截止和静置期都已过去。发布、扫描和放行信标共用可控的应用时钟。
        var close = LocalDateTime.now(clock).minusMinutes(2);
        var drawAt = close.plusMinutes(10);
        org.mockito.Mockito.doReturn(close.minusMinutes(1).toInstant(DropConfigSnapshot.OFFSET))
                .when(clock).instant();
        var draft = drops.createDraft(new DropForm("准时", close.minusMinutes(2), close, drawAt, 30,
                List.of(new DropForm.SkuForm("款式", 1))));
        long id = drops.publish(draft.id()).id();
        var pending = publication.document(id);
        var snapshot = DropConfigSnapshot.parse(pending.configSnapshot());
        var start = snapshot.freezeAt().minus(properties.freezeMargin());
        org.mockito.Mockito.doReturn(start.minusMillis(1)).when(clock).instant();
        assertThat(readiness.check(id).ready()).isTrue();
        runner.tick();
        assertThat(publication.document(id).status()).isEqualTo("PENDING");

        org.mockito.Mockito.doReturn(start).when(clock).instant();
        var committed = Await.until(Duration.ofSeconds(25), "自动按原轮次承诺",
                () -> publication.document(id), doc -> doc.status().equals("COMMITTED"));
        long original = snapshot.beacon().round();
        assertThat(committed.commitment().lateCommit()).isFalse();
        assertThat(committed.commitment().beaconRound()).isEqualTo(original);
        assertThat(committed.commitment().committedAt()).isEqualTo(DropConfigSnapshot.time(start));

        var roundTime = snapshot.beacon().chain().time(original);
        org.mockito.Mockito.doReturn(roundTime).when(clock).instant();
        var published = Await.until(Duration.ofSeconds(25), "原轮次放行并公布",
                () -> publication.document(id), doc -> doc.status().equals("PUBLISHED"));
        assertThat(published.configHash()).isEqualTo(pending.configHash());
        assertThat(List.of(published.seededAt(), published.drawnAt(), published.publishedAt()))
                .containsOnly(DropConfigSnapshot.time(roundTime));
    }

    @Test
    void registeredUserIncludedAfterDeadlineAndReadinessDelay() throws Exception {
        var now = LocalDateTime.now(clock);
        var close = now.plusSeconds(4);
        // 原轮次在截止时附近，静置期结束时必定需要顺延；发布不增加门槛。
        var draft =
                drops.createDraft(
                        new DropForm(
                                "顺延",
                                now.minusMinutes(1),
                                close,
                                close,
                                30,
                                List.of(new DropForm.SkuForm("款式", 1))));
        var drop = drops.publish(draft.id());
        var user = new User();
        user.setPhone(TestData.randomPhone());
        user.setRole(UserRole.USER);
        user.setNickname("登记测试");
        user.setRealNameHash(DrawAlgorithm.hash(user.getPhone()));
        users.insert(user);
        registrations
                .register(user.getId(), drop.id(), drop.skus().get(0).id())
                .get(4, TimeUnit.SECONDS);
        var before = publication.document(drop.id());
        assertThat(before.status()).isEqualTo("PENDING");
        var doc =
                Await.until(
                        Duration.ofSeconds(45),
                        "定时开抽、公示",
                        () -> publication.document(drop.id()),
                        d -> d.status().equals("PUBLISHED"));
        assertThat(doc.commitment().lateCommit()).isTrue();
        assertThat(doc.commitment().beaconRound()).isGreaterThan(doc.commitment().originalRound());
        assertThat(doc.configHash()).isEqualTo(before.configHash());
        assertThat(doc.winnersByBucket()).containsValue(1L);
    }
}
