// FairDrop 压测客户端：只用 JDK，Java 17 语法，不用编译，直接 java --source 17 bench/LoadGen.java ... 运行。
//
// 一次 run 做的事：
//   1. 用管理员 token 调 POST /api/admin/bench/drops 建一场新发售（只在 bench profile 下有这个接口）；
//   2. 主轮：N 个用户各登记一次，C 个线程闭环并发（一个请求回来才发下一个），不重试。QPS、延迟只按主轮算；
//   3. 补登轮（可选）：主轮里没拿到 200 的人，等过重发冷却后再提交，最多 R 轮，模拟用户看到「处理中」后再点一次；
//   4. 调 POST /api/admin/bench/drops/{id}/close 截止（Redis 现在 + 1 秒；SYNC_DB 是应用时钟），然后每 250ms 查一次开抽前检查，直到 ready；
//   5. 用 docker exec 直接查 MySQL，把「收到 200 的用户」和库里的名单对账；
//   6. 切主演练（--failover-at-s）：主轮开始后第 X 秒隔离并 kill 掉 Redis 主节点，把从节点提升为主，代理切过去。
//   7. 丢位后换款式（--sku-switch，只和 --failover-at-s 一起用）：代理切到新主之后马上，把「旧主上有去重位、新主上没有」
//      的人找出来（两边的 BitMap 逐位对比），让他们提交另一个款式（发售的第二个款式），和主轮同时跑。
//      对账时多查一列 sku_id：凡是收到 200 的响应，回显的款式和库里最终的款式不一样，就记一个人。
// 输出都在 --out 目录：summary.json（汇总）、requests.csv（每个请求一行）、timeline.csv（每秒）、
// monitor.csv（主轮期间每秒的积压）、readiness.csv（截止后的轮询），演练还有 lag.csv、failover.json、lost-users.csv，
// 以及 sku-mismatch.csv（回了 200、款式和库里不一样的响应）。

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.lang.management.ManagementFactory;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class LoadGen {

    static final Pattern STATUS = Pattern.compile("\"status\":\"([A-Z_]+)\"");
    static final Pattern CODE = Pattern.compile("\"code\":\"([A-Z_]+)\"");
    static final Pattern ACCEPTED_AT = Pattern.compile("\"acceptedAt\":\"([^\"]+)\"");
    static final Pattern SKU_ID = Pattern.compile("\"skuId\":(\\d+)");
    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    static HttpClient http;
    static String base;
    static String adminToken;

    public static void main(String[] argv) throws Exception {
        Args a = Args.parse(argv);
        base = a.get("base", "http://127.0.0.1:8080");
        http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(5))
                .build();
        if (a.has("fcfs")) {
            new FcfsRun(a).execute();
            return;
        }
        adminToken = Files.readString(Path.of(a.get("admin-token", "bench/out/admin.token"))).trim();
        new Run(a).execute();
    }

    // ------------------------------------------------------------------------------------------------ 一次压测

    /** 故障演练的主轮。父进程掌握 JVM 句柄，客户端在服务退出期间继续记录和重试。 */
    static final class FcfsRun {
        final long drop, sku;
        final Path tokens, out;
        final int concurrency;

        FcfsRun(Args args) {
            drop = Long.parseLong(args.req("drop"));
            sku = Long.parseLong(args.req("sku"));
            tokens = Path.of(args.req("tokens"));
            out = Path.of(args.req("out"));
            concurrency = args.getInt("concurrency", 200);
        }

        record Response(int status, Map<String, Object> data, long retryMs) {}

        Response request(String path, String token, String body) throws InterruptedException {
            var request = HttpRequest.newBuilder(URI.create(base + path))
                    .timeout(Duration.ofSeconds(12)).header("Authorization", "Bearer " + token);
            if (body != null) request.header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body));
            try {
                var response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
                var data = response.body().stripLeading().startsWith("{") ? Json.obj(response.body()) : Map.<String,Object>of();
                return new Response(response.statusCode(), data,
                        response.headers().firstValueAsLong("Retry-After").orElse(1) * 1000);
            } catch (IOException disconnected) {
                return new Response(0, Map.of(), 1000);
            }
        }

        record Observation(boolean found, int status, int attempts, long startMs, long endMs) {
            String csv() {
                return found + "," + endMs + "," + status + "," + attempts + "," + startMs;
            }
        }

        List<String> orderNumbers(Object rows) {
            return Json.list(rows).stream().map(Json::obj).map(row -> (String) row.get("orderNo"))
                    .filter(java.util.Objects::nonNull).toList();
        }

        Observation observe(long user, String token, String orderNo, long purchasedMs, PrintWriter reads)
                throws InterruptedException {
            long deadline = purchasedMs + 30_000;
            int attempts = 0;
            boolean followup = false;
            Observation last;
            do {
                long start = System.currentTimeMillis();
                var response = request("/api/orders/me?dropId=" + drop, token, null);
                long end = System.currentTimeMillis();
                var pending = orderNumbers(response.data().get("pending"));
                var items = orderNumbers(Json.obj(response.data().get("page")).get("items"));
                boolean found = response.status() == 200 && (pending.contains(orderNo) || items.contains(orderNo));
                ++attempts;
                synchronized (reads) {
                    reads.println(user + "," + orderNo + "," + attempts + "," + (followup ? "FOLLOWUP" : "REQUIRED")
                            + "," + start + "," + end + "," + response.status() + "," + String.join("|", pending)
                            + "," + String.join("|", items));
                }
                last = new Observation(!followup && found && end <= deadline, response.status(), attempts, start, end);
                if (found || end >= deadline) return last;
                if (response.status() == 200) {
                    // 首次可读的响应缺单已构成失败；后续样本仅用于确定何时变为可见。
                    followup = true;
                } else if (response.status() != 0 && response.status() != 503) {
                    return last;
                }
                long delay = Math.max(1, response.retryMs());
                if (end + delay >= deadline) return last;
                Thread.sleep(delay);
            } while (System.currentTimeMillis() < deadline);
            return last;
        }

        void buy(long user, String token, PrintWriter csv, PrintWriter reads) throws InterruptedException {
            long firstFailure = 0;
            while (true) {
                long start = System.currentTimeMillis();
                var response = request("/api/drops/" + drop + "/fcfs/purchases", token, "{\"skuId\":" + sku + "}");
                long end = System.currentTimeMillis();
                var data = response.data();
                String no = (String) data.getOrDefault("orderNo", "");
                String result = (String) data.getOrDefault("result", data.getOrDefault("code", ""));
                if ((response.status() == 200 || response.status() == 202) && no.isEmpty())
                    throw new IllegalStateException("抢购成功响应缺少单号");
                String observation = response.status() == 200 ? observe(user, token, no, end, reads).csv() : ",,,,";
                synchronized (csv) {
                    csv.println(user + "," + start + "," + end + "," + response.status() + "," + result + "," + no + "," + observation);
                }
                if (response.status() != 0 && response.status() != 503) return;
                if (response.status() == 0 && user % 10 == 3) return;
                if (firstFailure == 0) firstFailure = start;
                if (System.currentTimeMillis() + response.retryMs() > firstFailure + 30_000) return;
                Thread.sleep(response.retryMs());
            }
        }

        void execute() throws Exception {
            var executor = java.util.concurrent.Executors.newFixedThreadPool(concurrency);
            try (var csv = new PrintWriter(Files.newBufferedWriter(out.resolve("requests.csv")));
                 var reads = new PrintWriter(Files.newBufferedWriter(out.resolve("reads.csv")))) {
                reads.println("user,requestedOrderNo,attempt,phase,startMs,endMs,status,pendingOrderNos,pageOrderNos");
                csv.println("user,startMs,endMs,status,result,orderNo,visible,observedMs,queryStatus,queryAttempts,queryStartMs");
                var jobs = new ArrayList<java.util.concurrent.Future<Void>>();
                try (var lines = Files.lines(tokens)) {
                    lines.skip(1).forEach(line -> {
                        var cols = line.split(",", 2);
                        jobs.add(executor.submit(() -> {
                            buy(Long.parseLong(cols[0]), cols[1], csv, reads);
                            return null;
                        }));
                    });
                }
                for (var job : jobs) job.get();
                if (csv.checkError() || reads.checkError()) throw new IOException("购买或本人读回记录未写入");
            } finally {
                executor.shutdownNow();
            }
        }
    }

    static final class Run {
        final Args a;
        final Path out;
        final int concurrency;
        final long[] userIds;
        final String[] tokens;
        final int retryRounds;
        final long retryWaitMs;
        final Integer failoverAtS;
        final int redisDb;
        final boolean skuSwitch;
        final int switchConcurrency;
        long dropId;
        long skuId;
        /** 发售的第二个款式：丢位后换款式那一轮用它。 */
        long otherSkuId;

        long mainStartNs;
        long mainStartEpochMs;
        final AtomicInteger completed = new AtomicInteger();
        final AtomicInteger ok200 = new AtomicInteger();
        final AtomicLong lastResponseEpochMs = new AtomicLong();
        final AtomicBoolean mainRunning = new AtomicBoolean();
        final Map<String, Object> summary = new LinkedHashMap<>();

        Run(Args a) throws IOException {
            this.a = a;
            this.out = Path.of(a.req("out"));
            Files.createDirectories(out);
            this.concurrency = a.getInt("concurrency", 200);
            this.retryRounds = a.getInt("retry-rounds", 3);
            this.retryWaitMs = a.getLong("retry-wait-ms", 3500);
            this.failoverAtS = a.has("failover-at-s") ? a.getInt("failover-at-s", 0) : null;
            this.redisDb = a.getInt("redis-db", 2);
            this.skuSwitch = a.has("sku-switch");
            this.switchConcurrency = a.getInt("sku-switch-concurrency", 50);
            if (skuSwitch && failoverAtS == null) {
                throw new IllegalArgumentException("--sku-switch 要和 --failover-at-s 一起用");
            }
            List<String> lines = Files.readAllLines(Path.of(a.get("tokens", "bench/out/tokens.csv")));
            int n = Math.min(a.getInt("users", Integer.MAX_VALUE), lines.size() - 1);
            userIds = new long[n];
            tokens = new String[n];
            for (int i = 0; i < n; i++) {
                String[] p = lines.get(i + 1).split(",", 2);
                userIds[i] = Long.parseLong(p[0]);
                tokens[i] = p[1];
            }
        }

        void execute() throws Exception {
            summary.put("label", a.get("label", out.getFileName().toString()));
            summary.put("startedAt", LocalDateTime.now(ZONE).toString());
            summary.put("users", userIds.length);
            summary.put("concurrency", concurrency);

            Map<String, Object> drop = a.has("drop-id")
                    ? Map.of("dropId", a.getLong("drop-id", 0), "skuIds", List.of(a.getLong("sku-id", 0)))
                    : Json.obj(adminPost("/api/admin/bench/drops?title="
                            + URLEncoder.encode(String.valueOf(summary.get("label")), StandardCharsets.UTF_8)));
            dropId = Json.num(drop.get("dropId"));
            List<?> skuIds = (List<?>) drop.get("skuIds");
            skuId = Json.num(skuIds.get(0));
            otherSkuId = skuIds.size() > 1 ? Json.num(skuIds.get(1)) : -1;
            if (skuSwitch && otherSkuId < 0) {
                throw new IllegalStateException("--sku-switch 要求发售至少有两个款式");
            }
            summary.put("dropId", dropId);
            summary.put("skuId", skuId);
            if (skuSwitch) {
                summary.put("otherSkuId", otherSkuId);
            }
            Map<String, Object> before = Json.obj(adminGet("/api/admin/drops/" + dropId + "/draw-readiness"));
            summary.put("ackMode", before.get("ackMode"));
            log("发售 %d 已建好，模式 %s，%d 个用户，并发 %d", dropId, before.get("ackMode"), userIds.length, concurrency);

            Drill drill = failoverAtS == null ? null : new Drill(this);
            if (drill != null) {
                // 发售是刚建的，窗口 key 要先复制到从节点：否则切主后新主上没有窗口，测的就不是同一件事了
                drill.awaitOnReplica("reg:{" + dropId + "}:window", 15_000);
            }
            Thread monitor = new Thread(this::monitor, "monitor");
            CpuSampler cpu = new CpuSampler(a.has("app-pid") ? a.getLong("app-pid", 0) : 0);

            // ---------------- 主轮
            int[] all = new int[userIds.length];
            for (int i = 0; i < all.length; i++) {
                all[i] = i;
            }
            Process cost = null;
            if (a.has("db-cost")) {
                cost = new ProcessBuilder("python3", "-BI", "bench/db-cost.py", out.toString(),
                        Long.toString(dropId), Integer.toString(userIds.length))
                        .redirectError(ProcessBuilder.Redirect.INHERIT).start();
                if (!"ready".equals(cost.inputReader().readLine())) {
                    throw new IllegalStateException("MySQL 成本采样启动失败");
                }
            }
            mainStartNs = System.nanoTime();
            mainStartEpochMs = System.currentTimeMillis();
            mainRunning.set(true);
            monitor.start();
            cpu.start();
            if (drill != null) {
                drill.start();
            }
            Attempt[] main = pass(all, 0);
            long mainEndNs = System.nanoTime();
            mainRunning.set(false);
            cpu.stop();
            monitor.interrupt();
            monitor.join();
            if (drill != null) {
                drill.join();
            }
            double seconds = (mainEndNs - mainStartNs) / 1e9;
            summary.put("main", passSummary(main, seconds));
            summary.put("mainDurationMs", (mainEndNs - mainStartNs) / 1e6);
            summary.put("cpu", cpu.result(seconds));
            log("主轮完成：%.1f 秒，%s", seconds, summary.get("main"));
            writeTimeline(main);

            // ---------------- 补登轮：没拿到 200 的人再提交（只看主轮的结果，丢位后换款式那一轮不补）
            List<Attempt> history = new ArrayList<>(Arrays.asList(main));
            if (drill != null && drill.switchAttempts != null) {
                history.addAll(Arrays.asList(drill.switchAttempts));
            }
            Attempt[] latest = main.clone();
            List<Map<String, Object>> rounds = new ArrayList<>();
            for (int r = 1; r <= retryRounds; r++) {
                List<Integer> again = new ArrayList<>();
                for (int i = 0; i < latest.length; i++) {
                    if (latest[i].http != 200) {
                        again.add(i);
                    }
                }
                if (again.isEmpty()) {
                    break;
                }
                log("补登第 %d 轮：%d 人，先等 %dms（过重发冷却）", r, again.size(), retryWaitMs);
                Thread.sleep(retryWaitMs);
                int[] idx = again.stream().mapToInt(Integer::intValue).toArray();
                long s = System.nanoTime();
                Attempt[] res = pass(idx, r);
                Map<String, Object> rs = passSummary(res, (System.nanoTime() - s) / 1e9);
                rs.put("round", r);
                rounds.add(rs);
                for (Attempt at : res) {
                    latest[at.idx] = at;
                    history.add(at);
                }
                log("补登第 %d 轮完成：%s", r, rs);
            }
            summary.put("retryRounds", rounds);
            summary.put("still503AfterRetries", Arrays.stream(latest).filter(at -> at.http == 503).count());
            summary.put("asyncTimeouts", history.stream().filter(at -> !at.switchPass && at.http == 503
                    && "ASYNC_TIMEOUT".equals(at.code)).count());

            // ---------------- 截止，等开抽前检查 ready
            Map<String, Object> closed = Json.obj(adminPost("/api/admin/bench/drops/" + dropId + "/close"));
            long closeLocalMs = System.currentTimeMillis();
            long closesAtMs = Json.num(closed.get("closesAtMs"));
            summary.put("closesAt", closed.get("closesAt"));
            summary.put("closeCalledAfterLastResponseMs", closeLocalMs - lastResponseEpochMs.get());
            log("已截止：closesAt=%s", closed.get("closesAt"));
            summary.put("afterClose", waitReady(closesAtMs, a.getInt("readiness-timeout-s", 300)));
            writeRequests(history);

            // ---------------- 对账
            summary.put("reconcile", reconcile(history, drill));
            if (drill != null) {
                summary.put("failover", drill.report);
            }
            summary.put("finishedAt", LocalDateTime.now(ZONE).toString());
            writeJsonAtomically(out.resolve("summary.json"), summary);
            if (cost != null) {
                cost.getOutputStream().close();
                if (cost.waitFor() != 0) {
                    throw new IllegalStateException("MySQL 成本采样未完成");
                }
            }
            log("结果写到 %s", out.toAbsolutePath());
            System.out.println(Json.write(summary, 0));
        }

        /** 闭环并发跑一轮：concurrency 个线程从同一个计数器领下一个用户。 */
        Attempt[] pass(int[] idx, int round) throws InterruptedException {
            return pass(idx, round, skuId, concurrency, false);
        }

        Attempt[] pass(int[] idx, int round, long sku, int threads, boolean switchPass) throws InterruptedException {
            Attempt[] res = new Attempt[idx.length];
            AtomicInteger next = new AtomicInteger();
            Thread[] workers = new Thread[Math.min(threads, idx.length)];
            for (int w = 0; w < workers.length; w++) {
                workers[w] = new Thread(() -> {
                    int k;
                    while ((k = next.getAndIncrement()) < idx.length) {
                        res[k] = register(idx[k], round, sku, switchPass);
                    }
                }, (switchPass ? "switch-" : "worker-") + w);
                workers[w].start();
            }
            for (Thread t : workers) {
                t.join();
            }
            return res;
        }

        Attempt register(int i, int round, long sku, boolean switchPass) {
            Attempt at = new Attempt();
            at.idx = i;
            at.userId = userIds[i];
            at.round = round;
            at.requestedSku = sku;
            at.switchPass = switchPass;
            HttpRequest req = HttpRequest.newBuilder(URI.create(base + "/api/drops/" + dropId + "/registrations"))
                    .timeout(Duration.ofSeconds(30))
                    .header("Authorization", "Bearer " + tokens[i])
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"skuId\":" + sku + "}"))
                    .build();
            at.startNs = System.nanoTime();
            try {
                HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
                at.endNs = System.nanoTime();
                at.http = resp.statusCode();
                String body = resp.body();
                at.status = group(STATUS, body);
                at.code = group(CODE, body);
                at.acceptedAt = group(ACCEPTED_AT, body);
                String told = group(SKU_ID, body);
                at.toldSku = told == null ? null : Long.parseLong(told);
            } catch (IOException e) {
                at.endNs = System.nanoTime();
                at.http = -1;
                at.error = e.getClass().getSimpleName();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                at.endNs = System.nanoTime();
                at.http = -1;
                at.error = "Interrupted";
            }
            if (!switchPass) {
                // 换款式那一轮是同一批人的第二次提交，不算进主轮的进度和「已回 200」
                completed.incrementAndGet();
                if (at.http == 200) {
                    ok200.incrementAndGet();
                }
            }
            lastResponseEpochMs.accumulateAndGet(System.currentTimeMillis(), Math::max);
            return at;
        }

        /** 主轮期间每秒查一次开抽前检查，记下库里行数和队列积压，看消费端跟不跟得上。 */
        void monitor() {
            try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(out.resolve("monitor.csv")))) {
                w.println("tMs,completed,ok200,dbRegistrations,mainReady,mainUnacked,streamLength,streamPending,"
                        + "streamUndelivered,error");
                while (mainRunning.get() && !Thread.currentThread().isInterrupted()) {
                    long t = (System.nanoTime() - mainStartNs) / 1_000_000;
                    int c = completed.get();
                    int ok = ok200.get();
                    try {
                        Readiness r = new Readiness(Json.obj(adminGet("/api/admin/drops/" + dropId
                                + "/draw-readiness")));
                        w.printf("%d,%d,%d,%d,%d,%d,%d,%d,%d,%n", t, c, ok, r.db, r.mainReady, r.mainUnacked,
                                r.streamLength, r.streamPending, r.streamUndelivered);
                    } catch (Exception e) {
                        w.printf("%d,%d,%d,,,,,,,%s%n", t, c, ok, e.getClass().getSimpleName());
                    }
                    w.flush();
                    sleepUntil(mainStartNs + (t / 1000 + 1) * 1_000_000_000L);
                }
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        }

        Map<String, Object> waitReady(long closesAtMs, int timeoutS) throws Exception {
            List<Readiness> polls = new ArrayList<>();
            long localStart = System.currentTimeMillis();
            try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(out.resolve("readiness.csv")))) {
                w.println("localSinceCloseCallMs,redisSinceClosesAtMs,ready,dbRegistrations,redisBitcount,mainReady,"
                        + "mainUnacked,dlqReady,dlqUnacked,streamLength,streamPending,streamUndelivered,streamDead,"
                        + "reasons");
                while (true) {
                    Readiness r;
                    try {
                        r = new Readiness(Json.obj(adminGet("/api/admin/drops/" + dropId + "/draw-readiness")));
                    } catch (Exception e) {
                        log("开抽前检查调用失败：%s", e);
                        if (System.currentTimeMillis() - localStart > timeoutS * 1000L) {
                            throw new IllegalStateException("开抽前检查一直调不通", e);
                        }
                        Thread.sleep(250);
                        continue;
                    }
                    r.localEpochMs = System.currentTimeMillis();
                    r.redisSinceClose = r.redisMs - closesAtMs;
                    polls.add(r);
                    w.printf("%d,%d,%s,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,\"%s\"%n", r.localEpochMs - localStart,
                            r.redisSinceClose, r.ready, r.db, r.bitcount, r.mainReady, r.mainUnacked, r.dlqReady,
                            r.dlqUnacked, r.streamLength, r.streamPending, r.streamUndelivered, r.streamDead,
                            r.reasons.replace("\"", "'"));
                    w.flush();
                    if (r.ready) {
                        break;
                    }
                    if (System.currentTimeMillis() - localStart > timeoutS * 1000L) {
                        log("等了 %d 秒开抽前检查还不是 ready，放弃", timeoutS);
                        break;
                    }
                    Thread.sleep(250);
                }
            }
            Readiness last = polls.get(polls.size() - 1);
            Readiness first = polls.get(0);
            Readiness firstDbFinal = polls.stream().filter(p -> p.db == last.db).findFirst().orElse(last);
            Readiness firstQueuesEmpty = polls.stream().filter(Readiness::queuesEmpty).findFirst().orElse(null);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("ready", last.ready);
            m.put("dbRegistrationsAtFirstPoll", first.db);
            m.put("dbRegistrationsFinal", last.db);
            m.put("redisBitcountFinal", last.bitcount);
            m.put("polls", polls.size());
            m.put("dbFinalReachedRedisMsAfterClosesAt", firstDbFinal.redisSinceClose);
            m.put("dbFinalReachedLocalMsAfterLastResponse", firstDbFinal.localEpochMs - lastResponseEpochMs.get());
            m.put("queuesEmptyRedisMsAfterClosesAt", firstQueuesEmpty == null ? null : firstQueuesEmpty.redisSinceClose);
            m.put("readyRedisMsAfterClosesAt", last.ready ? last.redisSinceClose : null);
            m.put("readyLocalMsAfterLastResponse", last.ready ? last.localEpochMs - lastResponseEpochMs.get() : null);
            m.put("reasonsAtFirstPoll", first.reasons);
            return m;
        }

        Map<String, Object> reconcile(List<Attempt> history, Drill drill) throws Exception {
            Map<Long, Long> dbSku = new HashMap<>();
            Process p = new ProcessBuilder("docker", "exec", "fairdrop-mysql-1", "mysql", "-ufairdrop", "-pfairdrop",
                    "-N", "-B", a.get("db", "fairdrop_bench"), "-e",
                    "SELECT user_id, sku_id FROM fd_registration WHERE drop_id = " + dropId)
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(),
                    StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    if (!line.isBlank()) {
                        String[] cols = line.trim().split("\t");
                        dbSku.put(Long.parseLong(cols[0]), Long.parseLong(cols[1]));
                    }
                }
            }
            Set<Long> inDb = dbSku.keySet();
            if (p.waitFor() != 0) {
                throw new IllegalStateException("查 MySQL 失败，退出码 " + p.exitValue());
            }
            Map<Long, Attempt> firstSuccess = new LinkedHashMap<>();
            Set<Long> attempted = new HashSet<>();
            Set<Long> switchLost = new TreeSet<>();
            for (Attempt at : history) {
                attempted.add(at.userId);
                if (at.http != 200) {
                    continue;
                }
                if (!at.switchPass) {
                    firstSuccess.putIfAbsent(at.userId, at);
                } else if (!inDb.contains(at.userId)) {
                    switchLost.add(at.userId);
                }
            }
            List<Attempt> lost = new ArrayList<>();
            for (Attempt at : firstSuccess.values()) {
                if (!inDb.contains(at.userId)) {
                    lost.add(at);
                }
            }
            long inDbNotToldSuccess = inDb.stream().filter(id -> !firstSuccess.containsKey(id)).count();
            long inDbNotAttempted = inDb.stream().filter(id -> !attempted.contains(id)).count();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("usersToldSuccess", firstSuccess.size());
            m.put("dbRows", inDb.size());
            m.put("toldSuccessButNotInDb", lost.size());
            m.put("switchToldSuccessButNotInDb", switchLost.size());
            if (skuSwitch) {
                try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(out.resolve("switch-lost-users.csv")))) {
                    w.println("userId");
                    switchLost.forEach(w::println);
                }
            }
            m.put("inDbButNeverToldSuccess", inDbNotToldSuccess);
            m.put("inDbButNeverAttempted", inDbNotAttempted);
            m.put("dbRowsEqualsUsers", inDb.size() == userIds.length);
            m.putAll(skuMismatch(history, dbSku, drill));
            try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(out.resolve("lost-users.csv")))) {
                w.println("userId,round,status,acceptedAt,startMsSinceMainStart,endMsSinceMainStart,"
                        + "endMsSinceMasterIsolated");
                List<Long> endsRel = new ArrayList<>();
                for (Attempt at : lost) {
                    long end = (at.endNs - mainStartNs) / 1_000_000;
                    Long rel = drill == null || drill.isolatedNs == 0 ? null : (at.endNs - drill.isolatedNs) / 1_000_000;
                    if (rel != null) {
                        endsRel.add(rel);
                    }
                    w.printf("%d,%d,%s,%s,%d,%d,%s%n", at.userId, at.round, at.status, at.acceptedAt,
                            (at.startNs - mainStartNs) / 1_000_000, end, rel == null ? "" : rel.toString());
                }
                if (!endsRel.isEmpty()) {
                    Collections.sort(endsRel);
                    m.put("lostResponseEndMsRelativeToIsolation",
                            Map.of("min", endsRel.get(0), "max", endsRel.get(endsRel.size() - 1)));
                }
            }
            log("对账：告诉了成功 %d 人，库里 %d 行，告诉了成功却不在库里 %d 人", firstSuccess.size(), inDb.size(),
                    lost.size());
            return m;
        }

        /**
         * 「告诉了款式 X、库里最终是款式 Y」：凡是 HTTP 200 的响应，回显的 skuId 和库里这个人的 sku_id 不一样，就记这个人一次。
         * 库里没有这个人的，按主轮及补登、换款式分别记入 toldSuccessButNotInDb、switchToldSuccessButNotInDb。
         */
        Map<String, Object> skuMismatch(List<Attempt> history, Map<Long, Long> dbSku, Drill drill) throws IOException {
            Set<Long> users = new HashSet<>();
            Set<Long> usersInSwitchPass = new HashSet<>();
            long responses = 0;
            try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(out.resolve("sku-mismatch.csv")))) {
                w.println("userId,round,switchPass,requestedSku,toldSku,status,dbSku,endMsSinceMainStart,"
                        + "endMsSinceMasterIsolated");
                for (Attempt at : history) {
                    if (at.http != 200 || at.toldSku == null) {
                        continue;
                    }
                    Long inDb = dbSku.get(at.userId);
                    if (inDb == null || inDb.equals(at.toldSku)) {
                        continue;
                    }
                    responses++;
                    users.add(at.userId);
                    if (at.switchPass) {
                        usersInSwitchPass.add(at.userId);
                    }
                    Long rel = drill == null || drill.isolatedNs == 0 ? null : (at.endNs - drill.isolatedNs) / 1_000_000;
                    w.printf("%d,%d,%s,%d,%d,%s,%d,%d,%s%n", at.userId, at.round, at.switchPass, at.requestedSku,
                            at.toldSku, at.status, inDb, (at.endNs - mainStartNs) / 1_000_000,
                            rel == null ? "" : rel.toString());
                }
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("toldSkuDiffersFromDb", users.size());
            m.put("toldSkuDiffersFromDbResponses", responses);
            m.put("toldSkuDiffersFromDbInSwitchPass", usersInSwitchPass.size());
            log("对账：回了 200、款式和库里不一样的有 %d 人（其中换款式那一轮 %d 人）", users.size(),
                    usersInSwitchPass.size());
            return m;
        }

        Map<String, Object> passSummary(Attempt[] res, double seconds) {
            Map<String, Integer> byStatus = new LinkedHashMap<>();
            long[] lat = new long[res.length];
            int n503 = 0;
            int other5xx = 0;
            int n200 = 0;
            int n202 = 0;
            int errors = 0;
            for (int i = 0; i < res.length; i++) {
                Attempt at = res[i];
                lat[i] = at.endNs - at.startNs;
                String key = at.http == -1 ? "EXCEPTION:" + at.error
                        : at.http + (at.status != null && at.http < 300 ? ":" + at.status
                        : at.code != null ? ":" + at.code : "");
                byStatus.merge(key, 1, Integer::sum);
                if (at.http == 200) {
                    n200++;
                }
                if (at.http == 202) {
                    n202++;
                }
                if (at.http == 503) {
                    n503++;
                } else if (at.http >= 500 && at.http < 600) {
                    other5xx++;
                }
                if (at.http < 200 || at.http >= 300) {
                    errors++;
                }
            }
            Arrays.sort(lat);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("requests", res.length);
            m.put("seconds", round(seconds, 2));
            m.put("qps", round(res.length / seconds, 0));
            m.put("http200", n200);
            m.put("http202", n202);
            m.put("http503", n503);
            m.put("http5xxOther", other5xx);
            m.put("rate503", round(res.length == 0 ? 0 : (double) n503 / res.length, 6));
            m.put("errorRateExcl503", round(res.length == 0 ? 0 : (double) (errors - n503) / res.length, 6));
            m.put("errors", errors);
            m.put("errorRate", round(res.length == 0 ? 0 : (double) errors / res.length, 6));
            m.put("byStatus", byStatus);
            Map<String, Object> l = new LinkedHashMap<>();
            if (lat.length > 0) {
                l.put("p50", ms(pct(lat, 0.50)));
                l.put("p90", ms(pct(lat, 0.90)));
                l.put("p95", ms(pct(lat, 0.95)));
                l.put("p99", ms(pct(lat, 0.99)));
                l.put("p999", ms(pct(lat, 0.999)));
                l.put("max", ms(lat[lat.length - 1]));
                l.put("mean", ms((long) Arrays.stream(lat).average().orElse(0)));
            }
            m.put("latencyMs", l);
            return m;
        }

        void writeTimeline(Attempt[] main) throws IOException {
            Map<Integer, int[]> buckets = new HashMap<>();
            int maxSec = 0;
            for (Attempt at : main) {
                int s = (int) ((at.endNs - mainStartNs) / 1_000_000_000L);
                maxSec = Math.max(maxSec, s);
                int[] b = buckets.computeIfAbsent(s, k -> new int[6]);
                if (at.http == 200) {
                    b[0]++;
                } else if (at.http == 202) {
                    b[1]++;
                } else if (at.http >= 400 && at.http < 500) {
                    b[2]++;
                } else if (at.http == 503) {
                    b[3]++;
                } else if (at.http >= 500 && at.http < 600) {
                    b[4]++;
                } else {
                    b[5]++;
                }
            }
            try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(out.resolve("timeline.csv")))) {
                w.println("second,http200,http202,http4xx,http503,http5xx,exception");
                for (int s = 0; s <= maxSec; s++) {
                    int[] b = buckets.getOrDefault(s, new int[6]);
                    w.printf("%d,%d,%d,%d,%d,%d,%d%n", s, b[0], b[1], b[2], b[3], b[4], b[5]);
                }
            }
        }

        void writeRequests(List<Attempt> history) throws IOException {
            try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(out.resolve("requests.csv")))) {
                w.println("userId,round,startMs,latencyMs,http,status,code,acceptedAt,error,switchPass,requestedSku,"
                        + "toldSku");
                for (Attempt at : history) {
                    w.printf("%d,%d,%.3f,%.3f,%d,%s,%s,%s,%s,%s,%d,%s%n", at.userId, at.round,
                            (at.startNs - mainStartNs) / 1e6, (at.endNs - at.startNs) / 1e6, at.http,
                            nz(at.status), nz(at.code), nz(at.acceptedAt), nz(at.error), at.switchPass,
                            at.requestedSku, at.toldSku == null ? "" : at.toldSku.toString());
                }
            }
        }
    }

    static final class Attempt {
        int idx;
        long userId;
        int round;
        long startNs;
        long endNs;
        int http;
        String status;
        String code;
        String acceptedAt;
        String error;
        long requestedSku;
        /** 响应里回显的 skuId（409 之类的错误响应没有）。 */
        Long toldSku;
        /** 丢位后换款式那一轮的请求。 */
        boolean switchPass;
    }

    /** 开抽前检查的响应里用得到的字段。 */
    static final class Readiness {
        final boolean ready;
        final long db;
        final long bitcount;
        final long redisMs;
        final long mainReady;
        final long mainUnacked;
        final long dlqReady;
        final long dlqUnacked;
        final long streamLength;
        final long streamPending;
        final long streamUndelivered;
        final long streamDead;
        final boolean probeErrors;
        final String reasons;
        long localEpochMs;
        long redisSinceClose;

        Readiness(Map<String, Object> j) {
            ready = Boolean.TRUE.equals(j.get("ready"));
            db = Json.num(j.get("dbRegistrations"));
            bitcount = Json.num(j.get("redisBitcount"));
            redisMs = LocalDateTime.parse((String) j.get("redisTime")).atZone(ZONE).toInstant().toEpochMilli();
            Map<String, Object> mq = Json.obj(j.get("mainQueue"));
            Map<String, Object> dq = Json.obj(j.get("deadLetterQueue"));
            Map<String, Object> st = Json.obj(j.get("stream"));
            mainReady = Json.num(mq.get("ready"));
            mainUnacked = Json.num(mq.get("unacked"));
            dlqReady = Json.num(dq.get("ready"));
            dlqUnacked = Json.num(dq.get("unacked"));
            streamLength = Json.num(st.get("length"));
            streamPending = Json.num(st.get("pending"));
            streamUndelivered = Json.num(st.get("undelivered"));
            streamDead = Json.num(st.get("deadLetterLength"));
            probeErrors = mq.get("error") != null || dq.get("error") != null || st.get("error") != null;
            reasons = String.join(" | ", Json.list(j.get("reasons")).stream().map(String::valueOf).toList());
        }

        boolean queuesEmpty() {
            return !probeErrors && mainReady == 0 && mainUnacked == 0 && dlqReady == 0 && dlqUnacked == 0
                    && streamPending == 0 && streamUndelivered == 0 && streamDead == 0;
        }
    }

    // ------------------------------------------------------------------------------------------------ 切主演练

    /**
     * 主轮开始后第 failover-at-s 秒切主。步骤和时间都记进 failover.json：
     * <ol>
     *   <li>禁用 Toxiproxy 的 redis-app：应用从这一刻起连不上主节点（等同主节点宕机，不再有新的写入）；</li>
     *   <li>禁用 redis-replication：复制链路断开，还压在延迟毒性里、没送到从节点的复制数据一起丢掉；</li>
     *   <li>绕过代理直连主节点（16379）拍一张快照：去重位个数、Stream 积压、最后一个心跳；</li>
     *   <li>docker kill 主节点（SIGKILL，不给它把数据推给从节点的机会）；</li>
     *   <li>从节点上 REPLICAOF NO ONE，提升为主；拍同样的快照；</li>
     *   <li>把 redis-app 的 upstream 改到 redis-replica:6379 并启用，应用的连接重连到新主。</li>
     * </ol>
     * 另有一个心跳线程：每 50ms 往主节点写一个时间戳、从从节点读回来，算复制延迟。
     */
    static final class Drill {
        final Run run;
        final String toxiproxy;
        final String masterContainer;
        final int masterPort;
        final int replicaPort;
        final Map<String, Object> report = new LinkedHashMap<>();
        final AtomicBoolean stopProbe = new AtomicBoolean();
        final ConcurrentLinkedQueue<long[]> lagSamples = new ConcurrentLinkedQueue<>();
        volatile long isolatedNs;
        Thread agent;
        Thread probe;
        /** --sku-switch：隔离后旧主上的去重位、提升后新主上的去重位（BitMap 原始字节）。 */
        byte[] oldBitmap;
        byte[] newBitmap;
        /** --sku-switch：丢位后换款式那一轮的结果。 */
        volatile Attempt[] switchAttempts;

        Drill(Run run) {
            this.run = run;
            this.toxiproxy = run.a.get("toxiproxy", "http://127.0.0.1:8474");
            this.masterContainer = run.a.get("master-container", "fairdrop-redis-master-1");
            this.masterPort = run.a.getInt("master-port", 16379);
            this.replicaPort = run.a.getInt("replica-port", 16380);
        }

        void start() {
            probe = new Thread(this::lagProbe, "lag-probe");
            probe.setDaemon(true);
            probe.start();
            agent = new Thread(() -> {
                try {
                    failover();
                } catch (Exception e) {
                    report.put("error", e.toString());
                    log("切主出错：%s", e);
                }
            }, "failover");
            agent.start();
        }

        void join() throws InterruptedException {
            agent.join();
            stopProbe.set(true);
            probe.join(2000);
            try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(run.out.resolve("lag.csv")))) {
                w.println("tMsSinceMainStart,replicationLagMs");
                for (long[] s : lagSamples) {
                    w.printf("%d,%d%n", s[0], s[1]);
                }
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
            long[] lags = lagSamples.stream().mapToLong(s -> s[1]).filter(v -> v >= 0).sorted().toArray();
            if (lags.length > 0) {
                Map<String, Object> l = new LinkedHashMap<>();
                l.put("samples", lags.length);
                l.put("p50", pct(lags, 0.5));
                l.put("p99", pct(lags, 0.99));
                l.put("max", lags[lags.length - 1]);
                report.put("replicationLagBeforeFailoverMs", l);
            }
        }

        void awaitOnReplica(String key, long timeoutMs) throws Exception {
            long start = System.currentTimeMillis();
            try (Resp r = new Resp("127.0.0.1", replicaPort, run.redisDb)) {
                while (!Long.valueOf(1).equals(r.call("EXISTS", key))) {
                    if (System.currentTimeMillis() - start > timeoutMs) {
                        throw new IllegalStateException(key + " 过了 " + timeoutMs + "ms 还没复制到从节点");
                    }
                    Thread.sleep(50);
                }
            }
            report.put("windowKeyReplicatedAfterMs", System.currentTimeMillis() - start);
        }

        void lagProbe() {
            try (Resp master = new Resp("127.0.0.1", masterPort, run.redisDb);
                 Resp replica = new Resp("127.0.0.1", replicaPort, run.redisDb)) {
                while (!stopProbe.get()) {
                    long now = System.currentTimeMillis();
                    master.call("SET", "bench:hb", Long.toString(now));
                    Object v = replica.call("GET", "bench:hb");
                    long t = (System.nanoTime() - run.mainStartNs) / 1_000_000;
                    long readAt = System.currentTimeMillis();
                    lagSamples.add(new long[]{t, v == null ? -1 : readAt - Long.parseLong((String) v)});
                    Thread.sleep(50);
                }
            } catch (Exception e) {
                // 主节点被隔离或 kill 之后连不上，心跳到此为止
            }
        }

        void failover() throws Exception {
            sleepUntil(run.mainStartNs + run.failoverAtS * 1_000_000_000L);
            List<Map<String, Object>> steps = new ArrayList<>();
            Map<String, Object> marks = new LinkedHashMap<>();
            marks.put("completedBefore", run.completed.get());
            marks.put("ok200Before", run.ok200.get());
            // 心跳线程别再往主节点写，免得把演练时刻之后的写入也算成「没复制过去」
            stopProbe.set(true);

            // 代理可能已经隔离了主节点，即使调用方随后超时。先留开始记录，再发第一条请求。
            Path failoverFile = run.out.resolve("failover.json");
            Map<String, Object> started = Map.of("isolationStartedAtMsSinceMainStart",
                    (System.nanoTime() - run.mainStartNs) / 1_000_000);
            writeJsonAtomically(failoverFile, started);
            report.putAll(started);

            step(steps, "禁用 redis-app（应用连不上主节点）",
                    () -> toxi("/proxies/redis-app", "{\"enabled\":false}"));
            isolatedNs = System.nanoTime();
            step(steps, "禁用 redis-replication（复制链路断开）",
                    () -> toxi("/proxies/redis-replication", "{\"enabled\":false}"));
            step(steps, "直连旧主拍快照", () -> {
                report.put("oldMasterAtIsolation", snapshot(masterPort, true));
                return "ok";
            });
            step(steps, "docker kill " + masterContainer, () -> exec("docker", "kill", masterContainer));
            step(steps, "从节点 REPLICAOF NO ONE", () -> {
                try (Resp r = new Resp("127.0.0.1", replicaPort, run.redisDb)) {
                    return String.valueOf(r.call("REPLICAOF", "NO", "ONE"));
                }
            });
            step(steps, "新主拍快照", () -> {
                report.put("newMasterAfterPromotion", snapshot(replicaPort, false));
                return "ok";
            });
            step(steps, "redis-app 改指向 redis-replica:6379 并启用",
                    () -> toxi("/proxies/redis-app", "{\"upstream\":\"redis-replica:6379\",\"enabled\":true}"));
            marks.put("completedAfter", run.completed.get());
            if (run.skuSwitch) {
                report.put("skuSwitch", switchSkuForLostUsers());
            }
            report.put("failoverAtSecond", run.failoverAtS);
            report.put("isolatedAtMsSinceMainStart", (isolatedNs - run.mainStartNs) / 1_000_000);
            report.put("progressAtFailover", marks);
            report.put("steps", steps);
            @SuppressWarnings("unchecked")
            Map<String, Object> oldM = (Map<String, Object>) report.get("oldMasterAtIsolation");
            @SuppressWarnings("unchecked")
            Map<String, Object> newM = (Map<String, Object>) report.get("newMasterAfterPromotion");
            if (oldM != null && newM != null) {
                Map<String, Object> d = new LinkedHashMap<>();
                d.put("bitsOnOldMasterNotOnNewMaster", Json.num(oldM.get("bitcount")) - Json.num(newM.get("bitcount")));
                d.put("firstAcceptFieldsLost", Json.num(oldM.get("firstAcceptFields"))
                        - Json.num(newM.get("firstAcceptFields")));
                if (oldM.get("heartbeat") != null && newM.get("heartbeat") != null) {
                    d.put("heartbeatGapMs", Long.parseLong((String) oldM.get("heartbeat"))
                            - Long.parseLong((String) newM.get("heartbeat")));
                }
                report.put("lostOnFailover", d);
            }
            writeJsonAtomically(failoverFile, report);
            log("切主完成：%s", report.get("lostOnFailover"));
        }

        /**
         * 丢位后换款式：旧主上有去重位、新主上没有的人，马上提交发售的第二个款式。和主轮同时跑，
         * 这时他们第一次的登记有的已经落库，有的还在 RabbitMQ 里排着。
         */
        Map<String, Object> switchSkuForLostUsers() throws InterruptedException {
            Map<String, Object> m = new LinkedHashMap<>();
            if (oldBitmap == null || newBitmap == null) {
                m.put("error", "没拿到两边的 BitMap");
                switchAttempts = new Attempt[0];
                return m;
            }
            List<Integer> lost = new ArrayList<>();
            for (int i = 0; i < run.userIds.length; i++) {
                if (bit(oldBitmap, run.userIds[i]) && !bit(newBitmap, run.userIds[i])) {
                    lost.add(i);
                }
            }
            int[] idx = lost.stream().mapToInt(Integer::intValue).toArray();
            long s = System.nanoTime();
            Attempt[] res = run.pass(idx, 0, run.otherSkuId, run.switchConcurrency, true);
            long e = System.nanoTime();
            switchAttempts = res;
            Map<String, Integer> byStatus = new LinkedHashMap<>();
            for (Attempt at : res) {
                String key = at.http == -1 ? "EXCEPTION:" + at.error
                        : at.http + (at.status != null && at.http < 300 ? ":" + at.status
                        : at.code != null ? ":" + at.code : "");
                byStatus.merge(key, 1, Integer::sum);
            }
            m.put("lostBitUsers", idx.length);
            m.put("requestedSku", run.otherSkuId);
            m.put("concurrency", run.switchConcurrency);
            m.put("startMsSinceMainStart", round((s - run.mainStartNs) / 1e6, 1));
            m.put("startMsSinceMasterIsolated", round((s - isolatedNs) / 1e6, 1));
            m.put("tookMs", round((e - s) / 1e6, 1));
            m.put("byStatus", byStatus);
            log("丢位后换款式：%d 人提交款式 %d，%s", idx.length, run.otherSkuId, byStatus);
            return m;
        }

        /** Redis BitMap 的第 offset 位：第 0 位是第一个字节的最高位。 */
        static boolean bit(byte[] bitmap, long offset) {
            int b = (int) (offset >>> 3);
            return b < bitmap.length && ((bitmap[b] >> (7 - (int) (offset & 7))) & 1) == 1;
        }

        Map<String, Object> snapshot(int port, boolean old) throws IOException {
            Map<String, Object> m = new LinkedHashMap<>();
            try (Resp r = new Resp("127.0.0.1", port, run.redisDb)) {
                if (run.skuSwitch) {
                    byte[] bitmap = r.callBytes("GET", "reg:{" + run.dropId + "}:bitmap");
                    if (old) {
                        oldBitmap = bitmap;
                    } else {
                        newBitmap = bitmap;
                    }
                }
                m.put("bitcount", safe(r, "BITCOUNT", "reg:{" + run.dropId + "}:bitmap"));
                // 首次受理 Hash 里有一个预热时建的占位字段 0
                m.put("firstAcceptFields", safe(r, "HLEN", "reg:{" + run.dropId + "}:first"));
                m.put("heartbeat", safe(r, "GET", "bench:hb"));
                m.put("streamLength", safe(r, "XLEN", "reg:stream"));
                Object groups = safe(r, "XINFO", "GROUPS", "reg:stream");
                if (groups instanceof List<?> gl) {
                    for (Object g : gl) {
                        if (g instanceof List<?> fields) {
                            for (int i = 0; i + 1 < fields.size(); i += 2) {
                                String k = String.valueOf(fields.get(i));
                                if (k.equals("pending") || k.equals("lag") || k.equals("last-delivered-id")
                                        || k.equals("entries-read")) {
                                    m.put("streamGroup." + k, fields.get(i + 1));
                                }
                            }
                        }
                    }
                }
                String info = String.valueOf(safe(r, "INFO", "replication"));
                for (String line : info.split("\r\n")) {
                    if (line.startsWith("role:") || line.startsWith("master_repl_offset:")
                            || line.startsWith("slave0:") || line.startsWith("master_link_status:")
                            || line.startsWith("slave_repl_offset:")) {
                        int c = line.indexOf(':');
                        m.put("repl." + line.substring(0, c), line.substring(c + 1));
                    }
                }
            } catch (IOException e) {
                m.put("error", e.toString());
            }
            return m;
        }

        static Object safe(Resp r, String... args) {
            try {
                return r.call(args);
            } catch (IOException e) {
                return "ERR " + e.getMessage();
            }
        }

        String toxi(String path, String json) throws Exception {
            HttpRequest req = HttpRequest.newBuilder(URI.create(toxiproxy + path))
                    .timeout(Duration.ofSeconds(5))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json)).build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() / 100 != 2) {
                throw new IllegalStateException("Toxiproxy " + path + " 返回 " + resp.statusCode() + ": " + resp.body());
            }
            return "HTTP " + resp.statusCode();
        }

        interface Action {
            String run() throws Exception;
        }

        void step(List<Map<String, Object>> steps, String name, Action action) throws Exception {
            long s = System.nanoTime();
            String result = action.run();
            long e = System.nanoTime();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("step", name);
            m.put("startMsSinceMainStart", round((s - run.mainStartNs) / 1e6, 1));
            m.put("tookMs", round((e - s) / 1e6, 1));
            m.put("result", result);
            steps.add(m);
            log("切主步骤：%s（%.1fms）%s", name, (e - s) / 1e6, result);
        }
    }

    static void writeJsonAtomically(Path target, Map<String, Object> data) throws IOException {
        Path temporary = target.resolveSibling(target.getFileName() + ".tmp");
        Files.writeString(temporary, Json.write(data, 0) + "\n");
        Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    static String exec(String... cmd) throws Exception {
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String output = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
        int code = p.waitFor();
        if (code != 0) {
            throw new IllegalStateException(String.join(" ", cmd) + " 退出码 " + code + ": " + output);
        }
        return output;
    }

    // ------------------------------------------------------------------------------------------------ CPU 采样

    /** 主轮期间压测客户端自己和应用进程用了多少 CPU（按累计 CPU 时间算平均核数），以及整机 CPU 占用。 */
    static final class CpuSampler {
        final long appPid;
        final List<Double> system = new ArrayList<>();
        volatile boolean running;
        Thread thread;
        Duration selfStart;
        Duration appStart;

        CpuSampler(long appPid) {
            this.appPid = appPid;
        }

        void start() {
            selfStart = ProcessHandle.current().info().totalCpuDuration().orElse(Duration.ZERO);
            appStart = appCpu();
            running = true;
            thread = new Thread(() -> {
                com.sun.management.OperatingSystemMXBean os =
                        (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
                while (running) {
                    try {
                        Thread.sleep(1000);
                    } catch (InterruptedException e) {
                        return;
                    }
                    double v = os.getCpuLoad();
                    if (v >= 0) {
                        synchronized (system) {
                            system.add(v);
                        }
                    }
                }
            }, "cpu");
            thread.setDaemon(true);
            thread.start();
        }

        /** macOS 上 ProcessHandle 拿不到别的进程的 CPU 时间，退一步用 ps 的累计 CPU 时间（[[时:]分:]秒.百分秒）。 */
        Duration appCpu() {
            if (appPid <= 0) {
                return null;
            }
            Duration d = ProcessHandle.of(appPid).flatMap(h -> h.info().totalCpuDuration()).orElse(null);
            if (d != null) {
                return d;
            }
            try {
                String t = exec("ps", "-o", "time=", "-p", Long.toString(appPid)).trim();
                String[] parts = t.split(":");
                double secs = 0;
                for (String part : parts) {
                    secs = secs * 60 + Double.parseDouble(part);
                }
                return Duration.ofMillis((long) (secs * 1000));
            } catch (Exception e) {
                return null;
            }
        }

        Duration selfEnd;
        Duration appEnd;

        void stop() {
            running = false;
            selfEnd = ProcessHandle.current().info().totalCpuDuration().orElse(Duration.ZERO);
            appEnd = appCpu();
        }

        Map<String, Object> result(double seconds) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("hostCores", Runtime.getRuntime().availableProcessors());
            m.put("loadGenAvgCores", round(selfEnd.minus(selfStart).toMillis() / 1000.0 / seconds, 2));
            if (appStart != null && appEnd != null) {
                m.put("appCpuMillis", appEnd.minus(appStart).toMillis());
                m.put("appAvgCores", round(appEnd.minus(appStart).toMillis() / 1000.0 / seconds, 2));
            }
            synchronized (system) {
                if (!system.isEmpty()) {
                    m.put("hostCpuLoadAvg", round(system.stream().mapToDouble(Double::doubleValue).average()
                            .orElse(0), 3));
                    m.put("hostCpuLoadMax", round(Collections.max(system), 3));
                }
            }
            return m;
        }
    }

    // ------------------------------------------------------------------------------------------------ 小工具

    static String adminGet(String path) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer " + adminToken).GET().build();
        return expectOk(http.send(req, HttpResponse.BodyHandlers.ofString()), path);
    }

    static String adminPost(String path) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(base + path))
                .timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer " + adminToken)
                .POST(HttpRequest.BodyPublishers.noBody()).build();
        return expectOk(http.send(req, HttpResponse.BodyHandlers.ofString()), path);
    }

    static String expectOk(HttpResponse<String> resp, String path) {
        if (resp.statusCode() != 200) {
            throw new IllegalStateException(path + " 返回 " + resp.statusCode() + ": " + resp.body());
        }
        return resp.body();
    }

    static void sleepUntil(long deadlineNs) {
        long left;
        while ((left = deadlineNs - System.nanoTime()) > 0) {
            try {
                Thread.sleep(Math.max(1, left / 1_000_000));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    static long pct(long[] sorted, double q) {
        int i = (int) Math.ceil(q * sorted.length) - 1;
        return sorted[Math.max(0, Math.min(sorted.length - 1, i))];
    }

    static double ms(long nanos) {
        return round(nanos / 1e6, 1);
    }

    static double round(double v, int digits) {
        double f = Math.pow(10, digits);
        return Math.round(v * f) / f;
    }

    static String group(Pattern p, String s) {
        if (s == null) {
            return null;
        }
        Matcher m = p.matcher(s);
        return m.find() ? m.group(1) : null;
    }

    static String nz(String s) {
        return s == null ? "" : s;
    }

    static void log(String fmt, Object... args) {
        System.err.println("[" + LocalDateTime.now(ZONE).toLocalTime() + "] " + String.format(fmt, args));
    }

    static final class Args {
        final Map<String, String> values = new HashMap<>();

        static Args parse(String[] argv) {
            Args a = new Args();
            for (int i = 0; i < argv.length; i++) {
                if (!argv[i].startsWith("--")) {
                    throw new IllegalArgumentException("参数要写成 --name value：" + argv[i]);
                }
                String k = argv[i].substring(2);
                String v = i + 1 < argv.length && !argv[i + 1].startsWith("--") ? argv[++i] : "true";
                a.values.put(k, v);
            }
            return a;
        }

        boolean has(String k) {
            return values.containsKey(k);
        }

        String get(String k, String def) {
            return values.getOrDefault(k, def);
        }

        String req(String k) {
            String v = values.get(k);
            if (v == null) {
                throw new IllegalArgumentException("缺参数 --" + k);
            }
            return v;
        }

        int getInt(String k, int def) {
            return values.containsKey(k) ? Integer.parseInt(values.get(k)) : def;
        }

        long getLong(String k, long def) {
            return values.containsKey(k) ? Long.parseLong(values.get(k)) : def;
        }
    }

    /** 够用的 RESP2 客户端：只给演练拍快照、写心跳、执行 REPLICAOF 用。 */
    static final class Resp implements AutoCloseable {
        final Socket socket;
        final InputStream in;
        final OutputStream out;

        Resp(String host, int port, int db) throws IOException {
            socket = new Socket();
            socket.connect(new InetSocketAddress(host, port), 1000);
            socket.setSoTimeout(2000);
            socket.setTcpNoDelay(true);
            in = new BufferedInputStream(socket.getInputStream());
            out = socket.getOutputStream();
            call("SELECT", Integer.toString(db));
        }

        /** 只用于返回一个 bulk string 的命令（比如 GET 一个 BitMap），原样返回字节，不按 UTF-8 解码。 */
        byte[] callBytes(String... args) throws IOException {
            write(args);
            int type = in.read();
            String line = line();
            if (type == '-') {
                throw new IOException("Redis 返回错误: " + line);
            }
            if (type != '$') {
                throw new IOException("期望 bulk string，收到 " + (char) type);
            }
            int len = Integer.parseInt(line);
            if (len < 0) {
                return new byte[0];
            }
            byte[] b = in.readNBytes(len + 2);
            return Arrays.copyOf(b, len);
        }

        Object call(String... args) throws IOException {
            write(args);
            return read();
        }

        void write(String... args) throws IOException {
            StringBuilder sb = new StringBuilder("*").append(args.length).append("\r\n");
            for (String a : args) {
                byte[] b = a.getBytes(StandardCharsets.UTF_8);
                sb.append('$').append(b.length).append("\r\n").append(a).append("\r\n");
            }
            out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
            out.flush();
        }

        Object read() throws IOException {
            int type = in.read();
            String line = line();
            switch (type) {
                case '+':
                    return line;
                case '-':
                    throw new IOException("Redis 返回错误: " + line);
                case ':':
                    return Long.parseLong(line);
                case '$': {
                    int len = Integer.parseInt(line);
                    if (len < 0) {
                        return null;
                    }
                    byte[] b = in.readNBytes(len + 2);
                    return new String(b, 0, len, StandardCharsets.UTF_8);
                }
                case '*': {
                    int n = Integer.parseInt(line);
                    if (n < 0) {
                        return null;
                    }
                    List<Object> l = new ArrayList<>(n);
                    for (int i = 0; i < n; i++) {
                        l.add(read());
                    }
                    return l;
                }
                default:
                    throw new IOException("看不懂的 RESP 类型: " + (char) type);
            }
        }

        String line() throws IOException {
            StringBuilder sb = new StringBuilder();
            int c;
            while ((c = in.read()) != -1) {
                if (c == '\r') {
                    in.read();
                    break;
                }
                sb.append((char) c);
            }
            return sb.toString();
        }

        @Override
        public void close() throws IOException {
            socket.close();
        }
    }

    /** 够用的 JSON：解析接口响应，写 summary.json。 */
    static final class Json {
        final String s;
        int i;

        Json(String s) {
            this.s = s;
        }

        static Object parse(String s) {
            Json j = new Json(s);
            Object v = j.value();
            return v;
        }

        @SuppressWarnings("unchecked")
        static Map<String, Object> obj(Object o) {
            if (o instanceof String str) {
                o = parse(str);
            }
            return o == null ? Map.of() : (Map<String, Object>) o;
        }

        @SuppressWarnings("unchecked")
        static List<Object> list(Object o) {
            return o == null ? List.of() : (List<Object>) o;
        }

        static long num(Object o) {
            return o == null ? -1 : ((Number) o).longValue();
        }

        void ws() {
            while (i < s.length() && Character.isWhitespace(s.charAt(i))) {
                i++;
            }
        }

        Object value() {
            ws();
            char c = s.charAt(i);
            if (c == '{') {
                Map<String, Object> m = new LinkedHashMap<>();
                i++;
                ws();
                if (s.charAt(i) == '}') {
                    i++;
                    return m;
                }
                while (true) {
                    ws();
                    String k = string();
                    ws();
                    i++; // :
                    m.put(k, value());
                    ws();
                    if (s.charAt(i++) == '}') {
                        return m;
                    }
                }
            }
            if (c == '[') {
                List<Object> l = new ArrayList<>();
                i++;
                ws();
                if (s.charAt(i) == ']') {
                    i++;
                    return l;
                }
                while (true) {
                    l.add(value());
                    ws();
                    if (s.charAt(i++) == ']') {
                        return l;
                    }
                }
            }
            if (c == '"') {
                return string();
            }
            if (s.startsWith("true", i)) {
                i += 4;
                return Boolean.TRUE;
            }
            if (s.startsWith("false", i)) {
                i += 5;
                return Boolean.FALSE;
            }
            if (s.startsWith("null", i)) {
                i += 4;
                return null;
            }
            int st = i;
            while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) {
                i++;
            }
            String num = s.substring(st, i);
            if (num.contains(".") || num.contains("e") || num.contains("E")) {
                return Double.parseDouble(num);
            }
            return Long.parseLong(num);
        }

        String string() {
            StringBuilder sb = new StringBuilder();
            i++; // "
            while (true) {
                char c = s.charAt(i++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\') {
                    char e = s.charAt(i++);
                    switch (e) {
                        case 'n' -> sb.append('\n');
                        case 't' -> sb.append('\t');
                        case 'r' -> sb.append('\r');
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'u' -> {
                            sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                            i += 4;
                        }
                        default -> sb.append(e);
                    }
                } else {
                    sb.append(c);
                }
            }
        }

        static String write(Object o, int indent) {
            StringBuilder sb = new StringBuilder();
            write(sb, o, indent);
            return sb.toString();
        }

        static void write(StringBuilder sb, Object o, int indent) {
            String pad = "  ".repeat(indent + 1);
            String end = "  ".repeat(indent);
            if (o == null) {
                sb.append("null");
            } else if (o instanceof Map<?, ?> m) {
                if (m.isEmpty()) {
                    sb.append("{}");
                    return;
                }
                sb.append("{\n");
                int k = 0;
                for (Map.Entry<?, ?> e : m.entrySet()) {
                    sb.append(pad).append(quote(String.valueOf(e.getKey()))).append(": ");
                    write(sb, e.getValue(), indent + 1);
                    sb.append(++k < m.size() ? ",\n" : "\n");
                }
                sb.append(end).append('}');
            } else if (o instanceof List<?> l) {
                if (l.isEmpty()) {
                    sb.append("[]");
                    return;
                }
                sb.append("[\n");
                for (int k = 0; k < l.size(); k++) {
                    sb.append(pad);
                    write(sb, l.get(k), indent + 1);
                    sb.append(k + 1 < l.size() ? ",\n" : "\n");
                }
                sb.append(end).append(']');
            } else if (o instanceof Number || o instanceof Boolean) {
                sb.append(o);
            } else {
                sb.append(quote(o.toString()));
            }
        }

        static String quote(String s) {
            StringBuilder sb = new StringBuilder("\"");
            for (char c : s.toCharArray()) {
                switch (c) {
                    case '"' -> sb.append("\\\"");
                    case '\\' -> sb.append("\\\\");
                    case '\n' -> sb.append("\\n");
                    case '\r' -> sb.append("\\r");
                    case '\t' -> sb.append("\\t");
                    default -> {
                        if (c < 0x20) {
                            sb.append(String.format("\\u%04x", (int) c));
                        } else {
                            sb.append(c);
                        }
                    }
                }
            }
            return sb.append('"').toString();
        }
    }

}
