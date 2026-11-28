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
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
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

    protected record TestDrop(long id, long skuId, LocalDateTime closesAt) {
    }

    protected record TestUser(long id, String token) {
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

    protected long dbCount(TestDrop drop) {
        return registrationMapper.countByDrop(drop.id());
    }

    protected long awaitDbCount(TestDrop drop, long expected) {
        return Await.until(Duration.ofSeconds(60), "发售 " + drop.id() + " 的登记数达到 " + expected,
                () -> dbCount(drop), c -> c >= expected);
    }

    /** 按 Redis 时钟等到某个业务时间之后（登记窗口用的是 Redis 时钟，不是 JVM 时钟）。 */
    protected void awaitRedisTimePast(LocalDateTime businessTime) {
        long target = gate.toEpochMillis(businessTime);
        Await.until(Duration.ofSeconds(60), "Redis 时间过 " + businessTime, gate::redisTimeMillis, t -> t > target);
    }
}
