# 第 3 章 登记洪峰与截止对账

这是这门课真正新写的第一章。原版点评里没有「登记」，最接近的是秒杀。

这一章我要讲清楚一件事：**照搬原版秒杀的做法，会丢掉已经告诉用户「成功」的登记。** 然后讲我怎么改、改完付出了什么代价、怎么用切主演练证明它真的不丢。

本章的数字都来自我自己机器上的压测和演练。原始结果在 `bench/results/<结果目录>/` 下，`python3 -I bench/summarize.py` 会把它们重新打成表；主要结论也写在 [README 的「压测和切主演练的结果」](../README.md#压测和切主演练的结果)。每个数字具体出自哪个文件，见文末的[本章数字的出处](#附本章数字的出处)。

---

# 一、背景和痛点

登记窗口一般开一两个小时，但大部分人挤在开放后的头几分钟和截止前的最后几分钟。

登记本身没有竞争：不扣库存，只记一笔「我要参加」。所以难点不在锁，在三件事：

1. **写入洪峰**：每次登记都同步写 MySQL，单表插入加唯一索引，峰值全压在库上。
2. **截止判定**：多台实例各用本地时钟，A 认为已经截止，B 还在收，「谁算截止前登记」就说不清了。
3. **一个都不能漏**：用户看到「登记成功」，名单里却没有他。这是公平性事故，比慢严重得多。

## 为什么不能照搬原版秒杀

原版点评的秒杀，是在 Lua 里判库存和一人一单，然后 `XADD stream.orders`，脚本一返回就告诉用户成功，再由消费组异步落库。

照搬到登记上，问题出在「告诉用户成功」的那一刻：这条登记只在 Redis 主节点的内存里。

Redis 主从是异步复制。主节点刚回了成功、还没同步给从节点就宕机，切主之后这批写入就没了，可用户已经看到了成功。

这不是我推出来的。我把原版这个做法留成了对照组，做了切主演练：同样的条件下，对照组 3 次分别有 **20、113、23 人**看到了「登记成功」，名单里却没有他们；我选的方案 3 次都是 **0**。测法在第三节。

## 这一章的代码在哪

| 做什么 | 文件 |
|---|---|
| 判窗口、去重、记首次受理 | `src/main/resources/lua/register.lua` |
| 登记主流程 | `registration/RegistrationService.java` |
| 发消息、等 broker 确认 | `registration/broker/BrokerConfirmPublisher.java` |
| 消费端批量落库 | `registration/broker/RegistrationBatchListener.java`、`registration/RegistrationWriter.java` |
| 开抽前检查 | `registration/readiness/DrawReadinessRules.java`、`DrawReadinessService.java` |

Java 文件都在 `src/main/java/com/fairdrop/` 下。下文的代码片段都是从仓库里原样摘的，标了文件和行号。

---

# 二、方案和取舍

## 2.1 核心问题：确认点放在哪

返回「登记成功」之前，这条登记至少要落到哪里？我把它叫**确认点**。

| 方案 | 做法 | 好处 | 代价 | 仓库里 |
|---|---|---|---|---|
| ① Redis 受理即成功 | 同一个 Lua 里去重 + `XADD`，脚本返回就算成功，消费组批量读 Stream 落库 | 最快，就是原版秒杀的做法 | 用户看到成功时，登记只在 Redis 主节点内存里；主节点带着没复制出去的数据宕机，切主后就没了 | 写了，对照组 `REDIS_STREAM` |
| ② 同步写 DB | 每次登记直接 INSERT，唯一索引去重 | 最稳，回成功时已经在库里 | 洪峰全压到 MySQL，没有削峰 | 没写，没测 |
| ③ Redis + WAIT | Lua 去重后执行 `WAIT 1`，至少一个从节点收到再返回 | 延迟增加不多，单个主节点宕机不丢 | 从节点也只在内存里，整组掉电还是会丢；后面发 MQ 失败时，Redis 里有、MQ 里没有，要另做补偿 | 没写，没测 |
| ④ broker 确认后才算成功（选这个） | Lua 去重 → 发持久化消息 → 等 RabbitMQ 确认 → 200；没等到 → 202；消费端批量落库，唯一索引兜底 | 确认点在磁盘上；写库照样被削峰 | 延迟更高、吞吐更低；多出一个「202 处理中」要处理 | 写了，默认 `BROKER_CONFIRM` |

两点说明：

- ① 和 ④ 都写了代码，一个配置项切换。后面的压测和切主演练，就是拿这两个比的。
- ② 和 ③ 我没写，也没压。表里它们的好处和代价是按原理推的，面试时别说成测过。

`src/main/resources/application.yml`（第 79–81 行）：

```yaml
    # BROKER_CONFIRM（默认，broker 确认落盘才算成功）/ REDIS_STREAM（对照组，Redis 受理即成功）
    ack-mode: BROKER_CONFIRM
    confirm-timeout: 3s
```

## 2.2 一次登记怎么走

先看全貌，后面一段一段拆：

```plain
POST /api/drops/{dropId}/registrations
  ->
外壳资格规则（潮玩：完成实名），不合格直接 403，不占去重位
  ->
register.lua：用 Redis 的时钟判窗口 -> SETBIT 去重 -> 记下首次受理的款式和时间
  ->
新登记：把发送交给线程池，请求线程不等
  ->
broker 确认收下持久化消息 -> 200 登记成功
到点没等到确认、nack、被退回、发不出去 -> 202 处理中，请稍后查看
  ->
消费端：每批最多 500 条，一条多行 INSERT，提交之后才 ack
  ->
截止、静置期也过了、队列都排空 -> 才能开抽
```

## 2.3 register.lua：判窗口和去重是一个原子操作

`src/main/resources/lua/register.lua`（第 21–36 行）：

```lua
-- 所有实例都以 Redis 的时钟为准，不用应用本机时钟。Redis 7 按效果复制脚本，先调 TIME 再写是允许的。
local t = redis.call('TIME')
local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
local nowText = string.format('%.0f', now)

local window = redis.call('HMGET', KEYS[1], 'opensAtMs', 'closesAtMs')
if not window[1] or not window[2] then
    return {-3, now}
end
if now < tonumber(window[1]) then
    return {-1, now}
end
-- 先判窗口再判去重：截止后一律拒收，去重位已经存在的人也不例外，开抽前检查才站得住
if now >= tonumber(window[2]) then
    return {-2, now}
end
```

`src/main/resources/lua/register.lua`（第 40–50 行）：

```lua
-- SETBIT 返回旧值：判断「登记过没有」和「记下这次登记」是同一条命令
local old = redis.call('SETBIT', KEYS[2], ARGV[1], 1)
if old == 0 then
    -- 首次受理：记下款式和时间。以后重发、回显都用这一份，不用后来请求里的，
    -- 否则重发的款式和先进队列的那条不一样，落库的是先到的那条，告诉用户的却是后来的
    redis.call('HSET', KEYS[3], ARGV[1], ARGV[4] .. ':' .. nowText)
    if broker then
        -- 这次要发消息：冷却从现在开始，冷却期内同一个人再提交不重发
        redis.call('SET', KEYS[4], '1', 'PX', ARGV[5])
        return {1, now, tonumber(ARGV[4]), now, 1}
    end
```

几个点：

- **一人一签用 BitMap**：偏移量直接用用户 id（稠密的自增编号）。`SETBIT` 返回旧值，「判断」和「记录」是同一条命令，不用先查再写。这就是原版签到 BitMap 换了个用法。
- **先判窗口再判去重**：截止后一律 409，已经登记过的人也一样。这样截止之后不会再有新消息进队列，开抽前检查才有意义。
- **记下首次受理**：去重位只说明「受理过」，不说明受理的是哪个款式。所以同一个脚本里再记一笔「款式:受理时间」，后面重发、回显都用它（2.5 节讲为什么）。
- **同一场发售的 key 都用 `{dropId}` 作 hash tag**：以后上 Redis Cluster，脚本里的几个 key 在同一个 slot。对照组多带一个全局的 Stream key，Cluster 下会报 CROSSSLOT，所以对照组只按单机 Redis 用。原版秒杀脚本也是这个问题。

## 2.4 broker 确认的延迟代价

选 ④ 之前，我先查了 RabbitMQ 官方文档对确认时机的说法（[Consumer Acknowledgements and Publisher Confirms](https://www.rabbitmq.com/docs/confirms)）：

- 持久消息路由到持久队列时，broker 要把消息**写到磁盘之后**才回 `basic.ack`；
- 消息存储为了少做 fsync，是每隔一段时间（几百毫秒）**攒一批**写盘，所以文档写明，**持续负载下 `basic.ack` 的延迟可以到几百毫秒**；
- 文档同时建议：想要吞吐，就**异步处理确认**（当成一个流），或者批量发、再等这一批的确认，不要发一条等一条。

对登记来说，用户多等几百毫秒可以接受，但服务端线程不能干等。请求线程都卡在等确认上，Tomcat 很快就没线程了。

### 请求线程不等确认

接口直接返回 `CompletableFuture`，确认回来时再写响应。

`src/main/java/com/fairdrop/registration/RegistrationController.java`（第 41–48 行）：

```java
    @PostMapping
    public CompletableFuture<ResponseEntity<RegistrationResponse>> register(@PathVariable long dropId,
                                                                            @Valid @RequestBody RegisterRequest request) {
        // 必须在请求线程上取：确认回调线程上没有 UserContext
        long userId = UserContext.require().id();
        return registrationService.register(userId, dropId, request.skuId())
                .thenApply(RegistrationController::toResponse);
    }
```

### 发送也不在请求线程上

一开始我只是不等确认，发送还在请求线程上。后来发现不够：`CachingConnectionFactory` 是在一把锁里新建连接的。broker 断了、新连接又握手不回时，并发的请求都在这把锁上排队，每个都要耗完 amqp-client 默认 10 秒的握手超时，Tomcat 线程被一起占住，不碰 MQ 的接口也跟着卡。

所以发送交给一个有界线程池（默认 8 个线程、排队 2000），都满了直接 202。

`src/main/java/com/fairdrop/registration/broker/BrokerConfirmPublisher.java`（第 101–120 行）：

```java
    public CompletableFuture<Outcome> publish(RegistrationMessage registration, long deadlineNanos) {
        long remaining = deadlineNanos - System.nanoTime();
        if (remaining <= 0) {
            return CompletableFuture.completedFuture(Outcome.failed("还没发就过了截止时刻，没有发"));
        }
        String blocked = blockedReason;
        if (blocked != null) {
            return CompletableFuture.completedFuture(Outcome.failed("broker 阻塞了发消息的连接（" + blocked + "），没有发"));
        }
        CompletableFuture<Outcome> result = new CompletableFuture<>();
        // 计时从这里就开始，不等发送：先完成的结果算数，截止之后才回来的确认改不了它
        result.completeOnTimeout(Outcome.failed("受理后 " + confirmTimeoutMs + "ms 内没等到确认"),
                remaining, TimeUnit.NANOSECONDS);
        try {
            sender.execute(() -> send(registration, deadlineNanos, result));
        } catch (RejectedExecutionException e) {
            result.complete(Outcome.failed("发送线程池和队列都满了，没有发"));
        }
        return result;
    }
```

截止时刻 = `register.lua` 返回那一刻 + `confirm-timeout`（默认 3 秒）。在池里排队、建连、握手、等确认，都算在这 3 秒里，到点没确认就是 202，之后才回来的确认不改结果。

### 「确认成功」要满足三条

1. 在截止时刻之前收到确认；
2. 确认是 ack，不是 nack；
3. **消息没有被退回。**

第 3 条最容易漏。文档里写了：路由不到任何队列的消息，exchange 判定它路由不了之后，broker **照样会回确认**；如果消息带了 mandatory，broker 先发 `basic.return`，再发 `basic.ack`。只看 ack，就会把「根本没进队列」当成成功。

`src/main/java/com/fairdrop/registration/broker/BrokerConfirmPublisher.java`（第 157–169 行）：

```java
    private static Outcome toOutcome(CorrelationData correlation, CorrelationData.Confirm confirm, Throwable error) {
        if (error != null) {
            return Outcome.failed("等确认出错: " + error);
        }
        ReturnedMessage returned = correlation.getReturned();
        if (returned != null) {
            return Outcome.failed("被退回（不可路由）: " + returned.getReplyText());
        }
        if (!confirm.isAck()) {
            return Outcome.failed("broker nack: " + confirm.getReason());
        }
        return Outcome.CONFIRMED;
    }
```

### 代价到底多大

我压出来的是这样（条件见第三节）：并发 200 时，P99 是 489.5ms，对照组 366.1ms，多了 123.4ms；吞吐 1462 对 1861 QPS，低 21.4%。

要说清楚一点：这是**端到端**的 P99 差，我没有单独测「等确认」这一段用了多久，而且压测时机器 CPU 是满的。所以不能说这 123.4ms 全是攒批写盘造成的。

## 2.5 一个容易漏的坑：去重位先于确认写入

去重位是 Lua 里写的，broker 确认是之后才回来的。中间要是出了事（broker 断开、消息被退回、超时），就会出现一种状态：**去重位在，消息不在队列里**。

这时用户拿到的是 202。他再点一次登记，Lua 一看去重位已经是 1。如果系统这时直接回「你已经登记过」，他就**永远进不了名单**：Redis 说他登过了，库里没有他。

我的修法有三步。

**第一步：没拿到确认，一律不说成功。** 回 202「处理中，请稍后查看」。

`src/main/java/com/fairdrop/registration/RegistrationService.java`（第 153–160 行）：

```java
                .thenApply(result -> {
                    if (result.confirmed()) {
                        return new Outcome(RegistrationStatus.REGISTERED, dropId, skuId, acceptedAt);
                    }
                    log.warn("登记{}未得到 broker 确认，返回 202：dropId={} userId={} 原因={}",
                            republish ? "重发" : "", dropId, userId, result.failure());
                    return new Outcome(RegistrationStatus.PROCESSING, dropId, skuId, acceptedAt);
                });
```

**第二步：去重位已存在时，不直接回「已登记」，先查库。**

`src/main/java/com/fairdrop/registration/RegistrationService.java`（第 123–140 行）：

```java
    private CompletableFuture<Outcome> onAlreadyMarked(long userId, long dropId, RegistrationGate.Result accepted) {
        if (ackMode == AckMode.REDIS_STREAM) {
            // 对照组：去重位和 XADD 在同一个脚本里原子写入，「有位没消息」只会在切主丢数据时出现，而那时位也丢了。
            // 回显的款式和时间用首次受理记下的，不用这次请求的
            return done(RegistrationStatus.ALREADY_REGISTERED, dropId, accepted);
        }
        Registration existing = registrationMapper.findOne(dropId, userId);
        if (existing != null) {
            return CompletableFuture.completedFuture(new Outcome(RegistrationStatus.ALREADY_REGISTERED, dropId,
                    existing.getSkuId(), existing.getAcceptedAt()));
        }
        if (!accepted.publishPermit()) {
            // 冷却期内：上一条可能还在等确认，也可能已经在队列里排着，不再加一条
            return done(RegistrationStatus.PROCESSING, dropId, accepted);
        }
        // 有去重位、库里没有：可能还在队列里，也可能上次确认失败、消息根本没进队列。按首次受理的内容重发一次，等确认
        return publishAndAwait(userId, dropId, accepted, true);
    }
```

- 库里有：回「已登记」；
- 库里没有、还在冷却期内：202，不重发；
- 库里没有、冷却过了：按**首次受理**的款式和时间重发一次，再等确认。

重发是安全的：同一个人的重复消息到了库里，会被 `(drop_id, user_id)` 唯一索引吸收掉。

**第三步：重发要冷却。** 队列有积压时，库里没行的时间会拉长。不限的话，同一个人每点一次就多一条持久化消息，正好在最需要削峰的时候放大写入。冷却和 `confirm-timeout` 一样长，在 Lua 里用 `SET NX PX` 抢。

`src/main/resources/lua/register.lua`（第 67–73 行）：

```lua
-- 款式一样：拿到冷却才让应用重发。冷却期内说明上一条（首次或上一次重发）可能还在等确认，
-- 或者已经确认、在队列里排着；这时再发一条只会加重积压
local permit = 0
if broker and redis.call('SET', KEYS[4], '1', 'NX', 'PX', ARGV[5]) then
    permit = 1
end
return {0, now, tonumber(firstSku), firstAt, permit}
```

### 为什么重发要用首次受理的款式

唯一索引留下的是**先落库**的那条。

假设用户先选 A 款，消息还在队列里排着，他又改选 B 款提交。如果重发带的是 B，确认之后告诉他「登记成功 B」，库里留下的却是先到的 A。

所以款式在首次受理时就定了：重发、回显都用首次受理记录；这次请求换了款式，一律 409 `REGISTRATION_SKU_LOCKED`，不说成功。

### 测试怎么证明

我用临时解绑主队列的办法，让消息不可路由、被 broker 退回，再看重试能不能进名单。

`src/test/java/com/fairdrop/registration/RegistrationIntegrationTest.java`（第 124–146 行）：

```java
        rabbitAdmin.removeBinding(binding);
        Response first;
        try {
            // 交换机还在、绑定没了：broker 退回消息，然后照样回 ack。只看 ack 的话这里会错报成功
            first = register(user, drop);
        } finally {
            rabbitAdmin.declareBinding(binding);
        }
        assertThat(first.status()).isEqualTo(202);
        assertThat(first.text("status")).isEqualTo("PROCESSING");
        assertThat(first.text("message")).isEqualTo("处理中，请稍后查看");
        // 去重位已经写了，消息却没进队列：这就是「去重位先于确认写入」的那个坑
        assertThat(gate.isMarked(drop.id(), user.id())).isTrue();
        assertThat(myRegistration(user, drop).text("status")).isEqualTo("PROCESSING");
        assertThat(registrationMapper.findOne(drop.id(), user.id())).isNull();

        // 同一用户过了重发冷却再重试：去重位已存在 → 查库没有 → 重发并等确认 → 成功
        sleepPastResendCooldown();
        Response retry = register(user, drop);
        assertThat(retry.status()).isEqualTo(200);
        assertThat(retry.text("status")).isEqualTo("REGISTERED");
        awaitRow(drop, user);
        assertThat(myRegistration(user, drop).text("status")).isEqualTo("REGISTERED");
```

### 还没堵上的两个口子

这两条我在 README 的「已知的不足」里也写了，面试被问到要照实说：

1. **截止前最后一个冷却期内拿到 202 的人，重试不了。** 冷却过了也已经截止了。他的去重位在、库里没有，`/me` 一直是 PROCESSING。开抽前检查里的「BITCOUNT 减库里行数」能看出这类人有多少，现在只展示、不告警。
2. **切主丢了去重位之后换款式，会拿到 200。** 新登记这条路不查库。切主丢了这个人的去重位和首次受理记录、库里已经有 A 款时，他提交 B 款会被当成新登记，确认后回「登记成功 B」，库里还是 A。切主演练里新主上每次都会少掉上千个去重位，但演练里每人只登记一次，没覆盖这种情况。这个问题还没修。

## 2.6 消费端：提交之后才 ack

消费端每批最多 500 条，凑一批最多等 1 秒，整批一条多行 INSERT。

`src/main/java/com/fairdrop/registration/RegistrationMapper.java`（第 28–35 行）：

```java
    @Insert({"<script>",
            "INSERT INTO fd_registration (drop_id, user_id, sku_id, accepted_at) VALUES",
            "<foreach collection='rows' item='r' separator=','>",
            "(#{r.dropId}, #{r.userId}, #{r.skuId}, #{r.acceptedAt})",
            "</foreach>",
            "ON DUPLICATE KEY UPDATE user_id = user_id",
            "</script>"})
    int insertIgnoringDuplicates(@Param("rows") List<Registration> rows);
```

为什么这么写：

- **不用 MyBatis-Plus 的 saveBatch**：它是逐条 INSERT，一条重复整批失败；
- **不用 INSERT IGNORE**：它会把「列不能为空」「数据截断」这类真错误也降成警告，悄悄写进默认值；
- **`ON DUPLICATE KEY UPDATE` 只吞重复键**，别的错误照常抛出。写成 `user_id = user_id` 而不是常见的 `id = id`：同一批里有同一个人的两条（重发就会这样）时，给自增列赋值会让整批报错。

语句返回（自动提交）之后才 ack：

`src/main/java/com/fairdrop/registration/broker/RegistrationBatchListener.java`（第 79–92 行）：

```java
            long lastSucceeded = -1;
            for (int i = 0; i < parsed.size(); i++) {
                long tag = tag(parsed.get(i));
                if (outcome.failed().get(i)) {
                    channel.basicNack(tag, false, false);
                    settled.add(tag);
                } else {
                    lastSucceeded = Math.max(lastSucceeded, tag);
                }
            }
            // 失败的已经单独 nack 过；剩下的都成功了，用 multiple=true 一次确认到这一批里最大的成功 tag
            if (lastSucceeded >= 0) {
                channel.basicAck(lastSucceeded, true);
            }
```

写库失败分两类，处理完全不同：

| 错误 | 怎么处理 | 为什么 |
|---|---|---|
| 数据类错误（`DataIntegrityViolationException`） | 逐条重写，只有坏行 nack 进死信 | 可能就是某几行坏了 |
| 其他所有错误：连不上、超时、死锁、只读、磁盘满…… | 整批退避重试，200ms 起翻倍、封顶 5 秒，**不进死信** | 和是哪一行无关，库好了自己就写进去了 |

为什么宁可卡住也不进死信：进死信的登记，都是 broker 已经确认、用户已经看到「登记成功」的。死信现在只能人工处理，卡住的消息库恢复后会自己落库。

## 2.7 截止判定

截止这件事，我在三个地方都按同一个口径处理：

1. **受理时看 Redis 的时钟。** Lua 里 `redis.call('TIME')`，所有实例看同一个钟；`now >= closesAtMs` 就算截止，截止时间本身不含。原版秒杀是在 Lua 外面用应用本机的 `LocalDateTime.now()` 判时间窗，多实例时钟不一致，截止点就不一致，判完到执行 Lua 之间还隔着一次查库。
2. **落库时看受理时间。** Lua 返回的 Redis 时间跟着消息走，落库成 `accepted_at`。「是不是截止前登记的」只看它，不看落库时间 `created_at`。
3. **发送有截止时刻。** 受理那一刻加 `confirm-timeout`。发送线程在消息写进 socket 之前再看一次，已经过了截止时刻就不发了。所以发送最晚也就到「登记截止 + 3 秒」。有一个例外：已经写进 socket 缓冲区的帧收不回来，broker 阻塞连接、网络卡住时，它们可能在恢复之后才进队列，甚至晚于静置期。用户那边早就拿到了 202，但开抽前检查要是恰好在这之前判了 ready，这条登记就赶不上抽签。这一条 README 的「已知的不足」里也写了。

确认截止时刻用的是本机单调时钟（`System.nanoTime()`），不拿 Redis 时间和本机时间相减，免得两边的时钟偏差变成超时。

`src/main/java/com/fairdrop/registration/RegistrationService.java`（第 150 行）：

```java
        long deadlineNanos = accepted.answeredAtNanos() + confirmTimeoutNanos;
```

## 2.8 开抽条件

截止前受理、截止时还在队列里的登记，也要算进名单。所以截止了不能马上开抽，要等这些登记都落了库。

`GET /api/admin/drops/{dropId}/draw-readiness`（要 ADMIN），下面全部满足才 `ready`：

1. 按 Redis 时钟已经过了截止时间；
2. 截止后又过了静置期（默认 15 秒）；
3. 主队列、死信队列的 ready 和 unacked 都是 0；
4. 对照组 Stream 的 pending、未投递数、死信长度都是 0；
5. 上面这些都查得到。**查不到就当没排空**，宁严勿松。

`src/main/java/com/fairdrop/registration/readiness/DrawReadinessRules.java`（第 33–58 行）：

```java
        boolean deadlinePassed = redisNowMs >= closesAtMs;
        boolean settled = redisNowMs >= closesAtMs + settleMs;
        if (!deadlinePassed) {
            reasons.add("还没到截止时间（按 Redis 时钟，还差 " + humanize(closesAtMs - redisNowMs) + "）");
        } else if (!settled) {
            reasons.add("截止后静置期还没过（还差 " + humanize(closesAtMs + settleMs - redisNowMs)
                    + "）：要等截止前受理的登记拿到确认、等管理 API 的队列统计刷新");
        }
        checkQueue("主队列", mainQueue, reasons);
        checkQueue("死信队列", deadLetterQueue, reasons);
        if (!stream.known()) {
            reasons.add("Stream 查询失败：" + stream.error());
        } else {
            if (stream.pending() > 0) {
                reasons.add("Stream 还有 " + stream.pending() + " 条已投递未确认（pending）");
            }
            if (stream.undelivered() < 0) {
                reasons.add("Stream 未投递条数算不出来（XINFO GROUPS 的 lag 为空）");
            } else if (stream.undelivered() > 0) {
                reasons.add("Stream 还有 " + stream.undelivered() + " 条没投递给消费组");
            }
            if (stream.deadLetterLength() > 0) {
                reasons.add("Stream 死信有 " + stream.deadLetterLength() + " 条，处理完才能开抽");
            }
        }
        return new Verdict(deadlinePassed, settled, reasons.isEmpty(), List.copyOf(reasons));
```

几个取舍：

- **为什么队列空了就够**：消费端是写库提交之后才 ack 的。队列里 ready 和 unacked 都是 0，就说明所有 broker 确认过的登记，要么落了库，要么被唯一索引判成了重复。
- **为什么要静置期**：截止前一瞬间受理的登记，确认可能还没回来；RabbitMQ 管理 API 的队列统计是采样的，会晚几秒才变。15 秒是按「确认超时 3 秒 + 管理 API 统计的延迟 + 余量」定的。
- **为什么两条通道都看**：中途切换过确认模式的话，另一条通道里可能还有没落库的登记。
- **BITCOUNT 不参与判断**：切主会丢位，202 的人也占着位。它只用来和库里行数对比做监控。库里比它多是正常的（丢了位）；它比库里多的部分，要核对是不是已经告诉过用户「处理中」的那些人。
- **先查队列、后数库**：队列空了之后再数，数到的才包含所有已确认的登记。
- **判严了，不会判松**：队列是所有发售共用的，任何一场发售没排空，这场也判成未就绪。

集成测试 `drawReadiness_isFalseWhileQueueNotDrained_trueAfterDrain` 专门测这一条：停掉消费者再登记，过了截止和静置期也是 `ready=false`；启动消费者、排空之后才是 `true`。

---

# 三、收益：压测和切主演练

## 测试条件

测试日期 2026-11-28，在我自己的笔记本上测。

| 项 | 规格 |
|---|---|
| 宿主机 | Apple M1 Pro，10 核（8 性能核 + 2 能效核），16GB 内存 |
| 中间件 | 跑在 Colima 虚拟机里，4 vCPU、6GiB；端口转发经过 limactl 和 ssh；同一台虚拟机里还有 4 个无关的容器在跑 |
| 应用和压测客户端 | 都跑在宿主机上；JDK 21，`-Xms2g -Xmx2g`；除了压测专用的库名、Redis db 和队列名，应用配置都用默认值 |
| MySQL | 8.4.13，`innodb_flush_log_at_trx_commit=1`，`sync_binlog=1` |
| Redis | 7.4.12，一主一从，复制走 Toxiproxy；AOF，`appendfsync everysec` |
| RabbitMQ | 4.3.6，单节点 classic 队列 |

压测客户端 `bench/LoadGen.java` 只用 JDK，闭环压测：N 个并发 worker，每个收到响应马上发下一个。

每轮的流程：

1. 建一场新发售；
2. **10 万个不同用户**各登记一次；
3. 调接口让发售提前截止，截止时间设成「Redis 现在 + 1 秒」；
4. 每 250ms 查一次开抽前检查，直到 ready；
5. 直接查 MySQL，和「收到 200 的人」**逐人对账**。

每套压测之前先跑一次冒烟（1000 人）和一次预热（2 万人），这两次不计入结果。

## 3.1 登记压测

每档 10 万人：

| 模式 | 并发 | 用时 s | QPS | P50 ms | P95 ms | P99 ms | 错误率 | 202 |
|---|---|---|---|---|---|---|---|---|
| BROKER_CONFIRM | 50 | 62.2 | 1608 | 27.8 | 53.6 | 86.8 | 0.00% | 0 |
| BROKER_CONFIRM | 200 | 68.4 | 1462 | 110.6 | 332.2 | 489.5 | 0.00% | 0 |
| BROKER_CONFIRM | 500 | 66.44 | 1505 | 303.5 | 566.2 | 830.5 | 0.00% | 0 |
| REDIS_STREAM（对照组） | 50 | 53.73 | 1861 | 23.2 | 52.3 | 83.2 | 0.00% | 0 |
| REDIS_STREAM（对照组） | 200 | 53.74 | 1861 | 89.3 | 254.7 | 366.1 | 0.00% | 0 |
| REDIS_STREAM（对照组） | 500 | 53.08 | 1884 | 246.4 | 418.4 | 542.1 | 0.00% | 0 |

BROKER_CONFIRM 和对照组比：

| 并发 | 吞吐 | P99 |
|---|---|---|
| 50 | 低 13.6% | 多 3.6ms |
| 200 | 低 21.4% | 多 123.4ms |
| 500 | 低 20.1% | 多 288.4ms |

怎么看：

- 并发 50 时两边差不多；并发上去之后，代价就出来了。
- 并发从 50 加到 500，两种模式的 QPS 都基本不动，只有延迟在涨。原因是**机器先满了**：所有档位宿主机 CPU 平均都在 94%–97%。应用、压测客户端和容器虚拟机挤在一台笔记本上，QPS 是这台机器的上限，不是 MySQL、Redis 或 RabbitMQ 的上限。
- 所以这些数**只能用来比两种模式**，不能当成中间件的容量。

## 3.2 截止之后

- **6 轮最终都正好 100000 行**，和收到 200 的人一一对上。6 轮共 60 万次登记，没有错误，也没有 202。
- 调完截止接口后的第一次查询，库里已经是 100000 行。这次查询离最后一个响应只有 159–201ms，按 Redis 时钟离截止还有不到 1 秒，也就是说截止之前消费端就已经追平了。
- 开抽前检查在截止后 **15.1–15.3 秒**变成 ready，基本就是 15 秒静置期，消费端没有额外拖慢。
- 主轮期间「已回 200 但还没落库」的峰值：BROKER_CONFIRM 300–598 条，对照组 82–373 条。

有一项没测出来：**截止后积压多久排空**。在这个吞吐下消费端一直跟得上，截止时没有要排空的积压，测不出有意义的数字。

## 3.3 切主演练

### 先说一个踩到的坑：只 kill 主节点，不会丢

我本来的计划是「给复制链路加延迟 → kill 主节点 → 从节点升主」。动手之前先用 `bench/leak-check.sh` 验了一下（复制链路加 3000ms 延迟）：

- 写一个标记后 337ms 内 kill 主节点，6 秒后从节点上**有**这个标记；
- 写一个标记后 288ms 内禁用复制代理，6 秒后从节点上**没有**这个标记。

也就是说，压在 Toxiproxy 延迟里的复制数据，主节点死了照样会送到从节点。只 kill 主节点，延迟窗口里的数据一条都不会丢，演练就白做了。

要模拟「主节点死的时候，还有没复制出去的写」，必须**先断开复制链路，再 kill**。

### 演练步骤

`bench/drill.sh`，每种模式正式做 3 次：

1. 预热 2 万人、并发 200；确认主从的 key 数一致，并抽一个 token 确认从节点上有；
2. 给复制代理加 1000ms 延迟；
3. 主轮 10 万人、并发 200，第 20 秒切主：
   1. 禁用应用到 Redis 的代理（应用连不上旧主）；
   2. 禁用复制代理（复制链路断开，这一刻记作「隔离」）；
   3. 对旧主拍快照；
   4. `docker kill` 旧主；
   5. 从节点 `REPLICAOF NO ONE`；
   6. 应用的代理改指向新主；
4. 主轮跑完，截止，等开抽前检查 ready，和 MySQL 逐人对账。

实测：隔离发生在主轮第 20016–20059ms；从禁用应用代理到它指向新主，全程 235.1–326.4ms。

### 结果

| 模式 | 第几次 | 复制延迟实测 P50 | 新主上少的去重位 | 旧主 Stream 未投递 / 待确认 | 告诉了成功 | 库里行数 | **告诉了成功却不在名单里** |
|---|---|---|---|---|---|---|---|
| BROKER_CONFIRM | 1 | 1034ms | 1548 | 0 / 0 | 100000 | 100000 | **0** |
| BROKER_CONFIRM | 2 | 1028ms | 1281 | 0 / 0 | 100000 | 100000 | **0** |
| BROKER_CONFIRM | 3 | 1013ms | 1657 | 0 / 0 | 100000 | 100000 | **0** |
| REDIS_STREAM | 1 | 1033ms | 1619 | 20 / 128 | 100000 | 99980 | **20** |
| REDIS_STREAM | 2 | 1036ms | 2001 | 113 / 218 | 100000 | 99887 | **113** |
| REDIS_STREAM | 3 | 1010ms | 1933 | 23 / 384 | 100000 | 99977 | **23** |

另外对照组还做过一次预演（2 万人、第 5 秒切主），丢了 312 人，不算正式结果。

### 怎么理解

- **对照组每次丢的人数，都正好等于切主那一刻旧主上 Stream 还没投递给消费者的条数**：20、113、23（预演 312）。已经被消费者读走的条目照常落了库，丢的是还留在旧主上、没复制出去的那部分。
- 丢的人都是在隔离前 8–60ms 内拿到 200 的。
- 对照组新主上少了 1619–2001 个去重位，这些人都有风险，实际丢多少取决于消费者落后多少。
- BROKER_CONFIRM 新主上同样少了 1281–1657 个去重位。但它只有在 RabbitMQ 确认收下持久化消息之后才回 200，名单的来源在 RabbitMQ 和 MySQL 里，3 次一人不丢。
- 演练期间所有请求都返回 200，没有错误，也没有 202。应用日志里 Lettuce 各有一次 Reconnecting 和一次 Reconnected。切主期间的命令看起来是等重连后才发出去的，但这只是推断，我没有验证。

## 3.4 这些数字说明不了什么

- **QPS 受宿主机 CPU 限制**，只能比两种模式，不能当容量。
- **没测出积压排空时间**。
- **演练只测了一种组合**：复制延迟 1000ms、主轮第 20 秒切主。旧主没有重新加回成为从节点；没有 Sentinel，切主是脚本手动做的。
- **断开复制链路是禁用 Toxiproxy 代理**，不是真实的网络分区或主机宕机。
- **没覆盖「丢了去重位以后换款式」**，见 2.5 节，这个问题还没修。
- **「一人不丢」只针对 Redis 切主**。RabbitMQ 是单节点 classic 队列，确认只说明这一个节点写了盘；RabbitMQ 自己挂掉的情况没有演练。

## 3.5 自己跑一遍

上面的数字是我机器上的。你写简历时，换成你自己跑出来的数字，并写明机器规格。命令（脚本会重建压测库、清空 Redis db 2、改 Toxiproxy、kill Redis 主节点，只能在本机开发环境上跑）：

```bash
docker compose -p fairdrop up -d
mvn -q -DskipTests package
bench/run-load-suite.sh BROKER_CONFIRM
bench/run-load-suite.sh REDIS_STREAM
bench/run-load-suite.sh BROKER_CONFIRM "50" broker-confirm-low
bench/run-load-suite.sh REDIS_STREAM   "50" redis-stream-low
bench/leak-check.sh
bench/drill.sh BROKER_CONFIRM 1000 20 200 100000 mine1
bench/drill.sh REDIS_STREAM   1000 20 200 100000 mine1
python3 -I bench/summarize.py
docker compose -p fairdrop down
```

- `run-load-suite.sh` 默认跑并发 200 和 500 两档；并发 50 那一档要用带 `"50"` 的两行单独跑（第二个参数是并发档位，第三个是结果目录前缀）。结果会覆盖你仓库里我那份同名目录。没关系，原来的在 git 里；`summarize.py` 认的也是这几个目录名。
- `drill.sh` 的参数依次是：模式、复制延迟 ms、第几秒切主、并发、用户数、结果目录后缀。目录已经存在就不跑，所以后缀要换一个新的，比如上面的 `mine1`。
- 本机没有 `docker compose` 子命令的话，用独立的 `docker-compose`，参数一样。
- 每个脚本在开头的注释里写了它做哪几步；结果目录里有哪些文件，见文末的[本章数字的出处](#附本章数字的出处)。

---

# 四、面试追问

**Q：为什么不直接同步写 DB？**

登记是没有竞争的纯写入，但都挤在开放后和截止前那几分钟，同步写的话，峰值全压在 MySQL 上。我用 MQ 把写入摊平，消费端每批最多 500 条，一条多行 INSERT。确认点放在 broker 落盘之后，可靠性没有因为异步降下来。

不过要说实话，同步写 DB 这个方案我没有单独压，说不出它在多少 QPS 开始扛不住。我那台机器是 CPU 先满的，测不出 MySQL 的上限。

**Q：broker 确认要几百毫秒，你为什么还选它，不选 Redis WAIT？**

RabbitMQ 文档里写了，持久消息要写盘之后才确认，持续负载下确认延迟能到几百毫秒。我实测的代价是：并发 200 时 P99 从对照组的 366.1ms 涨到 489.5ms，吞吐低了 21.4%。

我还是选它，因为登记对延迟不敏感，对丢失非常敏感。WAIT 我没实现，从原理上看它的从节点也只在内存里，而且 Redis 和 MQ 是两份数据，中间断了还要补偿。

延迟的问题我用异步确认解决：接口返回 CompletableFuture，发送交给一个 8 个线程的池子，请求线程不陪着等。

**Q：你说对照组切主会丢人，怎么证明的？**

我做了切主演练。复制链路用 Toxiproxy 加 1 秒延迟，10 万人登记、并发 200，在第 20 秒切主，两种方案各做 3 次。对照组 3 次分别丢了 20、113、23 人，都是拿到了「登记成功」、名单里却没有的；broker 确认方案 3 次都是 0。

这里有个细节：一开始我只 kill 主节点，结果一条都不丢，因为压在延迟里的复制数据主节点死了照样会送到。所以我改成先断开复制链路、再 kill 主节点，这样才是真的「主节点带着没复制的数据死了」。

**Q：新主上少了 1619 到 2001 个去重位，为什么对照组每次只丢了 20 到 113 个人？**

因为丢的不是去重位，是 Stream 里的消息。我对过数，对照组每次丢的人数，正好等于切主那一刻旧主上 Stream 还没投递给消费者的条数。已经被消费者读走的，照常落了库；没读走、又没复制出去的，就没了。这些人都是在隔离前 8 到 60 毫秒内拿到 200 的。

broker 确认方案新主上也少了 1281 到 1657 个去重位，但名单是从 RabbitMQ 和 MySQL 来的，Redis 丢了位不影响名单。

**Q：Redis 切主丢了去重位，会不会一个人登记两次？**

同一个款式的话，会进两次队列，但不会进两次名单。库里有 `(drop_id, user_id)` 唯一索引，写库用的是 `ON DUPLICATE KEY UPDATE`，重复的按「已存在」处理。Redis 只负责挡掉绝大部分重复请求，唯一索引才是最终兜底。

但有一个情况我还没修：丢了位以后，这个人换一个款式提交，会被当成新登记，确认后回「登记成功 B」，库里留的还是 A。原因是新登记这条路不查库。

最直接的想法是新登记也先查一次库，但它只能缩小窗口：第一条消息要是还在队列里没落库，查库也查不到，B 照样拿到 200。怎么彻底堵住我还没做。演练里每人只登记一次，也没覆盖到。

**Q：Lua 设了去重位，后面发 MQ 失败了，用户重试会怎样？**

第一次他拿到的是 202「处理中」，不会说成功。他再点一次，Lua 看到去重位已经在，我不会直接回「已登记」，而是先查库：库里有才算已登记；库里没有、冷却也过了，就按第一次受理的款式和时间重发一次，等确认，拿到了就是 200。冷却跟确认超时一样长，3 秒，防止积压时一个人点一次发一条。

这条有集成测试：临时解绑主队列让消息被退回，断言第一次 202、去重位在、库里没有，过了冷却再重试是 200 并且落库。

**Q：截止时还在队列里的登记算不算？截止怎么判？**

算。是不是截止前登记的，看的是受理时间，也就是 Lua 里 Redis 的时间，不看什么时候落库。截止也是在 Lua 里用 Redis 的 TIME 判的，所有实例一个钟，而且先判窗口再判去重，截止后一律拒收。

所以开抽前要等：过了截止，再过 15 秒静置期，主队列和死信队列都排空，才能开抽。实测开抽前检查在截止后 15.1 到 15.3 秒 ready，6 轮每轮库里正好 10 万行，和收到 200 的人逐个对上。

**Q：被退回的消息，broker 也会回 ack？**

会。RabbitMQ 文档写了，路由不到任何队列的消息，broker 照样回确认；带了 mandatory 的话，先发 basic.return，再发 basic.ack。所以我判断确认成功时，先看有没有被退回，再看是不是 ack，不然「根本没进队列」会被当成成功。测试里我就是靠解绑队列造出这种情况的。

**Q：你的 QPS 才一千多，是不是太低了？**

是低，但瓶颈不在中间件。应用、压测客户端和 Docker 虚拟机都在一台 M1 Pro 笔记本上，所有档位宿主机 CPU 都在 94% 到 97%。并发从 50 加到 500，broker 确认方案是 1608、1462、1505，对照组是 1861、1861、1884，基本不动，只有延迟在涨，这就是机器满了。所以这些数我只拿来比两种方案，不当容量说。

**Q：RabbitMQ 自己挂了呢？**

broker 连不上的时候，登记回 202，不会说成功，这个有测试。但「已确认的消息不丢」这件事，我现在只能保证到单节点写了盘，因为我用的是单节点 classic 队列。生产上应该是三节点集群加 quorum 队列，确认要等多数节点落盘才回来。RabbitMQ 宕机的演练我没做。

---

# 五、简历怎么写

## 潮玩外壳

完整版：

> **登记洪峰与截止对账**：针对开放后和截止前的登记洪峰，以及「提示成功却不在名单」的公平性问题，用 Redis Lua + BitMap 原子完成截止判定（统一用 Redis 时钟）和一人一签去重；登记经 RabbitMQ publisher confirm 确认持久化后才返回成功，消费端批量落库、唯一索引兜底，主队列和死信队列都排空才开抽。用 Toxiproxy 给 Redis 复制链路加 1 秒延迟，在 10 万人登记压测中隔离并 kill 主节点，两种方案各做 3 次：对照组（Redis 受理即成功）每次 20–113 人提示成功却不在名单里，本方案 3 次都是 0；代价是并发 200 时吞吐比对照组低 21.4%（1462 对 1861 QPS），P99 多 123.4ms。

精简版：

> 登记改为 RabbitMQ publisher confirm 之后才返回成功，Redis Lua + BitMap 去重并统一用 Redis 时钟判截止，队列排空才开抽；Redis 切主演练（10 万人、复制延迟 1 秒、各 3 次）中，「提示成功却不在名单」从对照组的 20–113 人降为 0，代价是并发 200 时 P99 多 123.4ms。

几点提醒：

- **数字要能对上**：20–113 是 3 次里最少和最多（三次是 20、113、23）；21.4% 和 123.4ms 都是并发 200 那一档，别和别的档位混着说。
- **机器规格要能张口就来**：M1 Pro 笔记本单机，中间件在 4 vCPU 的虚拟机里，CPU 是满的。面试官问「QPS 怎么这么低」，就用上一节那条回答。
- **你自己跑的话，换成你的数**：没跑过的数字不要写。

## 演唱会外壳

先说清楚：**演唱会外壳仓库里还没写。** 它要支持同行人，一次登记要原子地判两个人，脚本和消息都和潮玩不一样。潮玩的 20、113、23 → 0 是单人登记测出来的，**不能直接搬到这一条上**，下面的数字都要你实现之后自己测。

> **登记洪峰与一证一票**：针对开放后和截止前的登记洪峰，用一个 Redis Lua 原子地完成登记人与同行人的证件去重，同一场次的 key 用 hash tag 落在同一个 slot，并用 Redis 时钟统一判定截止；登记经 RabbitMQ publisher confirm 确认持久化后才返回成功，消费端批量落库、唯一索引兜底，主队列和死信队列都排空才开抽。Redis 切主演练（复制链路加 1 秒延迟，【实测】万人登记，各做【实测】次）中，对照组每次【实测】组提示成功却不在名单里，本方案为【实测】；代价是吞吐比对照组低【实测】%，P99 多【实测】ms。

和潮玩那条比，原理是同一套（确认点、去重位先于确认的修法、开抽条件），变的是：

- 去重从一个人变成一组人，丢的时候要按组数，一组里丢一个人也算丢；
- 同行人换人、换票档，对应潮玩的「换款式 409」，规则要重新定；
- 演练要重跑，按组对账。

---

# 附：本章的【实测】清单

正文里标了【实测】、还没有数字的地方：

1. **演唱会外壳的切主演练**：登记人数、正式做几次、对照组每次「提示成功却不在名单」的组数、本方案的组数（第五节）。
2. **演唱会外壳的代价**：吞吐比对照组低多少、P99 多多少（第五节）。

正文没有标【实测】、但面试可能被问到、目前没有数字的：

3. **同步写 DB 方案的瓶颈**：这个方案没写也没压（2.1 节、第四节第一问）。想补的话，要换一台 CPU 不先满的机器。
4. **截止后积压排空时间**：这次消费端一直跟得上，没测出来（3.2 节）。要测的话，得先造出消费端跟不上的场景。
5. **丢位后换款式**：问题没修，也没测（2.5 节）。修完之后应该在切主演练里加上「丢位后换款式重提」，测修复前后各有多少人拿到错误的 200。

# 附：本章数字的出处

面试官问「这个数哪来的」，按这张表能找到原始文件。表里的结果目录都在 `bench/results/` 下；标了「汇总表」的，`python3 -I bench/summarize.py` 会重新打出来。

| 数字 | 用在哪 | 出处 |
|---|---|---|
| 用时、QPS、P50 / P95 / P99、错误率、202（6 轮主压测） | 2.4、3.1、第四节、第五节 | `{broker-confirm,redis-stream}-{low-c50,c200,c500}/summary.json` 的 `main`；汇总表「登记压测」 |
| 吞吐低 13.6% / 21.4% / 20.1%，P99 多 3.6 / 123.4 / 288.4ms | 2.4、3.1、第四节、第五节 | 由上一行的 QPS 和 P99 算出 |
| 宿主机 CPU 94%–97% | 3.1、第四节 | 同上 6 个 `summary.json` 的 `cpu`；汇总表「CPU」 |
| 最终 100000 行；第一次查询离最后一个响应 159–201ms；ready 在截止后 15.1–15.3 秒 | 3.2、第四节 | 同上 6 个 `summary.json` 的 `reconcile`、`afterClose`；汇总表「截止后」 |
| 「已回 200 但还没落库」峰值 300–598、82–373 | 3.2 | 同上 6 个目录的 `monitor.csv`（每秒一行，`ok200` 减 `dbRegistrations` 取最大）；汇总表「截止后」 |
| 复制延迟 3000ms；337ms 内 kill、288ms 内禁用代理；6 秒后看从节点 | 3.3 | `leak-check/result.txt` |
| 隔离发生在第 20016–20059ms；全程 235.1–326.4ms | 3.3 | `*-drill-run{1,2,3}/failover.json` 的 `isolatedAtMsSinceMainStart`，以及 `steps`（第一步开始到最后一步结束） |
| 演练结果表（复制延迟 P50、少的去重位、Stream 未投递 / 待确认、告诉了成功、库里行数、丢的人数），预演 312 人 | 3.3、第四节、第五节 | `*-drill-*/summary.json` 的 `failover`（`replicationLagBeforeFailoverMs`、`oldMasterAtIsolation`、`lostOnFailover`）和 `reconcile`；汇总表「切主演练」 |
| 丢的人在隔离前 8–60ms 内拿到 200 | 3.3、第四节 | `redis-stream-drill-run{1,2,3}/lost-users.csv` 的 `endMsSinceMasterIsolated` |
| Lettuce 各一次 Reconnecting / Reconnected | 3.3 | `*-drill-*/app-log-counts.tsv` |
| 3 秒确认超时和重发冷却、15 秒静置期、8 个线程、排队 2000、每批 500 条、凑批最多 1 秒、200ms 起翻倍封顶 5 秒 | 第二节、第四节 | `src/main/resources/application.yml` 的 `fairdrop.registration` |
| amqp-client 默认握手 10 秒 | 2.4 | amqp-client 的默认值，`BrokerConfirmPublisher.java` 的类注释里写了 |
| 持续负载下确认延迟能到几百毫秒 | 2.4、第四节 | RabbitMQ 官方文档 [Consumer Acknowledgements and Publisher Confirms](https://www.rabbitmq.com/docs/confirms)，不是我测的 |
