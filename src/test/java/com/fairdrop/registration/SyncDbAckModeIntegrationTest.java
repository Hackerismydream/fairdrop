package com.fairdrop.registration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fairdrop.registration.syncdb.SyncDbRegistrationController;
import com.fairdrop.support.Await;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

/**
 * SYNC_DB：请求线程里判阶段、判资格，INSERT 提交了才回 200。走真实的 HTTP 和 MySQL。
 *
 * <p>单独一个上下文，跑完就关掉（@DirtiesContext）。截止按应用的 Clock 判，所以等截止也是等应用的时钟，
 * 不是 Redis 的时钟。
 */
@TestPropertySource(properties = "fairdrop.registration.ack-mode=SYNC_DB")
@DirtiesContext
class SyncDbAckModeIntegrationTest extends RegistrationTestBase {

    /** 前端 web/src/api/types.ts 里 RegisterResponse、MyRegistration、DrawReadiness 用到的字段。 */
    private static final Set<String> REGISTER_FIELDS = Set.of("status", "message", "dropId", "skuId", "acceptedAt");
    private static final Set<String> MINE_FIELDS =
            Set.of("dropId", "status", "skuId", "acceptedAt", "message", "verifying");
    private static final Set<String> READINESS_FIELDS = Set.of("dropId", "ackMode", "redisTime", "closesAt",
            "deadlinePassed", "settleAfterCloseMillis", "settled", "mainQueue", "deadLetterQueue", "stream",
            "dbRegistrations", "redisBitcount", "bitcountNote", "ready", "reasons");

    @Autowired
    private ApplicationContext context;

    @Test
    void onlyTheSynchronousController_isRegistered_andItAnswersOnTheRequestThread() throws Exception {
        assertThat(context.getBeansOfType(RegistrationController.class)).isEmpty();
        assertThat(context.getBeansOfType(SyncDbRegistrationController.class)).hasSize(1);

        TestDrop drop = openDrop();
        TestUser user = verifiedUser();
        // 没有走 Servlet 异步：方法返回的就是响应，返回时库里已经有这一行
        mvc.perform(bearer(post("/api/drops/" + drop.id() + "/registrations"), user.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"skuId\":" + drop.skuId() + "}"))
                .andExpect(request().asyncNotStarted())
                .andExpect(status().isOk());
        assertThat(dbCount(drop)).isEqualTo(1);

        // 和别的接口一样要登录
        mvc.perform(post("/api/drops/" + drop.id() + "/registrations")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"skuId\":" + drop.skuId() + "}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void sameUserConcurrently_oneRow_andExactlyOneSuccess() throws Exception {
        TestDrop drop = openDrop();
        TestUser user = verifiedUser();
        List<Callable<Response>> tasks = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            tasks.add(() -> register(user, drop));
        }

        List<Response> responses = concurrently(50, tasks);

        Map<String, Long> byStatus = countByStatus(responses);
        assertThat(byStatus).as("%s", byStatus).containsOnlyKeys("200 REGISTERED", "200 ALREADY_REGISTERED");
        assertThat(byStatus.get("200 REGISTERED")).isEqualTo(1);
        assertThat(dbCount(drop)).isEqualTo(1);
        // 回答里的受理时间都是库里这一行的
        Registration row = registrationMapper.findOne(drop.id(), user.id());
        assertThat(responses).allSatisfy(r -> assertThat(LocalDateTime.parse(r.text("acceptedAt")))
                .isEqualTo(row.getAcceptedAt()));
        // 不用 Redis 去重：没有去重位、没有首次受理记录
        assertThat(gate.isMarked(drop.id(), user.id())).isFalse();
        assertThat(gate.firstAccept(drop.id(), user.id())).isNull();
    }

    @Test
    void distinctUsersConcurrently_allRegistered_andTheAcceptedTimeIsTheRow() throws Exception {
        assertUsersRegisteredWithStoredTime(50, 16);
    }

    @Test
    @Tag("stress")
    void manyUsersConcurrently_allRegistered_andTheAcceptedTimeIsTheRow() throws Exception {
        assertUsersRegisteredWithStoredTime(200, 50);
    }

    private void assertUsersRegisteredWithStoredTime(int userCount, int concurrency) throws Exception {
        TestDrop drop = openDrop();
        List<TestUser> users = verifiedUsers(userCount);
        List<Callable<Response>> tasks = new ArrayList<>();
        for (TestUser u : users) {
            tasks.add(() -> register(u, drop));
        }

        List<Response> responses = concurrently(concurrency, tasks);

        assertThat(countByStatus(responses)).isEqualTo(Map.of("200 REGISTERED", (long) userCount));
        assertThat(dbCount(drop)).isEqualTo(userCount);
        Registration row = registrationMapper.findOne(drop.id(), users.get(7).id());
        assertThat(row.getAcceptedAt()).isEqualTo(LocalDateTime.parse(responses.get(7).text("acceptedAt")));
        assertThat(row.getSkuId()).isEqualTo(drop.skuId());
    }

    @Test
    void endpointsTheFrontendUses_returnAllTheirFields() {
        TestDrop drop = openDrop();
        TestUser user = verifiedUser();

        Response before = myRegistration(user, drop);
        assertThat(before.status()).isEqualTo(200);
        // skuId、acceptedAt 是 null，按全局配置不输出，和另外两种模式一样
        assertThat(fields(before.body())).isEqualTo(new TreeSet<>(Set.of("dropId", "status", "message", "verifying")));
        assertThat(before.text("status")).isEqualTo("NOT_REGISTERED");
        assertThat(before.body().get("verifying").asBoolean()).isFalse();

        Response first = register(user, drop);
        assertThat(first.status()).isEqualTo(200);
        assertThat(fields(first.body())).isEqualTo(new TreeSet<>(REGISTER_FIELDS));
        assertThat(first.text("status")).isEqualTo("REGISTERED");
        assertThat(first.text("message")).isEqualTo("登记成功");
        assertThat(first.body().get("dropId").asLong()).isEqualTo(drop.id());
        assertThat(first.body().get("skuId").asLong()).isEqualTo(drop.skuId());

        Response again = register(user, drop);
        assertThat(again.status()).isEqualTo(200);
        assertThat(fields(again.body())).isEqualTo(new TreeSet<>(REGISTER_FIELDS));
        assertThat(again.text("status")).isEqualTo("ALREADY_REGISTERED");
        assertThat(again.text("message")).isEqualTo("你已经登记过这场发售");
        assertThat(again.text("acceptedAt")).isEqualTo(first.text("acceptedAt"));

        Response mine = myRegistration(user, drop);
        assertThat(fields(mine.body())).isEqualTo(new TreeSet<>(MINE_FIELDS));
        assertThat(mine.text("status")).isEqualTo("REGISTERED");
        assertThat(mine.text("message")).isEqualTo("已登记");
        assertThat(mine.body().get("skuId").asLong()).isEqualTo(drop.skuId());
        assertThat(mine.text("acceptedAt")).isEqualTo(first.text("acceptedAt"));
        assertThat(mine.body().get("verifying").asBoolean()).isFalse();

        Response readiness = readiness(admin().token(), drop.id());
        assertThat(readiness.status()).isEqualTo(200);
        assertThat(fields(readiness.body())).isEqualTo(new TreeSet<>(READINESS_FIELDS));
        assertThat(readiness.text("ackMode")).isEqualTo("SYNC_DB");
        assertThat(readiness.body().get("dbRegistrations").asLong()).isEqualTo(1);
    }

    @Test
    void switchingSku_is409_andTheRowKeepsTheFirstSku() {
        TestDrop drop = openDrop();
        long otherSku = addSku(drop);
        TestUser user = verifiedUser();

        assertThat(register(user, drop).text("status")).isEqualTo("REGISTERED");
        Response switched = register(user, drop, otherSku);

        assertThat(switched.status()).isEqualTo(409);
        assertLockedTo(switched, drop.skuId(), "测试款");
        assertThat(registrationMapper.findOne(drop.id(), user.id()).getSkuId()).isEqualTo(drop.skuId());
        assertThat(myRegistration(user, drop).body().get("skuId").asLong()).isEqualTo(drop.skuId());
    }

    @Test
    void beforeOpening_is409NotOpen() {
        LocalDateTime now = LocalDateTime.now(clock);
        TestDrop upcoming = createDrop(now.plusHours(1), now.plusHours(2));

        Response r = register(verifiedUser(), upcoming);

        assertThat(r.status()).isEqualTo(409);
        assertThat(r.text("code")).isEqualTo("REGISTRATION_NOT_OPEN");
        assertThat(dbCount(upcoming)).isZero();
    }

    @Test
    void afterTheDeadline_byTheAppClock_newAndRegisteredUsersBothGet409() {
        TestDrop drop = dropClosingIn(Duration.ofSeconds(2));
        TestUser registered = verifiedUser();
        TestUser late = verifiedUser();
        assertThat(register(registered, drop).text("status")).isEqualTo("REGISTERED");

        awaitAppClockPast(drop.closesAt());

        Response again = register(registered, drop);
        assertThat(again.status()).isEqualTo(409);
        assertThat(again.text("code")).isEqualTo("REGISTRATION_CLOSED");
        Response newcomer = register(late, drop);
        assertThat(newcomer.status()).isEqualTo(409);
        assertThat(newcomer.text("code")).isEqualTo("REGISTRATION_CLOSED");
        assertThat(dbCount(drop)).isEqualTo(1);
    }

    @Test
    void drawReadiness_judgesTheDeadlineByTheAppClock_andIsReadyAfterSettle() {
        TestDrop drop = dropClosingIn(Duration.ofSeconds(2));
        TestUser admin = admin();
        for (TestUser u : verifiedUsers(5)) {
            assertThat(register(u, drop).text("status")).isEqualTo("REGISTERED");
        }

        Response open = readiness(admin.token(), drop.id());
        assertThat(open.body().get("ready").asBoolean()).isFalse();
        assertThat(open.body().get("deadlinePassed").asBoolean()).isFalse();
        assertThat(open.body().get("reasons").toString()).contains("按应用时钟");

        awaitAppClockPast(drop.closesAt());
        Response settling = readiness(admin.token(), drop.id());
        assertThat(settling.body().get("deadlinePassed").asBoolean()).isTrue();
        assertThat(settling.body().get("ready").asBoolean()).isFalse();
        assertThat(settling.body().get("reasons").toString()).contains("还没提交完");

        // 队列和 Stream 都没有东西，静置期一过就 ready，不用等排空
        awaitAppClockPast(drop.closesAt().plus(properties.settleAfterClose()));
        Response ready = Await.until(Duration.ofSeconds(10), "开抽前检查变成 ready",
                () -> readiness(admin.token(), drop.id()), r -> r.body().get("ready").asBoolean());
        assertThat(ready.body().get("settled").asBoolean()).isTrue();
        assertThat(ready.body().get("reasons")).isEmpty();
        assertThat(ready.body().get("dbRegistrations").asLong()).isEqualTo(5);
        assertThat(ready.body().get("redisBitcount").asLong()).isZero();
        assertThat(ready.body().at("/mainQueue/error").isMissingNode()).isTrue();
        assertThat(ready.text("ackMode")).isEqualTo("SYNC_DB");
    }

    /** 等应用的时钟过了某个业务时间（SYNC_DB 按它判截止）。 */
    private void awaitAppClockPast(LocalDateTime businessTime) {
        Await.until(Duration.ofSeconds(60), "应用时钟过 " + businessTime, () -> LocalDateTime.now(clock),
                t -> t.isAfter(businessTime));
    }

    private static TreeSet<String> fields(JsonNode body) {
        TreeSet<String> names = new TreeSet<>();
        body.fieldNames().forEachRemaining(names::add);
        return names;
    }
}
