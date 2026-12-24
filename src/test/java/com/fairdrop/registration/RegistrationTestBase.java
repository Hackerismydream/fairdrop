package com.fairdrop.registration;

import static org.assertj.core.api.Assertions.assertThat;

import com.fairdrop.auth.LoginUser;
import com.fairdrop.auth.TokenStore;
import com.fairdrop.drop.Drop;
import com.fairdrop.drop.DropMapper;
import com.fairdrop.drop.DropSku;
import com.fairdrop.drop.DropSkuMapper;
import com.fairdrop.drop.DropStatus;
import com.fairdrop.support.Await;
import com.fairdrop.support.IntegrationTestBase;
import com.fairdrop.support.TestCommand;
import com.fairdrop.user.User;
import com.fairdrop.user.UserMapper;
import com.fairdrop.user.UserRole;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.QueueInformation;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.RedisCallback;

/** 登记测试的公共工具：造发售、造已实名用户、走真实 HTTP 调接口、并发发请求。 */
abstract class RegistrationTestBase extends IntegrationTestBase {

    /** 197 开头、顺序递增的手机号，起点随机：上千个用户也不会撞号，也不会撞上别的测试用的 199 号段。 */
    private static final AtomicLong PHONE_SEQ = new AtomicLong(ThreadLocalRandom.current().nextLong(50_000_000));
    private static final ObjectMapper JSON = new ObjectMapper();

    protected static final HttpClient HTTP = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    @LocalServerPort
    protected int port;
    @Autowired
    protected DropMapper dropMapper;
    @Autowired
    protected DropSkuMapper skuMapper;
    @Autowired
    protected UserMapper userMapper;
    @Autowired
    protected TokenStore tokenStore;
    @Autowired
    protected RegistrationMapper registrationMapper;
    @Autowired
    protected RegistrationGate gate;
    @Autowired
    protected Clock clock;
    @Autowired
    protected AmqpAdmin rabbitAdmin;
    @Autowired
    protected SimpleMessageListenerContainer registrationListenerContainer;
    @Autowired
    protected RegistrationProperties properties;

    protected record TestDrop(long id, long skuId, LocalDateTime closesAt) {
    }

    protected record TestUser(long id, String token) {
    }

    /** 一次请求的响应和耗时（从发出到收到完整响应）。 */
    protected record Timed(Response response, long elapsedMs) {
    }

    protected record Response(int status, JsonNode body, String retryAfter, long sentNanos, long receivedNanos) {
        String text(String field) {
            JsonNode n = body.get(field);
            return n == null || n.isNull() ? null : n.asText();
        }

        @Override
        public String toString() {
            return status + " " + body;
        }
    }

    // ---------- 数据准备 ----------

    protected TestDrop createDrop(LocalDateTime opensAt, LocalDateTime closesAt) {
        Drop drop = new Drop();
        drop.setTitle("登记测试发售");
        drop.setSkin("trendy-toy");
        drop.setOpensAt(opensAt);
        drop.setClosesAt(closesAt);
        drop.setDrawAt(closesAt.plusHours(1));
        drop.setPaymentWindowMinutes(30);
        drop.setStatus(DropStatus.PUBLISHED);
        dropMapper.insert(drop);
        DropSku sku = DropSku.of(drop.getId(), "测试款", 100);
        skuMapper.insert(sku);
        return new TestDrop(drop.getId(), sku.getId(), closesAt);
    }

    /** 给发售再加一个款式，返回款式 id。 */
    protected long addSku(TestDrop drop) {
        DropSku sku = DropSku.of(drop.id(), "测试款 B", 100);
        skuMapper.insert(sku);
        return sku.getId();
    }

    /** 登记中：一小时前开放，一小时后截止。 */
    protected TestDrop openDrop() {
        LocalDateTime now = LocalDateTime.now(clock);
        return createDrop(now.minusHours(1), now.plusHours(1));
    }

    /** 已开放，再过 closesIn 截止。 */
    protected TestDrop dropClosingIn(Duration closesIn) {
        LocalDateTime now = LocalDateTime.now(clock);
        return createDrop(now.minusHours(1), now.plus(closesIn));
    }

    // ---------- 按 Redis 进程的启动时刻造发售 ----------
    // 重启豁免（register.lua）看「发售是不是在当前 Redis 进程启动之后才开放」。测试连着的 Redis 已经跑了多久不固定
    // （slow 测试会重启它），所以开放时间都按 Redis 的 TIME 和 uptime 现算，不写死偏移。

    /** 测试连着的这个 Redis 进程已经跑了多少秒（INFO server 的 uptime_in_seconds）。 */
    protected long redisUptimeSeconds() {
        return Long.parseLong(redisInfo("server").getProperty("uptime_in_seconds"));
    }

    protected Properties redisInfo(String section) {
        Properties info = redis.execute((RedisCallback<Properties>) c -> c.serverCommands().info(section));
        if (info == null) {
            throw new IllegalStateException("读不到 Redis INFO " + section);
        }
        return info;
    }

    /**
     * 当前 Redis 进程启动时刻的上界，和 register.lua 的算法一样：(TIME 的秒 − uptime + 1) × 1000。
     * 开放时间不早于它的发售，在开关打开、进程没当过从节点时可以豁免核对模式。
     */
    protected long redisStartedAtUpperMs() {
        long nowSeconds = gate.redisTimeMillis() / 1000;
        return (nowSeconds - redisUptimeSeconds() + 1) * 1000;
    }

    /**
     * 登记中，开放时间早于当前 Redis 进程启动：opens_at = Redis 时间 − uptime − 1 分钟，一小时后截止。
     * 用「把窗口的 runId 改成别的值」模拟切主、重启的测试都用它：这样的发售不管重启豁免开没开，换了进程都进核对模式。
     */
    protected TestDrop openedBeforeRedisStart() {
        long now = gate.redisTimeMillis();
        long opensAt = now - redisUptimeSeconds() * 1000 - Duration.ofMinutes(1).toMillis();
        return createDrop(gate.toBusinessTime(opensAt), gate.toBusinessTime(now).plusHours(1));
    }

    /**
     * 登记中，开放时间晚于当前 Redis 进程启动（不早于启动时刻的上界 + 1 秒），一小时后截止。
     * Redis 刚启动不到 5 秒时先等一等，免得开放时间排不进「启动之后、现在之前」。
     */
    protected TestDrop openedAfterRedisStart() {
        Await.until(Duration.ofSeconds(30), "Redis 进程跑满 5 秒", this::redisUptimeSeconds, u -> u >= 5);
        long now = gate.redisTimeMillis();
        long opensAt = Math.max(redisStartedAtUpperMs() + 1000, now - Duration.ofMinutes(1).toMillis());
        return createDrop(gate.toBusinessTime(opensAt), gate.toBusinessTime(now).plusHours(1));
    }

    /** 已截止：开放时间早于当前 Redis 进程启动，一分钟前截止。 */
    protected TestDrop closedBeforeNow() {
        long now = gate.redisTimeMillis();
        long opensAt = now - redisUptimeSeconds() * 1000 - Duration.ofMinutes(2).toMillis();
        return createDrop(gate.toBusinessTime(opensAt), gate.toBusinessTime(now).minusMinutes(1));
    }

    /** 测试连着的 Redis 是「重启出来、没当过从节点」的主节点（重启豁免的前提），不是的话测试没法判断，直接失败。 */
    protected void assertRedisIsAFreshMaster() {
        Properties repl = redisInfo("replication");
        Properties stats = redisInfo("stats");
        assertThat(repl.getProperty("role")).as("测试连着的 Redis 不是主节点（redis-app 指到哪了？）").isEqualTo("master");
        assertThat(repl.getProperty("master_replid2")).as("测试连着的 Redis 当过从节点：%s", repl)
                .isEqualTo("0".repeat(40));
        assertThat(repl.getProperty("second_repl_offset")).isEqualTo("-1");
        assertThat(stats.getProperty("total_net_repl_input_bytes")).isEqualTo("0");
    }

    /** 409 换款式：提示里是款式名，扩展字段 skuId、skuName 是他登记的那个款式。 */
    protected static void assertLockedTo(Response r, long skuId, String skuName) {
        assertThat(r.status()).as("%s", r).isEqualTo(409);
        assertThat(r.text("code")).isEqualTo("REGISTRATION_SKU_LOCKED");
        assertThat(r.text("detail")).contains("已经选了「" + skuName + "」");
        assertThat(r.body().get("skuId").asLong()).isEqualTo(skuId);
        assertThat(r.text("skuName")).isEqualTo(skuName);
    }

    /** 直接往库里插已实名的用户，并签发 token（比走发码登录快得多，1000 个用户也只要几秒）。 */
    protected List<TestUser> verifiedUsers(int n) {
        List<TestUser> users = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            users.add(newUser(UserRole.USER, true));
        }
        return users;
    }

    protected TestUser verifiedUser() {
        return newUser(UserRole.USER, true);
    }

    protected TestUser unverifiedUser() {
        return newUser(UserRole.USER, false);
    }

    protected TestUser admin() {
        return newUser(UserRole.ADMIN, false);
    }

    private TestUser newUser(UserRole role, boolean verified) {
        User user = new User();
        user.setPhone("197" + String.format("%08d", PHONE_SEQ.getAndIncrement()));
        user.setNickname("登记测试");
        user.setRole(role);
        if (verified) {
            byte[] hash = new byte[32];
            ThreadLocalRandom.current().nextBytes(hash);
            user.setRealNameHash(HexFormat.of().formatHex(hash));
            user.setRealNameVerifiedAt(LocalDateTime.now(clock));
        }
        userMapper.insert(user);
        String token = tokenStore.issue(new LoginUser(user.getId(), user.getNickname(), role));
        return new TestUser(user.getId(), token);
    }

    // ---------- 调接口 ----------

    protected Response register(TestUser user, TestDrop drop) {
        return register(user.token(), drop.id(), drop.skuId());
    }

    protected Response register(TestUser user, TestDrop drop, long skuId) {
        return register(user.token(), drop.id(), skuId);
    }

    protected Response register(String token, long dropId, long skuId) {
        return registerWithBody(token, dropId, "{\"skuId\":" + skuId + "}");
    }

    /** 请求体原样发出去，测格式不对的请求体用。 */
    protected Response registerWithBody(String token, long dropId, String json) {
        return send(registrationRequest(token, dropId, json).build());
    }

    private HttpRequest.Builder registrationRequest(String token, long dropId, String json) {
        return request("/api/drops/" + dropId + "/registrations", token)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json));
    }

    protected record RetryTrace(long userId, List<Response> attempts) {
        Response last() {
            return attempts.get(attempts.size() - 1);
        }
    }

    protected void assertPublishedWithinCooldown(List<RetryTrace> traces, long published) {
        long first = traces.stream().mapToLong(t -> t.attempts().get(0).sentNanos()).min().orElseThrow();
        long last = traces.stream().mapToLong(t -> t.last().receivedNanos()).max().orElseThrow();
        Duration span = Duration.ofNanos(last - first);
        long windows = 1 + span.dividedBy(properties.confirmTimeout());
        System.out.printf("同人并发：请求跨度 %dms，冷却窗口上限 %d，发布 %d 条%n", span.toMillis(), windows, published);
        assertThat(published).as("请求跨度 %s，冷却期 %s", span, properties.confirmTimeout()).isBetween(1L, windows);
    }

    /** 只给首次 503 的提交启动补登；202 可能是脚本写了去重位却还没发消息。 */
    protected RetryTrace retryRegistration(TestUser user, TestDrop drop, Consumer<Response> observe) {
        var submission = registrationRequest(user.token(), drop.id(), "{\"skuId\":" + drop.skuId() + "}");
        List<Response> attempts = new ArrayList<>();
        Response response = send(submission.build());
        long deadline = response.receivedNanos() + Duration.ofSeconds(15).toNanos();
        attempts.add(response);
        observe.accept(response);
        if (response.status() != 503) {
            return new RetryTrace(user.id(), attempts);
        }
        while (response.status() == 503 || response.status() == 202) {
            long waitMs = properties.confirmTimeout().toMillis() + 500;
            if (response.status() == 503) {
                if ("ASYNC_TIMEOUT".equals(response.text("code"))) {
                    break;
                }
                assertThat(response.retryAfter()).as("%s", response).isEqualTo("1");
                waitMs = TimeUnit.SECONDS.toMillis(Long.parseLong(response.retryAfter()));
            }
            if (deadline - System.nanoTime() <= TimeUnit.MILLISECONDS.toNanos(waitMs)) {
                break;
            }
            sleep(waitMs);
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                break;
            }
            response = send(submission.timeout(Duration.ofNanos(remaining)).build());
            attempts.add(response);
            observe.accept(response);
        }
        return new RetryTrace(user.id(), attempts);
    }

    protected List<RetryTrace> submitConcurrently(List<TestUser> users, TestDrop drop, int concurrency) throws Exception {
        List<Callable<RetryTrace>> tasks = users.stream().<Callable<RetryTrace>>map(user ->
                () -> retryRegistration(user, drop, ignored -> {})).toList();
        List<RetryTrace> traces = concurrently(concurrency, tasks);
        Map<Integer, Long> first = traces.stream().collect(Collectors.groupingBy(
                trace -> trace.attempts().get(0).status(), Collectors.counting()));
        long rounds = traces.stream().mapToInt(trace -> trace.attempts().size() - 1).max().orElse(0);
        long retriedUsers = traces.stream().filter(trace -> trace.attempts().size() > 1)
                .map(RetryTrace::userId).distinct().count();
        long final503 = traces.stream().filter(trace -> trace.last().status() == 503).count();
        System.out.printf("%s %d 请求，首次 200=%d 202=%d 503=%d，重试 %d 轮、%d 人，最终 503=%d%n",
                properties.ackMode(), users.size(), first.getOrDefault(200, 0L), first.getOrDefault(202, 0L),
                first.getOrDefault(503, 0L), rounds, retriedUsers, final503);
        assertThat(traces.stream().flatMap(trace -> trace.attempts().stream()))
                .noneMatch(r -> r.status() == 500 || "ASYNC_TIMEOUT".equals(r.text("code")));
        return traces;
    }

    protected void assertDistinctRegistrations(TestDrop drop, List<RetryTrace> traces) {
        var rows = registrationMapper.findAllByDrop(drop.id()).stream()
                .collect(Collectors.toMap(Registration::getUserId, row -> row));
        assertThat(rows).hasSize(traces.size());
        for (RetryTrace trace : traces) {
            Response last = trace.last();
            assertThat(last.status()).as("userId=%d %s", trace.userId(), trace.attempts()).isEqualTo(200);
            if (trace.attempts().size() == 1) {
                assertThat(last.text("status")).isEqualTo("REGISTERED");
            } else {
                assertThat(last.text("status")).isIn("REGISTERED", "ALREADY_REGISTERED");
            }
            Registration row = rows.get(trace.userId());
            assertThat(row).as("userId=%d", trace.userId()).isNotNull();
            assertThat(row.getAcceptedAt()).isEqualTo(LocalDateTime.parse(last.text("acceptedAt")));
            assertThat(row.getSkuId()).isEqualTo(drop.skuId());
        }
    }

    protected void assertFirstBusyRate(List<RetryTrace> traces) {
        long first503 = traces.stream().filter(trace -> trace.attempts().get(0).status() == 503).count();
        assertThat(first503 * 100).as("首次 503 %d/%d，超过 5%% 请检查 Redis 是否频繁超时", first503, traces.size())
                .isLessThanOrEqualTo(5L * traces.size());
    }

    protected Response myRegistration(TestUser user, TestDrop drop) {
        return send(request("/api/drops/" + drop.id() + "/registrations/me", user.token()).GET().build());
    }

    protected Response readiness(String token, long dropId) {
        return send(request("/api/admin/drops/" + dropId + "/draw-readiness", token).GET().build());
    }

    private HttpRequest.Builder request(String path, String token) {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(30));
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        return b;
    }

    private static Response send(HttpRequest request) {
        long sent = System.nanoTime();
        try {
            HttpResponse<String> resp = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
            long received = System.nanoTime();
            String body = resp.body();
            return new Response(resp.statusCode(), body == null || body.isEmpty()
                    ? JSON.createObjectNode() : JSON.readTree(body), resp.headers().firstValue("Retry-After").orElse(null),
                    sent, received);
        } catch (HttpTimeoutException e) {
            // 没收到 HTTP 响应；特别是耗尽补登预算时，不能用上一轮的状态冒充这一轮。
            return new Response(-1, JSON.createObjectNode().put("detail", "客户端等待响应超时"), null, sent, System.nanoTime());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    // ---------- 并发和等待 ----------

    /** 用 threads 个线程同时跑这批任务：所有线程就位后一起放行，返回结果的顺序和任务顺序一致。 */
    protected static <T> List<T> concurrently(int threads, List<Callable<T>> tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(Math.min(threads, tasks.size()));
        CountDownLatch go = new CountDownLatch(1);
        try {
            List<Future<T>> futures = new ArrayList<>(tasks.size());
            for (Callable<T> task : tasks) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    return task.call();
                }));
            }
            assertThat(ready.await(30, TimeUnit.SECONDS))
                    .as("同时起跑前，仍有 %d 个任务未就位", ready.getCount()).isTrue();
            go.countDown();
            List<T> results = new ArrayList<>(tasks.size());
            for (Future<T> f : futures) {
                results.add(f.get(120, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    protected static Timed timed(Supplier<Response> call) {
        long start = System.nanoTime();
        Response r = call.get();
        return new Timed(r, (System.nanoTime() - start) / 1_000_000);
    }

    /** 按「HTTP 状态 业务状态」分组计数，断言失败时打印出来看分布。 */
    protected static Map<String, Long> countByStatus(List<Response> responses) {
        return responses.stream().collect(Collectors.groupingBy(
                r -> r.status() + " " + r.text("status"), Collectors.counting()));
    }

    protected long dbCount(TestDrop drop) {
        return registrationMapper.countByDrop(drop.id());
    }

    protected long awaitDbCount(TestDrop drop, long expected) {
        return Await.until(Duration.ofSeconds(60), "发售 " + drop.id() + " 的登记数达到 " + expected,
                () -> dbCount(drop), c -> c >= expected);
    }

    /** 等这个人的登记落库，返回库里的那一行。 */
    protected Registration awaitRow(TestDrop drop, TestUser user) {
        return Await.until(Duration.ofSeconds(60), "用户 " + user.id() + " 在发售 " + drop.id() + " 的登记落库",
                () -> registrationMapper.findOne(drop.id(), user.id()), r -> r != null);
    }

    /** 按 Redis 时钟等到某个业务时间之后（登记窗口用的是 Redis 时钟，不是 JVM 时钟）。 */
    protected void awaitRedisTimePast(LocalDateTime businessTime) {
        long target = gate.toEpochMillis(businessTime);
        Await.until(Duration.ofSeconds(60), "Redis 时间过 " + businessTime, gate::redisTimeMillis, t -> t > target);
    }

    // ---------- 队列和消费者 ----------

    protected long mainQueueConsumers() {
        QueueInformation info = rabbitAdmin.getQueueInfo(properties.rabbit().queue());
        return info == null ? -1 : info.getConsumerCount();
    }

    /** 队列里待投递的消息数。走 AMQP 被动声明，是实时值，不像管理 API 的统计有几秒延迟。 */
    protected long liveReady(String queue) {
        QueueInformation info = rabbitAdmin.getQueueInfo(queue);
        return info == null ? -1 : info.getMessageCount();
    }

    protected long mainQueueReady() {
        return liveReady(properties.rabbit().queue());
    }

    /** 主队列里没有待投递的消息，并且再等一个凑批上限：最后一批也写完了。 */
    protected void awaitMainQueueEmpty() {
        Await.until(Duration.ofSeconds(60), "主队列排空", this::mainQueueReady, n -> n == 0);
        sleep(properties.consumer().batchMaxWait().toMillis() + 500);
    }

    /** 停掉登记消费者，等 broker 那边确认主队列已经没有消费者：之后发的消息只进不出。 */
    protected void stopConsumer() {
        registrationListenerContainer.stop();
        Await.until(Duration.ofSeconds(30), "主队列没有消费者", this::mainQueueConsumers, n -> n == 0);
    }

    protected void startConsumer() {
        registrationListenerContainer.start();
    }

    // ---------- 模拟 Redis 切主 ----------

    /** 旧主的 run_id：40 位十六进制，和真实的格式一样，但不会是测试用的这个 Redis。 */
    protected static final String OLD_MASTER_RUN_ID = "0123456789abcdef0123456789abcdef01234567";

    /**
     * 不真的切主，直接把新主上会少掉的东西删掉：这个人的去重位、首次受理记录、重发冷却。登记窗口是开放前复制过来的，
     * 记着旧主的进程身份，而执行脚本的是新主。
     */
    protected void loseOnFailover(TestDrop drop, TestUser user) {
        redis.opsForValue().setBit(RegistrationKeys.bitmap(drop.id()), user.id(), false);
        redis.opsForHash().delete(RegistrationKeys.firstAccept(drop.id()), Long.toString(user.id()));
        redis.delete(RegistrationKeys.resendCooldown(drop.id(), user.id()));
        markWindowFromAnotherRedis(drop);
    }

    /** 登记窗口现在记的进程身份（runId）。 */
    protected Object windowRunId(TestDrop drop) {
        return redis.opsForHash().get(RegistrationKeys.window(drop.id()), "runId");
    }

    /** 登记窗口记的进程身份改成旧主：下一次登记脚本是在「另一个进程」上执行的。 */
    protected void markWindowFromAnotherRedis(TestDrop drop) {
        redis.opsForHash().put(RegistrationKeys.window(drop.id()), "runId", OLD_MASTER_RUN_ID);
    }

    /** 等过一个重发冷却期（和 confirm-timeout 一样长）：冷却期内同一个人再提交，库里没行也不会再发消息。 */
    protected void sleepPastResendCooldown() {
        sleep(properties.confirmTimeout().toMillis() + 200);
    }

    protected static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    protected static final String MASTER = "redis-master";
    protected static final String REPLICA = "redis-replica";

    protected String runIdOrNull() {
        try {
            return gate.currentRunId();
        } catch (RuntimeException e) {
            return null;
        }
    }

    protected static String runIdOf(String container) {
        return docker("exec", container, "redis-cli", "INFO", "server").lines()
                .filter(l -> l.startsWith("run_id:")).map(l -> l.substring("run_id:".length()).trim())
                .findFirst().orElseThrow();
    }

    protected static void awaitReplicaLinked() {
        Await.until(Duration.ofSeconds(90), "从节点在复制主节点",
                remaining -> docker(remaining, "exec", REPLICA, "redis-cli", "INFO", "replication"),
                info -> info.contains("role:slave") && info.contains("master_link_status:up"));
    }

    protected static String docker(String operation, String node, String... args) {
        return docker(Duration.ofSeconds(90), operation, node, args);
    }

    protected static String docker(Duration budget, String operation, String node, String... args) {
        List<String> cmd = new ArrayList<>(List.of("docker", operation, com.fairdrop.support.DisposableTestInstance.container(node)));
        cmd.addAll(List.of(args));
        return TestCommand.run("docker " + operation + " " + node, cmd, budget);
    }
}
