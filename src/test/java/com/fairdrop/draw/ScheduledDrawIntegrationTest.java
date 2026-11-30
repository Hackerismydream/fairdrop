package com.fairdrop.draw;

import static org.assertj.core.api.Assertions.assertThat;

import com.fairdrop.drop.AdminDropService;
import com.fairdrop.drop.DropForm;
import com.fairdrop.registration.RegistrationService;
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
    @Autowired Clock clock;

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
