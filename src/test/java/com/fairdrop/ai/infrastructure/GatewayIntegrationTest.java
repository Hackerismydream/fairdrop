package com.fairdrop.ai.infrastructure;

import static com.fairdrop.ai.domain.LlmFeature.ANNOUNCEMENT_CHECK;
import static com.fairdrop.ai.domain.LlmFeature.POST_MODERATION;
import static com.fairdrop.ai.domain.LlmStatus.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fairdrop.ai.application.*;
import com.fairdrop.ai.domain.*;
import com.fairdrop.ai.interfaces.AiAdminController;
import com.fairdrop.support.AdminApiTestBase;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.sql.SQLException;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

@org.junit.jupiter.api.extension.ExtendWith(
        org.springframework.boot.test.system.OutputCaptureExtension.class)
class GatewayIntegrationTest extends AdminApiTestBase {
    @Autowired AiProperties defaults;
    @Autowired AiCallRepository calls;
    @Autowired BudgetRepository budgets;
    @Autowired BudgetMapper budgetMapper;
    @Autowired PlatformTransactionManager transactions;
    @Autowired ObjectMapper json;
    @Autowired PromptCatalog catalog;
    @Autowired JdbcTemplate jdbc;

    // 晚于后台清理任务的系统时间，只有测试显式拨钟才能让行过期。
    final AtomicReference<Instant> time =
            new AtomicReference<>(Instant.parse("2036-12-01T15:59:59Z"));
    final Clock clock =
            new Clock() {
                public ZoneId getZone() {
                    return ZoneId.of("Asia/Shanghai");
                }

                public Clock withZone(ZoneId zone) {
                    return this;
                }

                public Instant instant() {
                    return time.get();
                }
            };
    final LocalDate day = LocalDate.of(2036, 12, 1);
    final StubModelClient stub = new StubModelClient();
    AiProperties config;
    FeatureGuards guards;
    GuardService guard;
    StructuredCallService gateway;
    final String valid = "{\"ok\":true,\"echo\":\"checked\"}";

    @BeforeEach
    void setup() {
        jdbc.update("DELETE FROM fd_ai_call");
        jdbc.update("DELETE FROM fd_ai_budget");
        configure(2, 200, "5", 10, 1, Duration.ofSeconds(5));
    }

    void configure(int slots, int cap, String money, int samples, int retries, Duration deadline) {
        var policy =
                new AiProperties.Feature(
                        true,
                        slots,
                        Duration.ofMillis(100),
                        Duration.ofSeconds(1),
                        deadline,
                        retries,
                        1,
                        12000,
                        1500,
                        cap,
                        new BigDecimal(money),
                        new BigDecimal("0.05"),
                        new AiProperties.Breaker(20, samples, 0.5, Duration.ofSeconds(3)));
        var features = new EnumMap<>(defaults.features());
        features.put(ANNOUNCEMENT_CHECK, policy);
        config =
                new AiProperties(
                        "stub",
                        Duration.ofMinutes(3),
                        defaults.deepseek(),
                        defaults.pricing(),
                        defaults.prompts(),
                        features);
        wire(config);
    }

    void wire(AiProperties properties) {
        wire(properties, stub);
    }

    void wire(AiProperties properties, ModelClient client) {
        guards = new AiConfiguration().featureGuards(properties, clock);
        guard = new GuardService(properties, guards, calls, budgets, json, clock, transactions);
        gateway = new StructuredCallService(catalog, guard, client, properties, json, clock);
    }

    LlmRequest request(String key) {
        return new LlmRequest(
                ANNOUNCEMENT_CHECK,
                key,
                "PROBE",
                "scope",
                "gateway-probe",
                Map.of("token", "private-input-marker"),
                "eval");
    }

    CallMeta meta(String key) {
        return new CallMeta(
                ANNOUNCEMENT_CHECK,
                key,
                "PROBE",
                "scope",
                "direct",
                "v1",
                "1".repeat(64),
                "2".repeat(64),
                null);
    }

    // 用当前用例的功能守卫序列化管理接口，使半开和不可用状态不污染共享上下文。
    private JsonNode adminFeatures() {
        var query = new AiCallQueryService(calls, budgets, guards, config, clock, catalog);
        return json.valueToTree(new AiAdminController(query, json).features());
    }

    ModelClient.Reply reply(AttemptOutcome outcome, String content) {
        return new ModelClient.Reply(outcome, content, null, null);
    }

    CircuitBreaker breaker() {
        return guards.byFeature().get(ANNOUNCEMENT_CHECK).circuit().breaker();
    }

    void attempt(GuardedCall call, AttemptOutcome outcome, Usage usage) {
        AttemptTicket t = call.beginAttempt();
        assertThat(t.allowed()).isTrue();
        call.endAttempt(t, outcome, usage);
    }

    // 外层事务的 MyBatis 会话缓存会重用上一次查询。直接读库才能观察内层事务刚提交的金额。
    private long storedCost(LocalDate date) {
        return jdbc.queryForObject(
                "SELECT cost_micro_yuan FROM fd_ai_budget WHERE feature=? AND day=?",
                Long.class,
                ANNOUNCEMENT_CHECK.name(),
                date);
    }

    @Test
    void stalledTlsHandshakeRefundsPostModerationReservation() throws Exception {
        try (var listener = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            listener.setSoTimeout(5000);
            var local =
                    deepSeekConfig(
                            URI.create("https://127.0.0.1:" + listener.getLocalPort()),
                            defaults.deepseek().connectTimeout());
            wire(local, new DeepSeekModelClient(local, json, clock));
            var request =
                    new LlmRequest(
                            POST_MODERATION,
                            "tls-timeout",
                            "PROBE",
                            "tls",
                            "gateway-probe",
                            Map.of("token", "probe"),
                            null);
            var pending = CompletableFuture.supplyAsync(() -> gateway.call(request));
            // 收到 TLS 握手记录，但不给 ServerHello。这个连接还不能发送 HTTP 正文。
            try (var socket = listener.accept()) {
                socket.setSoTimeout(5000);
                assertThat(socket.getInputStream().read()).as("TLS handshake record").isEqualTo(22);
                var result = pending.get(8, TimeUnit.SECONDS);
                var row = calls.byId(result.callId());
                var balance = budgets.balance(POST_MODERATION, day);
                assertThat(
                                tuple(
                                        row.status,
                                        row.errorCode,
                                        row.attempts,
                                        row.costMicroYuan,
                                        row.costEstimated,
                                        balance.callsUsed(),
                                        balance.costMicroYuan()))
                        .as("终态、错误码、尝试数、调用费用、估算标记、预算次数、预算费用")
                        .isEqualTo(tuple(ERROR, "CONNECT", 1, 0L, false, 1, 0L));
            }
        }
        // 两个 3 秒定时器也可能碰巧先返回 CONNECT，仍须确保默认配置留出建连判断时间。
        defaults.features()
                .forEach(
                        (feature, policy) ->
                                assertThat(defaults.deepseek().connectTimeout())
                                        .as("%s 建连超时", feature)
                                        .isLessThan(
                                                feature == LlmFeature.CS_AGENT
                                                        ? policy.firstByteTimeout()
                                                        : policy.attemptTimeout()));
    }

    private AiProperties deepSeekConfig(URI endpoint, Duration connectTimeout) {
        return new AiProperties(
                "deepseek",
                defaults.pendingStaleAfter(),
                new AiProperties.DeepSeek(
                        endpoint,
                        defaults.deepseek().model(),
                        "local-stub-only",
                        connectTimeout,
                        false),
                defaults.pricing(),
                defaults.prompts(),
                defaults.features());
    }

    @Test
    void startupWarnsForFeaturesWithEqualOrShorterAttemptTimeout(
            org.springframework.boot.test.system.CapturedOutput logs) {
        var override = deepSeekConfig(URI.create("https://127.0.0.1"), Duration.ofSeconds(20));
        new AiConfiguration().featureGuards(override, clock);
        var warnings =
                logs.getAll()
                        .lines()
                        .filter(line -> line.contains(" WARN "))
                        .collect(java.util.stream.Collectors.joining("\n"));
        assertThat(warnings)
                .contains(
                        "POST_MODERATION 的 connect-timeout=PT20S 不小于 attempt-timeout=PT3S",
                        "CS_AGENT 的 connect-timeout=PT20S 不小于 first-byte-timeout=PT15S")
                .doesNotContain("ANNOUNCEMENT_CHECK 的 connect-timeout=PT20S");
    }

    @Test
    void incrementalSettlementCrossesMidnightAndSurvivesOuterRollback(
            org.springframework.boot.test.system.CapturedOutput logs) {
        var outer = new TransactionTemplate(transactions);
        outer.setIsolationLevel(
                org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        outer.executeWithoutResult(
                tx -> {
                    try (GuardedCall call = guard.open(meta("direct"))) {
                        AttemptTicket t = call.beginAttempt(123456);
                        assertThat(t.reservedMicroYuan()).isEqualTo(123456);
                        assertThat(storedCost(day)).isEqualTo(123456);
                        time.updateAndGet(i -> i.plusSeconds(2));
                        call.endAttempt(t, AttemptOutcome.OK, new Usage(5, 7, null, 3));
                        assertThat(storedCost(day)).isEqualTo(35);
                        attempt(call, AttemptOutcome.TIMEOUT, null);
                        AiCall pending = calls.byKey("direct");
                        assertThat(pending.status).isEqualTo(PENDING);
                        assertThat(pending.attempts).isEqualTo(2);
                        assertThatThrownBy(() -> call.endAttempt(t, AttemptOutcome.OK, null))
                                .isInstanceOf(IllegalStateException.class);
                        call.finish(OK, null, null);
                    }
                    tx.setRollbackOnly();
                });
        assertThat(logs.getAll()).contains("网关收到活动事务中的调用");
        var row = calls.byKey("direct");
        assertThat(row.outputSummary).isNull();
        assertThat(row.cacheWriteTokens).isNull();
        assertThat(row.uncachedInputTokens).isEqualTo(5);
        assertThat(row.cacheReadTokens).isEqualTo(7);
        assertThat(row.costEstimated).isTrue();
        assertThat(row.costMicroYuan).isEqualTo(50035);
        assertThat(budgets.balance(ANNOUNCEMENT_CHECK, day.plusDays(1)).callsUsed()).isOne();
    }

    @Test
    void stalePendingAndUnfinishedHandles() {
        GuardedCall lost = guard.open(meta("lost"));
        attempt(lost, AttemptOutcome.OK, null);
        attempt(lost, AttemptOutcome.OK, null);
        assertThat(calls.byKey("lost").attempts).isEqualTo(2);
        time.updateAndGet(i -> i.plusSeconds(181));
        new StalePendingSweeper(calls, clock, config).sweep();
        lost.close();
        assertThat(calls.byKey("lost").status).isEqualTo(ABANDONED);
        assertThat(calls.byKey("lost").finishedAt).isNotNull();
        try (var duplicate = guard.open(meta("lost"))) {
            assertThat(duplicate.settled().orElseThrow().errorCode()).isEqualTo("STALE_PENDING");
        }
        guard.open(meta("unfinished")).close();
        assertThat(calls.byKey("unfinished").errorCode).isEqualTo("INTERNAL");
        assertThat(
                        guards.byFeature()
                                .get(ANNOUNCEMENT_CHECK)
                                .concurrency()
                                .slots()
                                .availablePermits())
                .isEqualTo(2);
    }

    @Test
    void warnsOnceForEachDeadlockRetry(org.springframework.boot.test.system.CapturedOutput logs) {
        var deadlock =
                new PessimisticLockingFailureException(
                        "插入事务已回滚", new SQLException("deadlock", "40001", 1213));
        var callRows = mock(AiCallRepository.class, delegatesTo(calls));
        doThrow(deadlock).doAnswer(delegatesTo(calls)).when(callRows).insert(any(AiCall.class));
        var budgetRows = mock(BudgetRepository.class);
        doThrow(deadlock).when(budgetRows).ensureDay(ANNOUNCEMENT_CHECK, day);
        var service =
                new GuardService(config, guards, callRows, budgetRows, json, clock, transactions);

        try (var call = service.open(meta("retry-log\ncase"))) {
            assertThatThrownBy(() -> call.beginAttempt()).isSameAs(deadlock);
        }
        String marker = "MySQL 1213 插入重试 ";
        var warnings =
                logs.getAll()
                        .lines()
                        .filter(line -> line.contains(" WARN ") && line.contains(marker))
                        .map(line -> line.substring(line.indexOf(marker) + marker.length()))
                        .toList();
        String key = " callKey=\"retry-log\\ncase\"";
        assertThat(warnings)
                .containsExactly(
                        "target=调用行 feature=ANNOUNCEMENT_CHECK retry=1" + key,
                        "target=预算行 feature=ANNOUNCEMENT_CHECK retry=1" + key,
                        "target=预算行 feature=ANNOUNCEMENT_CHECK retry=2" + key);
    }

    @Test
    void firstBudgetReservationCanExpireWhileTwoOtherCallsWait() throws Exception {
        configure(3, 2, "5", 10, 0, Duration.ofSeconds(5));
        time.set(Instant.parse("2042-02-01T04:00:00Z"));
        LocalDate budgetDay = LocalDate.now(clock);
        var reserved = new CountDownLatch(1);
        var releaseOwner = new CountDownLatch(1);
        // 暂停在真实 UPDATE 与生产代码的期限检查之间，保留该笔预留的事务和行锁。
        var ownerBudgets =
                new MybatisBudgetRepository(budgetMapper) {
                    @Override
                    public String tryReserve(
                            LlmFeature feature,
                            LocalDate day,
                            long amount,
                            int callCap,
                            long costCap) {
                        String reason = super.tryReserve(feature, day, amount, callCap, costCap);
                        reserved.countDown();
                        await(releaseOwner);
                        return reason;
                    }
                };
        var firstGuard =
                new GuardService(config, guards, calls, ownerBudgets, json, clock, transactions);
        var firstGateway =
                new StructuredCallService(catalog, firstGuard, stub, config, json, clock);
        stub.enqueue(() -> reply(AttemptOutcome.OK, valid));
        stub.enqueue(() -> reply(AttemptOutcome.OK, valid));
        var pool = Executors.newFixedThreadPool(3);
        try {
            var owner = pool.submit(() -> firstGateway.call(request("first-budget-owner")));
            await(reserved);
            int committedEmptyRows =
                    jdbc.queryForObject(
                            """
                            SELECT COUNT(*) FROM fd_ai_budget
                            WHERE feature=? AND day=? AND calls_used=0 AND cost_micro_yuan=0
                            """,
                            Integer.class,
                            ANNOUNCEMENT_CHECK.name(),
                            budgetDay);
            time.updateAndGet(t -> t.plusSeconds(4));
            var one = pool.submit(() -> gateway.call(request("first-budget-one")));
            var two = pool.submit(() -> gateway.call(request("first-budget-two")));
            awaitTwoBudgetWriters();
            time.updateAndGet(t -> t.plusSeconds(2));
            releaseOwner.countDown();

            var expired = owner.get(10, TimeUnit.SECONDS);
            assertThat(tuple(expired.status(), expired.errorCode(), expired.attempts()))
                    .isEqualTo(tuple(TIMEOUT, "DEADLINE", 0));
            var successes = List.of(one.get(10, TimeUnit.SECONDS), two.get(10, TimeUnit.SECONDS));
            assertThat(successes).allMatch(r -> r.status() == OK && r.attempts() == 1);
            assertThat(committedEmptyRows).as("预留提交前，其他事务已可见零余额行").isOne();
            long actualCost = successes.stream().mapToLong(LlmResult::costMicroYuan).sum();
            assertThat(budgets.balance(ANNOUNCEMENT_CHECK, budgetDay))
                    .isEqualTo(new BudgetRepository.Balance(2, actualCost));
        } finally {
            releaseOwner.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void budgetWaitersRecoverIfFirstInitializerRollsBack() throws Exception {
        time.set(Instant.parse("2042-02-02T04:00:00Z"));
        LocalDate budgetDay = LocalDate.now(clock);
        stub.enqueue(() -> reply(AttemptOutcome.OK, valid));
        stub.enqueue(() -> reply(AttemptOutcome.OK, valid));
        var pool = Executors.newFixedThreadPool(2);
        try {
            var waiting = new ArrayList<Future<LlmResult>>();
            new TransactionTemplate(transactions)
                    .executeWithoutResult(
                            owner -> {
                                budgetMapper.ensure(ANNOUNCEMENT_CHECK, budgetDay);
                                for (String key :
                                        List.of("budget-waiter-one", "budget-waiter-two")) {
                                    waiting.add(pool.submit(() -> gateway.call(request(key))));
                                }
                                awaitTwoBudgetWriters();
                                owner.setRollbackOnly();
                            });
            for (var future : waiting) {
                var result = future.get(10, TimeUnit.SECONDS);
                assertThat(tuple(result.status(), result.attempts())).isEqualTo(tuple(OK, 1));
            }
            assertThat(budgets.balance(ANNOUNCEMENT_CHECK, budgetDay).callsUsed()).isEqualTo(2);
        } finally {
            pool.shutdownNow();
        }
    }

    private void awaitTwoBudgetWriters() {
        org.awaitility.Awaitility.await()
                .atMost(Duration.ofSeconds(6))
                .until(
                        () ->
                                jdbc.queryForObject(
                                                """
SELECT COUNT(*) FROM information_schema.PROCESSLIST
WHERE DB=DATABASE() AND (INFO LIKE 'INSERT INTO fd_ai_budget%'
                   OR INFO LIKE 'UPDATE fd_ai_budget%')
""",
                                                Integer.class)
                                        == 2);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void waitingCallsSurviveInsertRollback(boolean sameKey) throws Exception {
        String prefix = "rollback-" + UUID.randomUUID() + "-";
        var keys = List.of(prefix + "2", prefix + (sameKey ? "2" : "4"));
        var distinctKeys = Set.copyOf(keys);
        insertPendingFixture(prefix + "5"); // 固定相邻键的后继，复现同一唯一索引间隙。
        distinctKeys.forEach(key -> stub.enqueue(() -> reply(AttemptOutcome.OK, valid)));
        var pool = Executors.newFixedThreadPool(2);
        try {
            var waiting = new ArrayList<Future<LlmResult>>();
            new TransactionTemplate(transactions)
                    .executeWithoutResult(
                            owner -> {
                                distinctKeys.forEach(this::insertPendingFixture);
                                for (String key : keys) {
                                    waiting.add(pool.submit(() -> gateway.call(request(key))));
                                }
                                // 业务账号可查看自己的语句，等两个真实 INSERT 都到达 MySQL 后才回滚。
                                org.awaitility.Awaitility.await()
                                        .atMost(Duration.ofSeconds(8))
                                        .until(() -> pendingInserts(prefix) == 2);
                                owner.setRollbackOnly();
                            });
            var results =
                    List.of(
                            waiting.get(0).get(10, TimeUnit.SECONDS),
                            waiting.get(1).get(10, TimeUnit.SECONDS));
            assertThat(results)
                    .filteredOn(r -> !r.reused())
                    .hasSize(distinctKeys.size())
                    .allMatch(r -> r.status() == OK);
            assertThat(results.stream().map(LlmResult::callId).distinct())
                    .hasSize(distinctKeys.size());
            distinctKeys.forEach(key -> assertThat(calls.byKey(key).attempts).isOne());
            assertThat(budgets.balance(ANNOUNCEMENT_CHECK, day).callsUsed())
                    .isEqualTo(distinctKeys.size());
        } finally {
            pool.shutdownNow();
        }
    }

    private void insertPendingFixture(String key) {
        jdbc.update(
                """
INSERT INTO fd_ai_call
  (call_key, feature, ref_type, ref_key, provider, model, prompt_id, prompt_version,
   prompt_sha256, input_sha256, status, started_at)
VALUES (?, 'ANNOUNCEMENT_CHECK', 'PROBE', 'scope', 'stub', 'stub', 'probe', 'v1',
        REPEAT('1',64), REPEAT('2',64), 'PENDING', NOW(3))
""",
                key);
    }

    private int pendingInserts(String prefix) {
        return jdbc.queryForObject(
                """
                SELECT COUNT(*) FROM information_schema.PROCESSLIST
                WHERE DB=DATABASE() AND INFO LIKE 'INSERT INTO fd_ai_call%' AND INFO LIKE ?
                """,
                Integer.class, "%" + prefix + "%");
    }

    @Test
    void simultaneousSameKeyOnlySendsOnce() throws Exception {
        var sends = new AtomicInteger();
        stub.enqueue(
                () -> {
                    sends.incrementAndGet();
                    return reply(AttemptOutcome.OK, valid);
                });
        var results = simultaneous(2, unused -> gateway.call(request("shared")));
        assertThat(sends).hasValue(1);
        assertThat(results)
                .filteredOn(r -> !r.reused())
                .singleElement()
                .satisfies(r -> assertThat(r.status()).isEqualTo(OK));
        assertThat(results)
                .filteredOn(LlmResult::reused)
                .singleElement()
                .satisfies(r -> assertThat(r.status()).isIn(IN_FLIGHT, OK));
        assertThat(calls.byKey("shared").attempts).isOne();
        assertThat(budgets.balance(ANNOUNCEMENT_CHECK, day).callsUsed()).isOne();
    }

    @Test
    void directGuardDeniesAtDailyCapAndReopensNextDay() {
        configure(1, 1, "5", 10, 1, Duration.ofSeconds(5));
        try (var first = guard.open(meta("first"))) {
            attempt(first, AttemptOutcome.OK, null);
            first.finish(OK, null, null);
        }
        try (var limited = guard.open(meta("limited"))) {
            var ticket = limited.beginAttempt();
            assertThat(ticket.allowed()).isFalse();
            assertThat(ticket.denyCode()).isEqualTo("DAILY_CALLS");
            var result = limited.finish(ticket.denyStatus(), ticket.denyCode(), null);
            assertThat(result.status()).isEqualTo(BUDGET_EXCEEDED);
            assertThat(result.attempts()).isZero();
        }
        time.updateAndGet(i -> i.plusSeconds(2));
        try (var reopened = guard.open(meta("next-day"))) {
            attempt(reopened, AttemptOutcome.OK, null);
            reopened.finish(OK, null, null);
        }
        assertThat(budgets.balance(ANNOUNCEMENT_CHECK, day).callsUsed()).isOne();
        assertThat(budgets.balance(ANNOUNCEMENT_CHECK, day.plusDays(1)).callsUsed()).isOne();
    }

    @Test
    void directGuardNeverSuggestsSuccessForBlockedFollowup() {
        configure(2, 100, "5", 1, 1, Duration.ofSeconds(3));
        try (var call = guard.open(meta("stream"));
                var other = guard.open(meta("other"))) {
            var ticket = call.beginAttempt();
            attempt(other, AttemptOutcome.HTTP_402, null);
            other.finish(ERROR, "HTTP_402", null);
            call.endAttempt(ticket, AttemptOutcome.OK, null);
            var blocked = call.beginAttempt();
            assertThat(blocked.allowed()).isFalse();
            assertThat(blocked.lastOutcome()).isEqualTo(AttemptOutcome.OK);
            assertThat(call.finish(blocked.denyStatus(), blocked.denyCode(), null).status())
                    .isEqualTo(ERROR);
        }
    }

    @Test
    void idempotencyDuringAndAfterCall() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        stub.enqueue(
                () -> {
                    entered.countDown();
                    await(release);
                    return reply(AttemptOutcome.OK, valid);
                });
        var first = CompletableFuture.supplyAsync(() -> gateway.call(request("same")));
        try {
            await(entered);
            assertThat(gateway.call(request("same")).status()).isEqualTo(IN_FLIGHT);
        } finally {
            release.countDown();
        }
        var original = first.get(5, TimeUnit.SECONDS);
        var reused = gateway.call(request("same"));
        assertThat(reused.reused()).isTrue();
        assertThat(reused.callId()).isEqualTo(original.callId());
        assertThat(reused.output()).isEqualTo(original.output());
        assertThat(jdbc.queryForList("SELECT * FROM fd_ai_call").toString())
                .doesNotContain("private-input-marker");
        assertThat(budgets.balance(ANNOUNCEMENT_CHECK, day).callsUsed()).isOne();
    }

    @ParameterizedTest
    @ValueSource(strings = {"not-json", "{}"})
    void schemaReaskHasItsOwnRetryAndDoesNotEchoContent(String invalid) {
        var sequence =
                new ArrayDeque<>(
                        List.of(
                                reply(AttemptOutcome.OK, invalid),
                                reply(AttemptOutcome.HTTP_5XX, null),
                                reply(AttemptOutcome.OK, valid)));
        var history = new ArrayList<List<ModelClient.Message>>();
        ModelClient client =
                (tag, messages, limit, timeout) -> {
                    history.add(List.copyOf(messages));
                    return sequence.removeFirst();
                };
        var result =
                new StructuredCallService(catalog, guard, client, config, json, clock)
                        .call(request("reask"));
        assertThat(result.status()).isEqualTo(OK);
        assertThat(result.attempts()).isEqualTo(3);
        assertThat(history.get(0)).hasSize(2);
        assertThat(history.get(1)).hasSize(3);
        assertThat(history.get(1).get(2).content()).doesNotContain(invalid);
        assertThat(breaker().snapshot().failureRate()).isCloseTo(1.0 / 3, within(.00001));
    }

    @ParameterizedTest
    @ValueSource(strings = {"not-json", "{}"})
    void breakerOpensBeforeSchemaReaskAndRetainsActualParseError(String invalid) {
        configure(2, 100, "5", 1, 1, Duration.ofSeconds(3));
        stub.enqueue(
                () -> {
                    try (var other = guard.open(meta("other"))) {
                        attempt(other, AttemptOutcome.HTTP_401, null);
                        other.finish(ERROR, "HTTP_401", null);
                    }
                    return reply(AttemptOutcome.OK, invalid);
                });
        var result = gateway.call(request("bad"));
        assertThat(result.status()).isEqualTo(PARSE_FAILED);
        assertThat(result.errorCode())
                .isEqualTo(invalid.equals("{}") ? "SCHEMA_INVALID" : "JSON_INVALID");
        assertThat(result.attempts()).isOne();
        assertThat(budgets.balance(ANNOUNCEMENT_CHECK, day).callsUsed()).isEqualTo(2);
    }

    @Test
    void openStopsRetryAndHalfOpenAllowsExactlyOneHttpAttempt() {
        for (int i = 0; i < 9; i++) {
            stub.enqueue(() -> reply(AttemptOutcome.HTTP_401, null));
            assertThat(gateway.call(request("401-" + i)).attempts()).isOne();
        }
        stub.enqueue(() -> reply(AttemptOutcome.HTTP_5XX, null));
        var stopped = gateway.call(request("last"));
        assertThat(stopped.status()).isEqualTo(ERROR);
        assertThat(stopped.errorCode()).isEqualTo("HTTP_5XX");
        assertThat(stopped.attempts()).isOne();
        assertThat(gateway.call(request("denied")).status()).isEqualTo(CIRCUIT_OPEN);
        var open = adminFeatures().at("/features/0/breaker");
        assertThat(open.path("state").asText()).isEqualTo("OPEN");
        assertThat(open.path("openUntil").asText())
                .isEqualTo(
                        breaker()
                                .snapshot()
                                .openUntil()
                                .atOffset(ZoneOffset.ofHours(8))
                                .format(java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME));
        time.updateAndGet(i -> i.plusSeconds(4));
        stub.enqueue(
                () -> {
                    assertThat(gateway.call(request("busy")).status()).isEqualTo(CIRCUIT_OPEN);
                    return reply(AttemptOutcome.TIMEOUT, null);
                });
        assertThat(gateway.call(request("failed-probe")).attempts()).isOne();
        assertThat(breaker().snapshot().state()).isEqualTo(CircuitBreaker.State.OPEN);
        time.updateAndGet(i -> i.plusSeconds(4));
        stub.enqueue(() -> reply(AttemptOutcome.OK, valid));
        assertThat(gateway.call(request("recovered")).status()).isEqualTo(OK);
        assertThat(breaker().snapshot().windowCalls()).isZero();
        assertThat(breaker().snapshot().state()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    void invalidOutputExhaustsReaskAnd429RespectsDeadline() {
        stub.enqueue(() -> reply(AttemptOutcome.OK, "{}"));
        stub.enqueue(() -> reply(AttemptOutcome.OK, "?"));
        assertThat(gateway.call(request("bad")).errorCode()).isEqualTo("JSON_INVALID");
        configure(2, 200, "5", 10, 1, Duration.ofMillis(900));
        stub.enqueue(
                () ->
                        new ModelClient.Reply(
                                AttemptOutcome.HTTP_429, null, null, Duration.ofSeconds(1)));
        var timed = gateway.call(request("limited"));
        assertThat(timed.errorCode()).isEqualTo("DEADLINE");
        assertThat(timed.attempts()).isOne();
        assertThat(timed.costMicroYuan()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "test-only-private-marker\rwrong"})
    void missingKeyAndUnknownPromptNeverSend(String credential) {
        var unavailable =
                new AiProperties.DeepSeek(
                        config.deepseek().baseUrl(),
                        "deepseek-flash",
                        credential,
                        Duration.ofSeconds(2),
                        false);
        wire(
                new AiProperties(
                        "deepseek",
                        config.pendingStaleAfter(),
                        unavailable,
                        config.pricing(),
                        config.prompts(),
                        config.features()));
        var denied = gateway.call(request("disabled"));
        assertThat(denied.errorCode()).isEqualTo("NO_API_KEY");
        assertThat(adminFeatures().at("/features/0/unavailableReason").asText())
                .isEqualTo("NO_API_KEY");
        assertThat(denied.attempts()).isZero();
        assertThat(
                        jdbc.queryForMap("SELECT * FROM fd_ai_call WHERE call_key=?", "disabled")
                                .values()
                                .toString())
                .doesNotContain("test-only-private-marker");
        assertThatThrownBy(
                        () ->
                                gateway.call(
                                        new LlmRequest(
                                                ANNOUNCEMENT_CHECK,
                                                "unknown",
                                                "P",
                                                "r",
                                                "absent",
                                                Map.of(),
                                                null)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(calls.byKey("unknown")).isNull();
    }

    @Test
    void missingBucketPriceKeepsBudgetReservationAndUnknownCostAcrossAttempts() {
        try (var c = guard.open(meta("unpriced"))) {
            attempt(c, AttemptOutcome.OK, new Usage(1, 2, 13, 4));
            attempt(c, AttemptOutcome.OK, new Usage(1, null, null, null));
            var result = c.finish(OK, null, null);
            assertThat(result.costMicroYuan()).isNull();
        }
        assertThat(calls.byKey("unpriced").costEstimated).isTrue();
        assertThat(calls.byKey("unpriced").cacheWriteTokens).isEqualTo(13);
        assertThat(budgets.balance(ANNOUNCEMENT_CHECK, day).costMicroYuan()).isEqualTo(50002);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void concurrentBudgetStopsAtFive(boolean costCap) throws Exception {
        configure(24, costCap ? 200 : 5, costCap ? "0.25" : "5", 10, 0, Duration.ofSeconds(5));
        for (int i = 0; i < 5; i++) stub.enqueue(() -> reply(AttemptOutcome.OK, valid));
        List<LlmResult> results = simultaneous(20, key -> gateway.call(request(key)));
        assertThat(results.stream().filter(r -> r.status() == OK)).hasSize(5);
        assertThat(
                        results.stream()
                                .filter(
                                        r ->
                                                r.status() == BUDGET_EXCEEDED
                                                        && (costCap ? "DAILY_COST" : "DAILY_CALLS")
                                                                .equals(r.errorCode())))
                .hasSize(15);
        assertThat(budgets.balance(ANNOUNCEMENT_CHECK, day).callsUsed()).isEqualTo(5);
    }

    @Test
    void semaphoreCapsRequestsUnderContention() throws Exception {
        var denied = new CountDownLatch(8);
        var current = new AtomicInteger();
        var peak = new AtomicInteger();
        for (int i = 0; i < 2; i++)
            stub.enqueue(
                    () -> {
                        peak.accumulateAndGet(current.incrementAndGet(), Math::max);
                        await(denied);
                        current.decrementAndGet();
                        return reply(AttemptOutcome.OK, valid);
                    });
        var results =
                simultaneous(
                        10,
                        key -> {
                            var r = gateway.call(request(key));
                            if (r.status() == CONCURRENCY_LIMITED) denied.countDown();
                            return r;
                        });
        assertThat(results.stream().filter(r -> r.status() == OK)).hasSize(2);
        assertThat(peak).hasValue(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fd_ai_call", Integer.class))
                .isEqualTo(10);
    }

    @Test
    void highestInputRateSetsReserveFloorAndWarns(
            org.springframework.boot.test.system.CapturedOutput logs) {
        var rates =
                new SettlementRule.Prices(
                        BigDecimal.ONE, new BigDecimal("3"), new BigDecimal("5"), BigDecimal.TEN);
        wire(
                new AiProperties(
                        "stub",
                        config.pendingStaleAfter(),
                        config.deepseek(),
                        Map.of(config.deepseek().model(), rates),
                        config.prompts(),
                        config.features()));
        try (var call = guard.open(meta("floor"))) {
            var ticket = call.beginAttempt();
            assertThat(ticket.reservedMicroYuan()).isEqualTo(75000);
            call.endAttempt(ticket, AttemptOutcome.OK, null);
            var next = call.beginAttempt(90000);
            assertThat(next.reservedMicroYuan()).isEqualTo(90000);
            assertThat(storedCost(day)).isEqualTo(165000);
            call.endAttempt(next, AttemptOutcome.CONNECT, null);
            assertThat(storedCost(day)).isEqualTo(75000);
            assertThat(call.finish(ERROR, "CONNECT", null).costMicroYuan()).isEqualTo(75000);
        }
        assertThat(logs.getAll()).contains("单次预留额低于");
    }

    @Test
    void adminFiltersAndSummary() throws Exception {
        stub.enqueue(
                () -> new ModelClient.Reply(AttemptOutcome.OK, valid, new Usage(1, 1, 0, 2), null));
        var row = gateway.call(request("query"));
        mvc.perform(bearer(get("/api/admin/ai/features"), userToken()))
                .andExpect(status().isForbidden());
        String admin = adminToken();
        mvc.perform(bearer(get("/api/admin/ai/features"), admin))
                .andExpect(fields("", "features prompts"))
                .andExpect(
                        fields(
                                "/features/0",
                                "feature enabled available provider model maxConcurrency inFlight"
                                        + " breaker today"))
                .andExpect(fields("/features/0/breaker", "state windowCalls failureRate"))
                .andExpect(fields("/features/0/today", "day calls callCap costYuan costCapYuan"))
                .andExpect(fields("/prompts/0", "promptId version sha256"))
                .andExpect(jsonPath("$.features.length()").value(3))
                .andExpect(jsonPath("$.prompts[?(@.promptId == 'announcement-extract')].version")
                        .value(org.hamcrest.Matchers.contains("v2")));
        mvc.perform(
                        bearer(
                                get("/api/admin/ai/calls")
                                        .param("evalRunId", "eval")
                                        .param("refType", "PROBE"),
                                admin))
                .andExpect(fields("", "items total page size"))
                .andExpect(
                        fields(
                                "/items/0",
                                "id callKey feature refType refKey evalRunId model promptId"
                                        + " promptVersion status attempts uncachedInputTokens"
                                        + " cacheReadTokens cacheWriteTokens outputTokens costYuan"
                                        + " costEstimated latencyMs startedAt finishedAt"))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].attempts").value(1))
                .andExpect(jsonPath("$.items[0].outputSummary").doesNotExist());
        mvc.perform(bearer(get("/api/admin/ai/calls/" + row.callId()), admin))
                .andExpect(jsonPath("$.callKey").value("query"))
                .andExpect(jsonPath("$.outputSummary.echo").value("checked"));
        mvc.perform(bearer(get("/api/admin/ai/calls/99999999"), admin))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("AI_CALL_NOT_FOUND"));
        mvc.perform(
                        bearer(
                                get("/api/admin/ai/summary")
                                        .param("from", "2036-12-01T00:00:00+08:00")
                                        .param("to", "2036-12-02T00:00:00+08:00"),
                                admin))
                .andExpect(
                        fields(
                                "",
                                "from to calls byStatus degradedRate latencyMs costYuan tokens"
                                        + " byPromptVersion"))
                .andExpect(fields("/latencyMs", "p50 p95"))
                .andExpect(fields("/tokens", "uncachedInput cacheRead cacheWrite output"))
                .andExpect(
                        fields(
                                "/byPromptVersion/0",
                                "promptId promptVersion calls okRate latencyMs costYuan"))
                .andExpect(jsonPath("$.byStatus.OK").value(1))
                .andExpect(jsonPath("$.latencyMs.p95").value(0))
                .andExpect(jsonPath("$.byPromptVersion[0].okRate").value(1));
        mvc.perform(
                        bearer(
                                get("/api/admin/ai/summary")
                                        .param("from", "2036-12-01T00:00:00Z")
                                        .param("to", "2037-02-01T00:00:00Z"),
                                admin))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

        stub.enqueue(() -> reply(AttemptOutcome.HTTP_402, null));
        var failure = gateway.call(request("unfunded"));
        mvc.perform(bearer(get("/api/admin/ai/calls/" + failure.callId()), admin))
                .andExpect(jsonPath("$.errorCode").value("HTTP_402"))
                .andExpect(jsonPath("$.costYuan").value("0.0000"));
    }

    private org.springframework.test.web.servlet.ResultMatcher fields(
            String pointer, String names) {
        return result -> {
            var node = json.readTree(result.getResponse().getContentAsByteArray()).at(pointer);
            var fields = new HashSet<String>();
            node.fieldNames().forEachRemaining(fields::add);
            assertThat(fields).as("JSON %s", pointer).containsExactlyInAnyOrder(names.split(" "));
        };
    }

    private static List<LlmResult> simultaneous(
            int count, java.util.function.Function<String, LlmResult> run) throws Exception {
        var pool = Executors.newFixedThreadPool(count);
        var start = new CyclicBarrier(count);
        String prefix = "race-" + UUID.randomUUID() + "-";
        try {
            var futures = new ArrayList<Future<LlmResult>>();
            for (int i = 0; i < count; i++) {
                String key = prefix + i;
                futures.add(
                        pool.submit(
                                () -> {
                                    start.await(5, TimeUnit.SECONDS);
                                    return run.apply(key);
                                }));
            }
            var results = new ArrayList<LlmResult>();
            for (var future : futures) results.add(future.get(15, TimeUnit.SECONDS));
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException ex) {
            throw new AssertionError(ex);
        }
    }
}
