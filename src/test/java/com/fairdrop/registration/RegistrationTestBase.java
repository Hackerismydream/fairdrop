package com.fairdrop.registration;

import com.fairdrop.auth.LoginUser;
import com.fairdrop.auth.TokenStore;
import com.fairdrop.drop.Drop;
import com.fairdrop.drop.DropMapper;
import com.fairdrop.drop.DropSku;
import com.fairdrop.drop.DropSkuMapper;
import com.fairdrop.drop.DropStatus;
import com.fairdrop.support.Await;
import com.fairdrop.support.IntegrationTestBase;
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
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.QueueInformation;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;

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

    protected record Response(int status, JsonNode body) {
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
        HttpRequest.Builder b = request("/api/drops/" + dropId + "/registrations", token)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"skuId\":" + skuId + "}"));
        return send(b.build());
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
        try {
            HttpResponse<String> resp = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
            String body = resp.body();
            return new Response(resp.statusCode(), body == null || body.isEmpty()
                    ? JSON.createObjectNode() : JSON.readTree(body));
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
            ready.await(30, TimeUnit.SECONDS);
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
}
