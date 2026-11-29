# 登记洪峰与截止对账

要先学过：[第一版登记](10-first-registration.md)，手上有一条判阶段、判资格、INSERT 一行的同步登记；「压测」，知道 QPS、P99 和并发数各是什么意思（讲压测的那一章还没写）；[短信验证码登录](08-login.md)，知道 `UserContext` 把当前用户放在 `ThreadLocal` 里。

<callout kind="abstract" title="这一章做什么">
把第一版的同步登记改成接得住洪峰、又不丢登记的写法。照搬原版点评秒杀的做法，Lua 脚本一返回就告诉用户成功，这时登记只在 Redis 主节点的内存里，切主就会丢。这一章把确认点，也就是告诉用户成功之前登记至少要落到的地方，挪到 RabbitMQ 的磁盘上。Lua 脚本判截止和去重；RabbitMQ 把消息写了盘、回了确认，应用才回 200，没等到确认就回 202「处理中」，用户再提交时重发；消费端批量写库。截止以后先等一段固定的时间，叫静置期，队列排空了才开抽；Redis 切过主以后，有一段时间只按库里的行说成功，叫核对模式。

读完你应该能：说清原版的确认点在哪、为什么会丢；照着代码讲 publisher confirm（RabbitMQ 回给发送方的确认）、202 和重发、批量落库、开抽前检查各自防的是什么；用切主演练和压测的数字讲这个方案的效果和代价，并说得出每个数是在什么条件下测的。
</callout>

## 一、为什么不能照搬原版秒杀

### 1.1 原版点评的秒杀怎么做

一场潮玩发售开放登记两个小时，大部分人挤在开放后的头几分钟和截止前的最后几分钟。登记不扣库存，只是记一笔「我要参加这场抽签」，截止以后平台再从名单里抽出中签的人，所以这里没有抢库存的竞争。难的是另外三件事：开放和截止前后的写入洪峰要接得住；截止点在每台服务器上都要一样，否则说不清谁算截止前登记的；告诉过用户「登记成功」的人，名单里一个都不能少。最后一件最要紧，用户看到了成功、名单里却没有他，他自己发现不了，要到抽签以后才会暴露，这是公平问题，比接口慢严重得多。

[第一版登记](10-first-registration.md)用的是最直接的写法：判这场发售是不是在登记中，判这个人有没有实名，然后往 `fd_registration` 里 INSERT 一行，靠 `(drop_id, user_id)` 唯一索引挡住同一个人的第二次登记。平时这样写没有问题，可是每个请求都要等 MySQL 把这一行写进去才能返回，开放后头几分钟涌进来多少请求，库就要接多少次写入，库前面没有任何东西替它缓一缓。这个做法没有单独压过，说不出它在多少 QPS 开始扛不住。不过写入的高峰会原样压到库上，这一点从结构上就看得出来。

要接住洪峰，常见的做法是先让 Redis 接住，写库挪到后台慢慢做。黑马点评（hm-dianping）的秒杀就是这么做的，核心就一句话：在一个 Lua 脚本里判库存和一人一单，判完用 `XADD` 把订单写进 Redis 的 Stream，脚本一返回就告诉用户下单成功。Stream 是 Redis 自带的一种消息队列，消费者再从里面把订单读出来写库。

### 1.2 搬到登记上的三个问题

把这个做法搬到登记上，有下面三个问题。

**问题1：告诉用户成功时，登记只在 Redis 主节点的内存里**

要看清它为什么会丢，先要知道 Redis 的主从复制是怎么工作的。

生产环境的 Redis 一般是一主一从或者一主多从。写命令都发给**主节点**，主节点执行完马上回复客户端，然后把这条写命令发给**从节点**，从节点照着执行一遍，数据就和主节点一样了。主节点回复客户端的时候不等从节点收到，这叫**异步复制**。网络正常时从节点只落后几毫秒，网络一卡，落后的时间就会拉长。主节点宕机以后，运维或者 Redis Sentinel 会把一个从节点提升成新的主节点，这个过程叫**切主**。那些主节点已经执行、还没送到从节点的写命令，新主上就没有了。

照搬原版的做法，切主时会出现下面这种情况。图里先看正常时，再看切主以后，注意 ③ 是异步的，④ 没有送到：

![左边是正常时，应用写主节点，主节点马上回复，再异步复制给从节点；右边是切主以后，旧主宕机，没复制出去的去重位和 Stream 消息丢了，应用改连由从节点升上来的新主。](../figures/12-replication.png)

*Redis 主节点执行完写命令马上回复，复制随后才送到从节点；主节点带着没送出去的写入宕机，从节点升成新主，这些写入在新主上就没有了。*

用户拿到 200 时，这条登记只在旧主的内存里。复制还没送到从节点旧主就没了，消费者在新主上再也读不到这条 Stream 记录，名单里也就没有这个人。

这个问题有演练的数字。这个项目把原版的做法保留成了**对照组**（`REDIS_STREAM`），做过切主演练：在一台 Apple M1 Pro 笔记本上，10 万个不同用户各登记一次、并发 200，给 Redis 的复制链路加 1 秒延迟，在主轮第 20 秒切主，一共做 3 次，完整的条件和步骤在 4.1、4.2。

切主时新主上少掉的，除了 Stream 里的登记，还有记着「这个人登记过」的那些位，这个项目叫它们去重位，3.1 节细讲。

<callout kind="predict" title="对照组第 2 次演练，新主上少了 2001 个去重位，收到 200 却不在名单里的有几人">
- [ ] 2001 人，少了几个去重位就丢几个人
- [x] 113 人
- [ ] 0 人，消费者早把 Stream 里的登记读走了

丢掉的登记只是旧主 Stream 里还没投递给消费者的那一部分，第 2 次演练切主那一刻是 113 条；已经被消费者读走的照常落了库。少了去重位的人里，只有这些人的登记真的丢了。4.2 节有三次演练的完整数字，组件里也能回放。
</callout>

对照组 3 次分别有 20、113、23 人收到了「登记成功」，名单里却没有他们。

这 3 次演练时，主从两个 Redis 都开着 AOF（一种把写命令记到磁盘上的持久化方式），照样丢了，4.2 讲为什么。

**问题2：截止点在每台实例上不一样**

第一版登记用应用自己的 `Clock` 判「现在过没过截止时间」，原版秒杀也是在 Lua 外面用应用本机的 `LocalDateTime.now()` 判时间窗，判完到执行 Lua 之间还隔着一次查库。部署两台实例时，两台机器的时钟可能差几百毫秒，同一时刻到达的两个请求，一个被判成截止前，另一个被判成截止后，「谁算截止前登记的」就没有统一的答案。

**问题3：截止以后不知道什么时候能开抽**

原版秒杀是先到先得，下单成功就结束了，没有截止以后统一抽签这一步。登记截止的那一刻，队列里可能还排着截止前受理的登记，它们也要进名单，所以截止以后还要判断这些登记是不是都落了库，才能开抽。

对面试来说，这三个问题面试官都很喜欢问：Redis 切主了，已经告诉成功的登记会不会丢；多台机器的时钟不一样，截止点怎么统一；截止的时候队列里还有消息，什么时候能开抽。

这一章的每个改动都有演练或者测试的数字，被问到「这个数是哪来的」，要能讲出机器、并发和跑了几次。

## 二、方案对比

### 2.1 原版

原版的确认点是 Redis 主节点的内存：Lua 脚本里去重加 `XADD`，脚本返回就算成功，消费者再用 `XREADGROUP` 从 Stream 里读出来写库，问题1 那张图就是它切主时的样子。这个项目里它就是对照组 `REDIS_STREAM`，和优化后的做法共用同一个 `register.lua`，靠一个配置项切换。

### 2.2 什么时候告诉用户登记成功

返回「登记成功」之前，这条登记至少要落到哪里？我们把这个位置叫**确认点**。原版秒杀的确认点是 Redis 主节点的内存，能选的做法大致有四种。下面这张图把四个位置排在一条轴上，看原版和这个项目各在哪里回成功：

![从左到右四个位置：Redis 主节点内存、Redis 从节点内存、RabbitMQ 磁盘、MySQL。原版秒杀在第一个位置回成功，切主时会丢；这个项目在 RabbitMQ 写盘以后回成功；WAIT 和同步写库两格画成虚线框，标着「没实现」；同步写库这一格标得不对，这个模式已经实现（配置值 SYNC_DB），只是没有压过。](../figures/12-confirm-point.png)

*返回「登记成功」之前，登记至少要落到哪里：原版秒杀在 Redis 主节点的内存里就回成功，这个项目等 RabbitMQ 写盘以后才回。*

表里会用到 `WAIT`，它是 Redis 的一个命令，执行它的连接会一直等到前面的写命令被指定个数的从节点收到（或者等到超时）才返回。

四种做法放进一张表比较：

| 做法 | 什么时候说成功 | 好处 | 代价 | 项目里有没有 |
|---|---|---|---|---|
| Redis 受理就算成功 | Lua 里去重加 `XADD`，脚本返回就算 | 最快，就是原版秒杀的做法 | 用户看到成功时登记只在主节点内存里，主节点带着没复制出去的数据宕机，切主后就没了 | 有，对照组 `REDIS_STREAM` |
| 同步写库 | INSERT 返回才算 | 回成功时已经在库里 | 写入洪峰全压在 MySQL 上 | 有，`SYNC_DB`；没有压过 |
| Redis 加 `WAIT` | Lua 去重以后执行 `WAIT`，至少一个从节点收到才算 | 延迟增加不多，至少一个从节点收到了才回成功 | `WAIT` 只说明从节点收到了，不保证切主不丢（见 3.7「没有采用的做法」）；从节点也只在内存里，整组掉电还是会丢；之后发 MQ 失败时 Redis 里有、MQ 里没有，要另做补偿 | 没写，没测 |
| 等 RabbitMQ 确认（选这个） | Lua 去重，发一条持久化消息，RabbitMQ 写盘以后回确认才算；没等到确认回 202 | 确认点在磁盘上，写库照样在后台批量做 | 延迟更高、吞吐更低，多出一个「202 处理中」要处理 | 有，默认 `BROKER_CONFIRM` |

第一种、第二种和第四种都写了代码，靠一个配置项切换，第二种的配置值是 `SYNC_DB`；压测和切主演练比的是第一种和第四种。第二种写了、没有压，第三种没有写、也没有压，表里它们的好处和代价是按原理推的。配置在 `src/main/resources/application.yml` 的 `fairdrop.registration` 下：

```yaml
    # BROKER_CONFIRM（默认，broker 确认落盘才算成功）/ REDIS_STREAM（对照组，Redis 受理即成功）
    ack-mode: BROKER_CONFIRM
    confirm-timeout: 3s
```

选第四种，是因为对登记来说，用户多等几百毫秒还能接受，名单里漏掉一个已经被告知成功的人，事后却没有办法补救。

### 2.3 优化

**RabbitMQ** 是一个单独运行的消息队列服务，文档里把这个服务进程叫 broker。应用把消息发给 broker 上的一个**交换机**（exchange），交换机按消息带的路由键把它放进绑定在自己上面的**队列**，消费者再从队列里取。这个项目里交换机和队列都叫 `fairdrop.registration`。队列声明成持久的（durable），消息标成持久化的（persistent），broker 就会把消息写到磁盘上，broker 重启以后消息还在。

选了第四种以后，一次登记要经过下面这些组件，看应用和 RabbitMQ 之间那一来一回：

![用户把登记发给应用里的 RegistrationController；RegistrationService 在 Redis 上执行 register.lua；发送线程池把持久化消息发给 RabbitMQ，RabbitMQ 写盘后回确认，应用才回 200 或 202；RabbitMQ 把消息投递给批量消费者，消费者用多行 INSERT 写进 MySQL。](../figures/12-architecture.png)

*一次登记经过的组件：应用里的 RegistrationController、RegistrationService、发送线程池和批量消费者，Redis 上的 register.lua，RabbitMQ 的持久化队列，最后是 MySQL。*

这些组件按什么顺序走、每一步回什么，在下面的组件里一步步看。默认是正常的一条路，开始播放之前可以先猜这次登记回什么状态码；下拉框还能换成确认超时、拿到 202 以后再提交、换款式和核对模式，后面几节讲到哪种情况就给哪条路的链接。

:::widget widgets/12-registration-flow.html height=820

[正常的一条路走到最后](#widget:12-registration-flow?path=ok&step=end)能看到，200 是在 RabbitMQ 回确认以后才返回的，写进 MySQL 是之后的事。请求线程只负责判断和交接；发送线程把消息写进连接就去做下一件事，确认回来时由回调完成结果，没有哪个线程停在那里等确认。

拆开看是这几块，每一块在第三节里单独讲：

- Lua 脚本判截止和去重，截止用 Redis 的时钟（3.1）；
- 发一条持久化消息，RabbitMQ 写盘以后回确认，才告诉用户成功（3.2）；请求线程和发送线程都不陪着等确认，确认回来时由回调接着处理（3.3）；
- 3 秒内没等到确认回 202，用户再提交时按首次受理的款式重发（3.4）；
- 消费者一批一条 INSERT，提交以后才回 RabbitMQ 一个 ack（3.5）；
- 截止以后过了静置期、队列排空才能开抽（3.6）；
- Redis 切主以后进核对模式，只按库里的行说成功（3.7）。

### 2.4 优化项比较

表里有几个词第三节才细讲，先各说一句：

- 首次受理记录：Redis 里记着这个人第一次被受理时选的款式和时间（3.1）；
- 被退回：消息到了交换机，却没有队列接它，broker 把它退回给发送方（3.2）；
- 重发冷却：同一个人在一个确认超时（默认 3 秒）里最多发一条消息（3.4）；
- 死信队列：放消费者自动处理不了、要人来看的消息（3.5）；
- 静置期：截止以后再等的一段固定时间，默认 15 秒（3.6）；
- 核对模式：Redis 切过主以后，只按库里的行说成功的那段时间（3.7）。

| 优化项 | 原版点评 | 优化后 | 效果 |
|---|---|---|---|
| 确认点 | Redis 主节点的内存，脚本返回就算成功 | RabbitMQ 把持久化消息写盘以后回确认，才算成功 | 切主演练（4.2）：对照组 20、113、23 人提示成功却不在名单里，优化后 3 次都是 0 |
| 截止判定 | 应用本机的时钟，在 Lua 外面判 | Lua 脚本里用 Redis 的 `TIME` 判 | 所有实例看同一个钟；没测 |
| 没等到确认 | 没有这种情况，脚本返回就算成功 | 回 202「处理中」，用户再提交时先查库，库里没有就按首次受理的款式重发 | 有集成测试：消息被退回时回 202，过了重发冷却再提交拿到 200 并落库 |
| 截止以后 | 没有这一步，先到先得不抽签 | 过 15 秒静置期、主队列和死信队列都排空，开抽前检查才通过 | 压测 6 轮（4.1、4.6）：开抽前检查都在截止后 15.1–15.3 秒通过，库里每轮正好 100000 行 |
| 切主以后换款式 | 不处理 | 核对模式：脚本发现 Redis 换了进程，只按库里的行说成功 | 切主演练（4.3）：加核对模式之前 1795 人拿到错误的 200，加了之后 3 次都是 0；对照组 1 次，313 人 |
| 代价 | 不等确认 | 每次登记多等一次 broker 确认 | 并发 200 的四组对比（4.4、4.5）：吞吐比对照组低 12.6%–21.4%，P99 多 42.3–123.4ms |

效果一列里的对照组，是这个项目照原版的确认点保留下来的 `REDIS_STREAM` 模式。

## 三、详细设计

### 3.1 用 Lua 脚本判截止和去重

#### 设计目的

对应问题2，再加上去重：所有实例用同一个钟判截止，截止时间那一毫秒起一律不收；同一个人同时提交两次，只受理一次；被拒绝的请求不占去重位。

#### 为什么放进一个 Lua 脚本

先看去重。最容易想到的写法是两条命令：先查这个人登记过没有，没有再记下来。同一个人连点两下、两个请求同时到达时，两条「查」可能都先执行，都看到「没登记过」，两条「记」再先后执行，这个人就被当成新登记处理了两次。要让「查」和「记」之间插不进别的请求，就要把它们放进一个 Lua 脚本。

Redis 执行命令用的是一个主线程，一次只做一件事。客户端用 `EVAL` 或 `EVALSHA` 把一段 Lua 脚本交给 Redis，Redis 会在这个线程上把整段脚本执行完，期间别的客户端的命令都在排队，所以脚本里的几条命令不会和别的请求交错，这就是常说的 Lua 脚本的**原子性**。它和数据库事务不一样的地方是没有回滚：脚本执行到一半出错，前面已经执行的写命令不会撤销。所以脚本里凡是要拒绝的分支，都在写任何东西之前就返回。

#### 为什么用 BitMap

Redis 的字符串可以按位来用，一个字符串就是一长串 0 和 1，这种用法叫 **BitMap**。`SETBIT key 偏移量 1` 把第几位设成 1，并且返回这一位原来的值。登记用 `reg:{dropId}:bitmap` 这个 BitMap，偏移量直接用用户 id（自增的、连续的编号），一个用户占一位，这一位就叫**去重位**。

选它有两个原因。一是 `SETBIT` 返回旧值，「登记过没有」和「记下这次登记」是同一条命令。二是省内存，一个用户只占一位，算一下：

- 10 万个用户 id 是 1 到 10 万时，这个 BitMap 实测是 16,448 字节（Redis 7.4.12，`MEMORY USAGE`）；
- 用户 id 到 1000 万时，要 1000 万位，除以 8 是 1,250,000 字节，也就是 1.25MB（按 1MiB = 1,048,576 字节算约 1.19MiB），这是算出来的，没有实测。

原版点评的签到功能也用 BitMap，这里换了个用法。

#### 实现

截止判断也放在同一个脚本里，用的是 Redis 自己的时钟。`src/main/resources/lua/register.lua` 开头判窗口的这一段：

```lua
local t = redis.call('TIME')
local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
local nowText = string.format('%.0f', now)

local window = redis.call('HMGET', KEYS[1], 'opensAtMs', 'closesAtMs', 'runId', 'verifySince')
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

`TIME` 返回 Redis 服务器的当前时间（秒和微秒），换算成毫秒存在 `now` 里。不管登记请求落在哪台应用实例上，脚本看的都是同一台 Redis 的钟，问题2 里「两台实例时钟不一样」就没有了。

`HMGET` 从**登记窗口** `reg:{dropId}:window` 里一次读出几个字段：开放时间 `opensAtMs`、截止时间 `closesAtMs`（都是毫秒时间戳），后面两个 `runId`、`verifySince` 只在 Redis 切过主以后才用得到（3.7）。

窗口不在时返回 `-3`，应用从数据库读出这场发售、把窗口写进 Redis 以后再执行一次。

`now >= closesAtMs` 就算截止，截止时间那一毫秒本身已经不收。这里先判窗口、再判去重，截止以后一律拒收，已经登记过的人也一样回 409。这样截止之后不会再有新消息进队列，截止以后检查「队列排空没有」才有意义。

去重的部分，`src/main/resources/lua/register.lua` 接着往下：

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
        return {1, now, tonumber(ARGV[4]), now, 1, verify}
    end
    redis.call('XADD', KEYS[5], '*',
        'dropId', ARGV[3], 'userId', ARGV[1], 'skuId', ARGV[4], 'acceptedAtMs', nowText)
    return {1, now, tonumber(ARGV[4]), now, 0, 0}
end
```

`SETBIT` 返回旧值，「登记过没有」和「记下这次登记」是同一条命令。旧值是 0 说明是新登记，这时同一个脚本里再记一笔**首次受理记录**：`reg:{dropId}:first` 这个 Hash 里，字段是用户 id，值是「款式 id:受理时间」。去重位只能说明这个人被受理过，说明不了他选的是哪个款式，以后重发消息、回显「你已经登记过」时，款式和时间都从这里取，不用后来请求里带的。

`broker` 为真时（`BROKER_CONFIRM` 模式），脚本还会设一个重发冷却的 key，限制同一个人在短时间里重复发消息，3.4 细讲。对照组则在这里直接 `XADD`，这就是原版的做法。

旧值是 1 的话，脚本拿这次请求的款式和首次受理记录比：不一样返回 `-4`，应用回 409 `REGISTRATION_SKU_LOCKED`，款式在第一次受理时就定了，不能换；一样返回 `0`，表示已经受理过。

几个 key 的名字里都有 `{dropId}`，花括号里的部分叫 **hash tag**。以后 Redis 换成 Cluster（数据按 key 分散到多个节点上），Cluster 只拿花括号里的内容算这个 key 放在哪个槽位，同一场发售的 key 就一定在同一个节点上。Cluster 要求一个脚本碰到的 key 都在同一个槽位，这样写脚本才能照常执行。对照组多带一个所有发售共用的 `reg:stream`，在 Cluster 下会报 CROSSSLOT 错误，所以对照组只按单机 Redis 用，原版秒杀的脚本也有这个问题。

整个脚本的返回值是这几种，按脚本里判断的先后排：

| 返回 | 什么情况 | 接下来 |
|---|---|---|
| `-3` | 登记窗口不在 Redis 里 | 应用从库里读出这场发售，预热窗口以后再执行一次 |
| `-1` | 早于开放时间 | 409，登记还没开始 |
| `-2` | 不早于截止时间 | 409，登记已截止 |
| `1` | `SETBIT` 返回的旧值是 0，新登记 | 脚本里记首次受理、设重发冷却，应用发消息等确认（3.2）；对照组在脚本里直接 `XADD` |
| `-4` | 旧值是 1，款式和首次受理不一样 | 409，不能换款式 |
| `0` | 旧值是 1，款式一样 | 脚本里抢重发冷却，应用先查库再回答（3.4） |

拒绝的三个分支都在 `SETBIT` 之前返回，所以截止以后的请求和没开始时的请求不会占到去重位。

外壳的资格规则（潮玩要求完成实名）在执行脚本之前判，不合格直接 403，不合格的人也不会占到去重位。

#### 窗口预热和降级

窗口有三条路进 Redis：

- 应用启动时，`RegistrationWindowWarmer` 把已发布、还没截止的发售写进去；
- 管理员发布一场发售之后，`AdminDropService` 也写一次；
- 两处都漏了的，第一次有人登记时脚本返回 `-3`，再从库里补上。

[发售和款式的管理](07-drop-admin.md)那一章写发布接口时没有第二条，现在要补上。`src/main/java/com/fairdrop/drop/AdminDropService.java` 里，发布的事务提交以后调用的是这个方法：

```java
    private void warmRegistrationWindow(Drop drop) {
        try {
            gate.warm(drop);
        } catch (RuntimeException e) {
            log.warn("发布后预热登记窗口失败，改为首次登记时再预热：dropId={} {}", drop.getId(), e.toString());
        }
    }
```

它放在事务提交之后，因为 Redis 不归数据库事务管，事务回滚了，写进 Redis 的窗口也撤不回来。写失败也不让发布失败：库里已经是已发布了，第一次有人登记时还会再补。

#### 优化描述话术

原版秒杀在 Lua 外面用应用本机的时钟判时间窗，部署两台实例时，两台机器的时钟差几百毫秒，谁算截止前登记的就说不清。我把截止判断和去重放进同一个 Lua 脚本。脚本开头用 Redis 的 `TIME` 取时间，所有实例看同一个钟，截止时间那一毫秒起一律 409。去重用 BitMap，偏移量就是用户 id；`SETBIT` 返回旧值，「登记过没有」和「记下这次登记」是同一条命令，同一个人连点两下也只受理一次。拒绝的分支都在写任何东西之前返回，截止以后的请求不会占到去重位。10 万个用户的 BitMap 在 Redis 7.4.12 上实测是 16,448 字节。

新登记时，脚本里还会记一笔首次受理的款式和时间，以后重发、回显都用这一份，所以登记以后换款式会被 409 拦下。

### 3.2 等 RabbitMQ 确认收下

#### 设计目的

对应问题1：把确认点从 Redis 主节点的内存挪到 RabbitMQ 的磁盘上，broker 回确认之前不告诉用户成功。为什么选这个做法，见 2.2 那张表。

#### 实现

应用调用发送消息的方法时，方法返回只说明消息写进了本机的网络连接，broker 收没收到、有没有写盘，应用并不知道。**publisher confirm** 是 RabbitMQ 给发送方的回执：打开它以后，broker 对每条消息都会回一个 `basic.ack`（收下了）或者 `basic.nack`（没收下）。项目在 `application.yml` 里用 `spring.rabbitmq.publisher-confirm-type: correlated` 打开它，代码里每条消息带一个 `CorrelationData`，回执到了，它的 future 就完成。

回执什么时候到，RabbitMQ 官方文档（[Consumer Acknowledgements and Publisher Confirms](https://www.rabbitmq.com/docs/confirms)）写了：持久化消息进持久化队列时，broker 要把消息写到磁盘以后才回 `basic.ack`。

写磁盘慢在 `fsync`。操作系统一般先把数据放在内存里的缓冲区，要调用 `fsync` 才真正落到磁盘上。所以 broker 每隔一段时间（几百毫秒）攒一批消息，一起 `fsync`。文档因此写明，持续负载下确认的延迟可以到几百毫秒，并建议发送方异步处理确认，不要发一条等一条。

还有一种情况要单独处理。消息到了交换机，却没有任何队列和它的路由键绑定，这种消息叫不可路由的消息，broker 默认直接丢掉。发送时带上 **mandatory** 标记（项目里配的是 `spring.rabbitmq.template.mandatory: true`），broker 会先用 `basic.return` 把它退回给发送方。文档里写了，不可路由的消息 broker 照样会回确认，带了 mandatory 的话是先发 `basic.return`，再发 `basic.ack`。所以只看 ack 的话，「根本没进队列」会被当成成功。

所以「确认成功」要同时满足三条：在截止时刻之前收到回执；回执是 ack；消息没有被退回。这里的截止时刻是每次登记自己的确认期限，脚本返回那一刻加上 `confirm-timeout`（默认 3 秒），3.3 细讲，和登记的截止时间是两回事。

`src/main/java/com/fairdrop/registration/broker/BrokerConfirmPublisher.java` 里把回执翻译成结果的方法：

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

先看有没有出错，再看有没有被退回，最后才看是不是 ack，顺序不能反。截止时刻那一条由发送消息的 `publish` 方法管。

#### 降级

等确认出错、消息被退回、broker 回 nack、截止时刻之前没收到回执，这几种都按「没等到确认」处理，用户拿到的是 202「处理中」，不会说成功，[组件里看确认超时那条路](#widget:12-registration-flow?path=timeout&step=end)。202 以后怎么办见 3.4。

#### 优化描述话术

原版的确认点是 Redis 主节点的内存，主从又是异步复制，切主就会丢掉已经告诉成功的登记。我把确认点挪到了 RabbitMQ 的磁盘上：队列声明成持久的、消息标成持久化的，打开 publisher confirm，broker 把消息写盘以后回 ack，我才返回 200。这里有个坑，路由不到任何队列的消息 broker 照样回 ack，所以我同时打开 mandatory，判断时先看有没有出错、再看有没有被退回、最后看是不是 ack。截止时刻之前没收到回执、被退回、回了 nack，都回 202，不说成功。

效果是切主演练（10 万人、并发 200、复制延迟 1 秒、各 3 次）里，对照组分别有 20、113、23 人收到成功却不在名单里，这个做法 3 次都是 0。代价是每次登记多等一次 broker 确认，RabbitMQ 文档写了持续负载下确认能到几百毫秒。

### 3.3 请求线程和发送线程池

#### 设计目的

确认可能要几百毫秒，这段时间不能让处理请求的线程干等。Spring Boot 默认的 Tomcat 最多有 200 个工作线程，每个 HTTP 请求从进来到写完响应都占着一个。线程都卡在等确认上，洪峰里很快就没有空闲线程了，连不碰 MQ 的接口也会跟着排队。

#### 实现

**CompletableFuture** 是 Java 里表示「一个以后才会有的结果」的对象。Controller 的方法直接返回它，Spring MVC 就把这个请求转成异步请求：请求线程马上还给 Tomcat，等 future 完成了，再拿结果写响应。`src/main/java/com/fairdrop/registration/RegistrationController.java`：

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

`registrationService.register` 返回的 future 在确认回来时完成，`thenApply` 再把结果转成 HTTP 响应：成功是 200，没等到确认是 202。

注释里那句要注意。当前用户存在 `UserContext` 的 `ThreadLocal` 里，只有请求线程上有。确认回调跑在别的线程上，在那里取会取不到，所以 `userId` 要在请求线程上先取出来传进去。

`ThreadLocal` 还有一处要跟着改。短信验证码登录那一章，`TokenRefreshInterceptor` 在 `afterCompletion` 里清掉 `UserContext`。异步请求不一样：处理方法一返回 future，请求线程就还回去了，这时 Spring 在这条线程上调的是 `afterConcurrentHandlingStarted`，`afterCompletion` 这一次不调。这里不清的话，这条线程接的下一个请求会带着上一个人的身份。`src/main/java/com/fairdrop/auth/TokenRefreshInterceptor.java`：

```java
    @Override
    public void afterConcurrentHandlingStarted(HttpServletRequest request, HttpServletResponse response,
                                               Object handler) {
        UserContext.clear();
    }
```

结果出来以后，Spring 会把这个请求再分派一次（`DispatcherType.ASYNC`）来写响应，那一次 `preHandle` 直接放行、不再查 token，因为登录态在第一次分派时已经判过了。

#### 发送也交给线程池

发送本身也要挪出请求线程。Spring AMQP 的 `CachingConnectionFactory` 是在一把锁里新建连接的。broker 断了、新连接的握手又迟迟不回时，并发的请求都在这把锁上排队，每个都要耗完 amqp-client 默认 10 秒的握手超时，Tomcat 的线程又被一起占住了。所以发送交给一个有界线程池，默认 8 个线程、最多排队 2000 个任务，都满了直接回 202。`src/main/java/com/fairdrop/registration/broker/BrokerConfirmPublisher.java` 里的 `publish`：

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

`deadlineNanos` 是这次请求的截止时刻，就是 3.2 说的确认期限。它由 `RegistrationService` 在脚本返回的那一刻算好传进来，在 `src/main/java/com/fairdrop/registration/RegistrationService.java` 里是这一行：

```java
        long deadlineNanos = accepted.answeredAtNanos() + confirmTimeoutNanos;
```

也就是 `register.lua` 返回的那一刻加上 `confirm-timeout`（默认 3 秒）。在线程池里排队、建连接、握手、等确认，都算在这 3 秒里。

`completeOnTimeout` 让 future 到点自己以「没等到确认」完成，之后才回来的确认改不了已经给出去的结果。

计时用的是本机的 `System.nanoTime()`，它只会往前走，不受系统时间被调整的影响；这里也不拿 Redis 时间和本机时间相减，免得两台机器的时钟偏差变成超时。

#### 降级

有三种情况不发消息，直接按「没等到确认」处理，用户拿到 202：

- 发送线程池的 8 个线程都在忙，2000 个排队的位置也满了；
- broker 内存或磁盘到了水位时，会通知发消息的连接「你被阻塞了」（`connection.blocked`），代码收到这个通知以后记下原因，就是 `publish` 开头判的 `blockedReason`，新的登记不再往这条连接里写；
- 发送线程在把消息写进连接之前会再看一次截止时刻，已经过了就不发。

最后一条让一条登记消息最晚也就在「登记截止 + 3 秒」之前发出去。

#### 优化描述话术

等确认可能要几百毫秒，要是让 Tomcat 的工作线程陪着等，洪峰里 200 个线程很快就占满了，连不碰 MQ 的接口也要排队。我让接口直接返回 `CompletableFuture`，请求线程判完、交接完就还给 Tomcat，确认回来以后再写响应。当前用户要在请求线程上先取出来，异步请求还要在 `afterConcurrentHandlingStarted` 里清掉 `ThreadLocal`，不然下一个请求会带着上一个人的身份。

发送也交给一个 8 个线程、最多排队 2000 个任务的池子，因为 broker 断了的时候，`CachingConnectionFactory` 在一把锁里建连接，并发的请求会在锁上排队，每个都要耗完 10 秒的握手超时。每个请求从脚本返回那一刻起算 3 秒，排队、建连接、等确认都算在里面，到点就回 202；线程池满了、连接被 broker 阻塞，也直接回 202。

### 3.4 202 和重发

#### 设计目的

没等到确认的登记，要让用户查得到状态、能再提交，而且再提交不能换来一个错误的「登记成功」。

202 只说明「这次没拿到 broker 的确认」，登记的结果还没定。消息可能已经进了队列，过一会儿会落库；也可能根本没进去，比如被退回了、连不上 broker、线程池满了。服务端日志里能分清是哪一种，用户看到的都是 202 和「处理中，请稍后查看」。

前端拿到 202 以后，用 `GET /api/drops/{dropId}/registrations/me` 查自己的登记。这个接口先查库，回三种状态：

- 库里有这一行：`REGISTERED`；
- 库里没有、去重位在：`PROCESSING`，表示在路上，或者上次没确认上；
- 两样都没有：`NOT_REGISTERED`。

#### 重试时去重位已经在

麻烦在于去重位是在 Lua 里先写的，确认是后来才回来的。确认失败的时候，去重位已经是 1，消息却不在队列里。用户再点一次登记，脚本一看去重位已经在，如果这时直接回「你已经登记过」，他就再也进不了名单了：Redis 说他登记过，库里没有他。所以去重位已经在的时候，要先查库再回答。`src/main/java/com/fairdrop/registration/RegistrationService.java`：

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

对照组保持原版的做法，直接回已登记。它的去重位和 `XADD` 是在同一个脚本里一起写的，不会出现「有位没消息」（切主时位和消息一起丢）。

`BROKER_CONFIRM` 下分三种情况：

- 库里有行：回「已登记」，款式和时间取库里的；
- 库里没有、还在冷却期里：回 202，不重发；
- 库里没有、冷却已经过了：按首次受理的款式和时间重发一次，再等确认，拿到了就是 200。

重发是安全的，同一个人的重复消息到了库里，会被 `(drop_id, user_id)` 唯一索引吸收掉。

那能不能在没等到确认的时候，干脆把这个人的去重位和首次受理记录删掉，回一个失败，让他从头登记？这个项目没有这样做，代码里也没有撤掉去重位的地方，因为没等到确认，消息不一定没进队列。集成测试 `confirmTimeout_returns202_andTheMessageMayStillLand` 测的就是这种情况：用 Toxiproxy 让 broker 的确认晚 3 秒才回到应用，超过了测试配置里 1.5 秒的 `confirm-timeout`，用户拿到 202。消息其实早就写了盘，消费者照样把它写进了库，他再提交拿到的是「已登记」。

要是在回 202 的时候撤了位，这个人再提交就会被脚本当成新登记。后面会怎样是照着代码推的，没有测：

- 他换了款式：脚本按这一次重新记首次受理，新消息确认以后告诉他新款式登记成功；库里留下的却是先落库的旧款式，新的那条被唯一索引吸收；
- 他没换款式：回显的受理时间是这一次的，库里是第一次的；
- 他被告知失败以后没再提交：他以为自己没登记上，名单里其实有他。

所以去重位和首次受理记录写下以后就一直留着，没等到确认一律回 202「处理中」，进没进名单看库里有没有这一行。

防「发不出去」还有一种常见做法，叫本地消息表。业务数据和「要发的这条消息」在同一个本地数据库事务里写进库；再由一个转发任务把表里还没发出去的消息发到 MQ，等到 broker 确认才标成已发，没发成就下次再扫。这个项目给到期关单、递补这些还没做的功能设计了这样一张表 `fd_outbox`（`docs/database.md`）。`docs/architecture.md` 里它所在的 `outbox` 包标着「计划中」，库表定义 `src/main/resources/db/schema.sql` 里还没有它。

登记没有用它。登记的受理是在 Redis 的 Lua 脚本里做的，请求路径上没有一个数据库事务能把「受理」和「要发的消息」一起提交。要用它，每次登记都得先在请求线程里写一次库，写库的洪峰又回到了 MySQL 上。

这里「发不出去」由 202、不撤去重位、用户再提交时按首次受理的内容重发来接住。代价也要说清：拿到 202、消息又确实没进队列的人，截止前不再提交，就不会被补上，3.8 第一项说的截止前最后几秒那一批就是这种人。本地消息表由转发任务自己补发，不用等用户再点。

#### 重发冷却

重发还要限频。队列积压时，库里没有这一行的时间会拉长，不限的话，同一个人每点一次就多一条持久化消息，正好在最需要削峰的时候放大了写入。所以同一个人在一个 `confirm-timeout` 里最多发一条消息，这叫**重发冷却**。新登记时脚本用 `SET ... PX` 设上冷却 key，冷却从第一次发送就开始；去重位已经在时，`src/main/resources/lua/register.lua` 最后这一段去抢冷却：

```lua
-- 款式一样：拿到冷却才让应用重发。冷却期内说明上一条（首次或上一次重发）可能还在等确认，
-- 或者已经确认、在队列里排着；这时再发一条只会加重积压
local permit = 0
if broker and redis.call('SET', KEYS[4], '1', 'NX', 'PX', ARGV[5]) then
    permit = 1
end
return {0, now, tonumber(firstSku), firstAt, permit, verify}
```

`SET key 值 NX PX 毫秒数` 的意思是：这个 key 不存在才设上，并且到点自动过期；设上了返回 OK，key 已经在就什么都不做。抢到了，`permit` 是 1，应用才重发。

<callout kind="question" title="为什么重发要用第一次的款式，不用这次请求里的？">
唯一索引留下的是先落库的那一条。假设用户先选 A 款，消息还在队列里排着，他又改选 B 款提交。如果重发带的是 B，确认以后告诉他「登记成功 B」，库里留下的却是先到的 A。所以款式在首次受理时就定了，重发、回显都用首次受理记录，这次请求换了款式一律 409 `REGISTRATION_SKU_LOCKED`，不说成功。
</callout>

换了款式的请求在脚本里就被拦下，不查库，也不发消息，[组件里看换款式那条路](#widget:12-registration-flow?path=sku&step=end)。

#### 怎么验证

这条链路有集成测试。`src/test/java/com/fairdrop/registration/RegistrationIntegrationTest.java` 里临时解绑主队列，交换机还在、绑定没了，消息就成了不可路由的，broker 退回它，然后照样回 ack：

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

第一次登记拿到 202，去重位已经写了，库里没有这一行，这就是「去重位先写、确认后到」的情况。过了冷却期再登记一次，走的是「去重位已经在、查库没有、重发、等确认」，拿到 200，随后落库。组件里[去重位在、库里没行的那条路](#widget:12-registration-flow?path=resend&step=end)就是照这个测试画的。

#### 优化描述话术

去重位是在 Lua 里先写的，确认是后来才回来的，确认失败的时候去重位已经在、消息却不在队列里。这时用户再点一次，要是直接回「你已经登记过」，他就再也进不了名单了。所以我在去重位已经在的时候先查库：库里有才算已登记；库里没有、冷却也过了，就按第一次受理的款式和时间重发一次，等确认，拿到了就是 200。重发冷却和确认超时一样长，3 秒，防止积压时一个人点一次就多一条消息。重复的消息到了库里被唯一索引吸收，所以重发是安全的。

这条链路有集成测试：临时解绑主队列让消息被退回，断言第一次 202、去重位在、库里没有，过了冷却再提交是 200 并且落库。

### 3.5 消费端批量落库

#### 设计目的

消费者从队列里取走一条消息，处理完要回给 RabbitMQ 一个 **ack**，RabbitMQ 收到才把这条消息删掉。这个 ack 是消费者回给 RabbitMQ 的；3.2 的 `basic.ack` 是 RabbitMQ 回给发送方的，名字一样，是两回事。消费者断开时还没 ack 的消息，RabbitMQ 会重新投递。要是先回 ack 再写库，写库失败时消息已经没了，所以这里等 INSERT 返回之后才回 ack。

这个项目的消费者用手动 ack 模式，每批最多 500 条，凑一批最多等 1 秒。

#### 实现

一批消息用一条多行 INSERT 写进去。`src/main/java/com/fairdrop/registration/RegistrationMapper.java`：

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

#### 为什么这样写 INSERT

这条 SQL 是比过几种写法以后定下来的：

| 写法 | 问题 | 用不用 |
|---|---|---|
| MyBatis-Plus 的 `saveBatch` | 一条一条 INSERT，遇到一条重复就整批失败 | 不用 |
| `INSERT IGNORE` | 能跳过重复，但会把「列不能为空」「数据被截断」这类数据本身有问题的错误也降成警告，悄悄写进默认值 | 不用 |
| `ON DUPLICATE KEY UPDATE id = id`（常见的写法） | 同一批里可能有同一个人的两条消息（重发就会这样），第二条撞上的是这条语句刚插入的那一行，再给自增列赋值，MySQL 会让整批报错 | 不用 |
| `ON DUPLICATE KEY UPDATE user_id = user_id` | 只吞掉重复键，别的错误照常抛出来 | 用 |

#### 提交以后才 ack

一条语句在 InnoDB 里是原子的，连接又是自动提交，所以方法返回时这批消息对应的行已经提交了，这时再 ack。`src/main/java/com/fairdrop/registration/broker/RegistrationBatchListener.java`：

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

`basicNack(tag, false, false)` 是拒绝这一条、不放回原队列。主队列声明时配了死信交换机，被这样拒绝的消息会转进 `fairdrop.registration.dlq`，这个队列叫**死信队列**，放的是自动处理不了、要人来看的消息。

剩下成功的那些用一次 `basicAck` 确认，第二个参数 `true` 表示确认到这个编号为止的所有消息，不用一条一条 ack。

#### 写库失败怎么办

写库失败分两类，处理方法完全不同：

| 错误 | 怎么处理 | 为什么 |
|---|---|---|
| 数据类错误（`DataIntegrityViolationException`） | 逐条重写，只有坏的那几行 nack 进死信 | 可能就是某几行数据坏了 |
| 其他所有错误：连不上、超时、死锁、库只读、磁盘满 | 整批退避重试，200ms 起每次翻倍，最长 5 秒一次，不进死信 | 和是哪一行无关，库好了自己就写进去了 |

其他错误整批原地重试，不进死信，因为进死信的登记都是 broker 已经确认过、用户已经看到「登记成功」的，死信现在只能人工处理，卡住的消息却会在库恢复以后自己落库。消费端处理一批的流程：

1. 收到一批消息，最多 500 条；解析不了的单独 nack，进死信；
2. 能解析的拼成一条多行 INSERT；
3. 写库成功，`basicAck` 一次确认到这批里最大的编号；
4. 数据类错误，逐条重写，坏行 nack 进死信，其余 ack；
5. 其他错误，退避等待（200ms 起翻倍，最长 5 秒），再回到第 2 步。

只有数据本身坏了才进死信；库整体写不进去时整批原地重试，这期间消息一直是未确认的，开抽前检查也一直不会通过。

#### 优化描述话术

消费端我用手动 ack，每批最多 500 条、凑一批最多等 1 秒，一批用一条多行 INSERT 写进去，提交以后才 ack，写库失败时消息还在队列里。重复的消息靠 `(drop_id, user_id)` 唯一索引吸收，SQL 写的是 `ON DUPLICATE KEY UPDATE user_id = user_id`。没用 `INSERT IGNORE`，因为它会把数据本身有问题的错误也降成警告；也没用常见的 `id = id`，同一批里有同一个人两条消息时，它会让整批报错。

写库失败分两类：数据类错误逐条重写，只把坏的那几行送进死信；连不上、超时、库只读这类错误整批退避重试，不进死信，因为这些都是已经告诉用户成功的登记，库恢复以后会自己落库。压测的 6 轮每轮库里正好 100000 行，和收到 200 的人逐个对得上。

### 3.6 截止和开抽前检查

#### 设计目的

对应问题3，也给问题2 收个尾：截止在受理、落库、发送三处用同一个口径；截止前受理、截止时还在队列里的登记都落了库，才允许开抽。

#### 截止的口径

截止这件事在三个地方用的是同一个口径：

1. **受理时看 Redis 的时钟。** 脚本里 `redis.call('TIME')`，所有实例看同一个钟，`now >= closesAtMs` 就是截止。
2. **落库时看受理时间。** 脚本返回的 Redis 时间跟着消息一起走，落库成 `accepted_at`。是不是截止前登记的只看它；这一行什么时候写进库记在 `created_at` 里，和截止无关。
3. **发送有截止时刻。** 受理那一刻加 `confirm-timeout`，过了就不再发，所以发送最晚也就到「登记截止 + 3 秒」。

第三条有一个例外：已经写进连接缓冲区的数据收不回来。broker 阻塞连接或者网络卡住时，这部分消息可能在恢复之后才进队列，甚至晚于截止后的静置期。用户那边早就拿到了 202，但开抽前检查要是恰好在这之前通过了，这条登记就赶不上抽签。这个口子现在没有堵上。

#### 开抽前检查

截止前受理、截止时还在队列里排着的登记，也要算进名单，所以截止以后要等这些登记都落了库才能开抽。管理员调 `GET /api/admin/drops/{dropId}/draw-readiness`（要 ADMIN）做**开抽前检查**，下面几条全部满足时，响应里的 `ready` 是 `true`：

1. 按 Redis 的时钟已经过了截止时间；
2. 截止后又过了**静置期**，默认 15 秒；
3. 主队列和死信队列里，待投递的（ready）和已投递未确认的（unacked）都是 0；
4. 对照组 Stream 里没投递的、已投递未确认的、死信，也都是 0；
5. 上面这些都查得到，查不到就当没排空。

这里有两个 ready，说的是两件事：第 3 条里的 ready 是队列统计里待投递的条数，响应里的 `ready` 是这几条是不是都满足了。

下面这张图上面是这五条，下面是截止以后的时间线：最晚的消息在截止后 3 秒发出，静置期到截止后 15 秒结束。

![管理员在一道门前等，门前列着五条条件：过了截止、过了静置期、主队列和死信队列排空、对照组 Stream 排空、这些都查得到；门后是 ready 等于 true。下面一条时间线：截止，截止后 3 秒最晚的消息发出，截止后 15 秒静置期结束。](../figures/12-draw-ready.png)

*开抽前检查的五条都满足，ready 变成 true；截止前受理、截止时还在队列里的登记，要等它们落了库才能开抽。*

`src/main/java/com/fairdrop/registration/readiness/DrawReadinessRules.java` 里前几条是这样判的：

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
```

队列空了就够，是因为消费端写库提交以后才 ack。主队列和死信队列都是 0，就说明 broker 确认过的登记要么落了库，要么被唯一索引判成了重复。

#### 静置期为什么是 15 秒

静置期是给截止前一瞬间受理的登记留的。一个人在截止前一点点提交，`register.lua` 受理他的时候还没到截止，受理时间早于截止；之后发消息、等确认、回 200、投递、写库，都发生在截止以后。他的受理时间在截止之前，所以他必须进名单。静置期加「队列排空」就是在等这一类登记。

15 秒是这样定的，三项加起来：

- 确认超时 3 秒：截止前一瞬间受理的登记，最晚在截止后 3 秒有结果，拿到确认或者回 202；
- RabbitMQ 管理 API 的队列统计延迟，compose 里的配置下实测最长 5.33 秒，下面细说；
- 再留一点余量。

管理 API 的统计是采样的，消息进了队列以后要过几秒数字才会变。测法是往持久化队列发 1 条消息，每 50ms 查一次统计，每种配置测 10 轮，机器是 Apple M1 Pro、Colima 虚拟机 4 vCPU 6GiB、RabbitMQ 4.3.6 单节点。默认配置下统计 4.23–9.27 秒才变；compose 里配了 `collect_statistics_interval = 1000`，这个配置下是 4.14–5.33 秒。15 秒按的是后一组数。

#### 几个取舍

去重位的个数（`BITCOUNT`）不参与判断，因为切主会丢位，拿到 202 的人也占着位，它只用来和库里的行数对比做监控（3.8 最后几段）。

先查队列、后数库。队列空了以后再数，数到的才包含所有确认过的登记。

队列是所有发售共用的，任何一场发售没排空，这一场也判成没就绪。这样会判得偏严，但不会把没排空的当成排空了。

集成测试 `drawReadiness_isFalseWhileQueueNotDrained_trueAfterDrain` 专门测队列没排空的情况。它停掉消费者再登记，过了截止和静置期也是 `ready=false`；启动消费者、排空以后变成 `true`。

#### 优化描述话术

原版是先到先得，没有截止以后统一抽签这一步。登记截止的时候，队列里可能还排着截止前受理的登记，它们也要进名单。我的口径是：是不是截止前登记的，只看 Lua 脚本里 Redis 给的受理时间，落库早晚不影响；发送有截止时刻，最晚到登记截止加 3 秒。开抽前检查要等过了截止、再过 15 秒静置期、主队列和死信队列都排空才通过，因为消费端提交以后才 ack，队列空了就说明确认过的登记都落了库。15 秒是确认超时 3 秒，加上 RabbitMQ 管理 API 的统计延迟（compose 里配的 `collect_statistics_interval = 1000` 下实测 4.14 到 5.33 秒），再留一点余量。

压测的 6 轮里，开抽前检查都在截止后 15.1 到 15.3 秒通过，每轮库里正好 10 万行，和收到 200 的人逐个对得上。

### 3.7 切主以后换款式：核对模式

#### 问题

前面的设计都建立在首次受理记录可信的前提上。可是首次受理记录和去重位一样存在 Redis 里，切主时新主会少掉复制延迟里最近几百毫秒的写入，有些人的去重位和首次受理记录会一起丢掉。这时库里的数据是对的，说错的是告诉用户的话：这些人里有谁换一个款式再提交，新主会把他当成新登记，消息确认以后回 200「登记成功 B」，库里留下的却是先落库的 A。按先后是这样的，看两次 200 和最后一步：

| 顺序 | 发生了什么 | 用户看到 |
|---|---|---|
| 1 | 选 A 款登记：旧主上去重位置 1，首次受理记成 A，消息 A 确认 | 200 登记成功 A |
| 2 | 切主，新主上没有这个人的去重位和首次受理记录 | 没有请求 |
| 3 | 换成 B 款再提交：新主说这是新登记，消息 B 确认 | 200 登记成功 B |
| 4 | A 先落库，B 撞上唯一索引被吸收 | 库里是 A |

第二次的 200 说的是 B，库里留下的却是 A。新主自己分不清「这个人真的是新来的」和「这个人的记录丢了」。

最直接的想法是新登记也先查一次库，查到了就按库回答。可是 A 要是还在队列里排着、没有落库，查库也查不到，B 照样拿到 200，所以只查库还是会说错。

#### 设计目的

这个项目的做法是让脚本自己发现「执行我的 Redis 进程换了」。一旦换了，这场发售回答成功时只认库里的行，这段时间叫**核对模式**。

#### 怎么发现 Redis 换了进程

Redis 每个进程启动时会随机生成一个 40 位十六进制的 **run_id**，用 `INFO server` 能读到。从节点升成主节点以后，run_id 还是它自己的那个，不会变成旧主的；Redis 重启一次，run_id 也会变。登记窗口里的 `runId` 字段记着这场发售的数据一直写在哪个进程上，`src/main/resources/lua/register.lua` 每次执行都比一下：

```lua
-- 对照组保持原版做法，不判核对模式，也不多调一次 INFO
local verify = 0
if broker then
    local me = string.match(redis.call('INFO', 'server'), 'run_id:(%x+)')
    if not window[3] then
        -- 这一版之前预热的窗口没有记进程身份：认下当前这个
        redis.call('HSET', KEYS[1], 'runId', me)
    elseif window[3] ~= me then
        redis.call('HSET', KEYS[1], 'runId', me, 'verifySince', nowText)
        verify = 2
    end
    if verify == 0 and window[4] then
        verify = 1
    end
end
```

对得上就是 0；对不上就把 `runId` 改成当前进程，`verifySince` 记成现在，返回 2，这场发售进入核对模式；`verifySince` 已经在，返回 1，表示还在核对模式里。核对期间又切了一次主，也一样重记。对照组保持原版的做法，不进核对模式。

#### 核对模式下怎么回答

核对模式下的回答只认库里的行，因为一行写进去就不会再变（重复的被 `ON DUPLICATE KEY UPDATE user_id = user_id` 吸收，不改原来的行），它就是最终的款式：

- 新登记照常发消息，确认了也只回 202，不带款式，让用户去「我的登记」里看。这里不查库，因为真新来的人和丢了位的人都只回 202，查库只能让丢了位的那一小部分人第一次就拿到准确的 409，却要让核对期间每个新来的人多查一次库；
- 去重位已经在的，先查库：有行就按行回答，款式一样回 200「已登记」，不一样回 409 并告诉他库里是哪个款式；没有行时，换了款式回 409，但不说是哪个款式（Redis 里记的首次款式可能是切主以后才记的），款式一样就照常重发，确认了也只回 202。

[组件里看核对模式下的一次新登记](#widget:12-registration-flow?path=verify&step=end)：脚本发现换了进程，新登记照常发消息，确认了也只回 202，不带款式。

#### 怎么退出

退出由 `RegistrationVerifyRecovery` 负责，它每 5 秒检查一次，三条都满足才退出：

- 窗口记的 `runId` 就是当前进程；
- 从 `verifySince` 起已经过了静置期（和截止后的静置期是同一个配置，15 秒）；
- 主队列和死信队列都排空了，切主前进了队列的消息都已经落库。

满足以后，它按库把每个人的去重位和首次受理记录重建一遍，覆盖 Redis 里原来的。然后由 `verify_leave.lua` 核对一次 `verifySince` 和进程都没有变，才删掉 `verifySince`。整个过程按状态列出来是这样的：

| 现在 | 遇到什么 | 变成 |
|---|---|---|
| 正常回答 | 脚本发现 run_id 和窗口记的不一样 | 核对模式，只认库里的行 |
| 核对模式 | 又切了一次主 | 还是核对模式，重记 `verifySince` |
| 核对模式 | 过了静置期，主队列和死信队列都排空 | 按库重建去重位和首次受理记录 |
| 重建 | `verify_leave.lua` 核对通过，删掉 `verifySince` | 正常回答 |
| 重建 | 重建期间又换了进程 | 核对模式，这次不退出 |

进入只要脚本比一次 run_id；退出要等切主前发出的消息都落了库，因为退出以后又按 Redis 的首次受理记录回答成功了。

预热窗口的 `warm_window.lua` 只在窗口第一次建出来时写 `runId`，之后的预热都不碰它，也不碰 `verifySince`。否则切主以后应用一重启、一预热，就把新主当成了一直写数据的那个，核对模式被绕了过去。

窗口不在、库里却已经有这场发售的登记，说明这个 Redis 丢过这场发售的数据，预热直接从核对模式开始。

#### 代价

这样做的代价落在用户身上：从切主到退出，新登记一律 202，要再提交一次才能拿到 200「已登记」。

这段时间可能很长。退出要等队列排空，洪峰里队列一直排不空，所以核对模式会一直持续到洪峰过去。

Redis 正常重启时 run_id 也会变，也会进核对模式。这时其实没有丢数据，只是白白多付一次代价。

不切主的时候，脚本每次多调一次 `INFO server`、窗口多读两个字段。一次登记还是一次脚本调用，没有多出网络往返。

#### 前提

核对模式也靠几个前提，不满足时还是会说错：

- 切主前的消息先于切主后的消息落库。现在是一个队列、一个消费者，按进队的顺序落库；改成多个消费者，或者消息被退回重投打乱了顺序，B 就可能先落库；
- 登记窗口在切主前已经复制到了从节点。开放前预热的窗口满足这一条；窗口要是第一次有人登记时才写进去的，又正好在复制延迟里切了主，新主上没有窗口、库里也还没有行，会被当成一场新发售；
- 旧主不会回来。旧主没死、应用又连回了它（脑裂），脚本看到的是它自己的 run_id，不会进核对模式。

#### 没有采用的做法

考虑过、没有用的几种做法：

| 做法 | 为什么不用 |
|---|---|
| 新登记也先查库 | A 还在队列里没落库时查不到，B 照样拿到 200 |
| 回答之前等这个人的行落库 | 每个请求都要等一个消费批次（最多 1 秒）再多查几次库，「202 加我的登记」本来就有 |
| 每次写完 Redis 都 `WAIT` 从节点 | 每个请求多一个复制来回；`WAIT` 只说明从节点收到了，不保证切主不丢；脚本里也不能调 `WAIT` |
| 应用自己监听切主事件，或者定时比 run_id | 和 `SETBIT` 不在一个原子操作里，事件到达之前、两次比较之间的请求照样会错；放在脚本里，判断和受理是同一次执行 |

#### 优化描述话术

Redis 切主以后，有些人的去重位和首次受理记录跟着丢了。这些人换一个款式再提交，新主会当成新登记，确认以后回「登记成功 B」，库里留下的却是先落库的 A。我让 Lua 脚本每次比一下 Redis 的 run_id，发现执行脚本的进程换了，这场发售就进核对模式，只按库里的行说成功，新登记确认了也只回 202；等切主前发出的消息都落了库，再按库把去重位和首次受理记录重建一遍，然后退出。比 run_id 放在脚本里，判断和受理是同一次执行，中间插不进别的请求。

同样条件的切主演练里，加核对模式之前，1795 个丢了位的人拿到了错误的 200，加了之后 3 次都是 0。代价是核对期间新来的人都拿 202，要再提交一次，演练里最后一个人拿到 200 比主轮结束晚了 85.5 到 133.1 秒。

### 3.8 还没处理的情况

下面这几处现在没有堵上，被问到要照实说：

- **截止前最后几秒的 202**：截止前最后一个冷却期里拿到 202 的人重试不了，冷却过了也已经截止了。他的去重位在、库里没有，`/me` 一直是 `PROCESSING`。开抽前检查的响应里，`redisBitcount` 减 `dbRegistrations` 可以拿来估这类人有多少，但 Redis 切过主的话这个差会偏小，原因见这一节最后几段；现在只展示，不告警。
- **晚到的消息**：已经写进连接缓冲区的消息可能晚于静置期才进队列，3.6「截止的口径」讲过。
- **写库重试没有上限**：SQL 写错、账号权限被收回这类不会自己好的错误，也按「库暂时写不进去」处理，消费者一直卡着，现在只有日志里的 warn，没有告警。
- **死信没有重放工具**：死信队列不空时开抽前检查一直不通过，现在只能人工处理。
- **单节点的 RabbitMQ**：用的是单节点 classic 队列，确认只说明这一个节点写了盘。生产上应该是三节点集群加 quorum 队列，确认要等多数节点写盘才回来。
- **每次登记查 3 次库**：按主键查发售、款式、用户各一次。洪峰时这三次查询应该走缓存，这是「发售页缓存」那一章要做的事。

第一项里的这个差，混着两种方向相反的人，分不开。截止前最后几秒拿到 202、消息又没进队列的人，Redis 里有位、库里没有行，让差变大。Redis 切过主的话，切主前复制延迟里受理、后来落了库的人，库里有行、新主上没有位，让差变小。

4.2 的三次 `BROKER_CONFIRM` 演练里一个 202 都没有。开抽前检查通过时库里都是 100000 行，`redisBitcount` 是 98452、98719、98343，正好少了新主上丢的 1548、1281、1657 个位（`bench/results/broker-confirm-drill-run1..3/readiness.csv`）。这时要是另有几个人卡在 202，他们只会把这个差往上抬一点，混在里面看不出来。`DrawReadinessService` 给这个数配的说明也写了这两件事：切主会丢位，库里比它多是正常的；它比库里多的部分，要核对是不是告诉过用户「处理中」的那些。

那三次演练时代码里还没有核对模式。有了核对模式以后，退出时按库把每一行的位设回去（3.7「怎么退出」），退出以后差里就只剩有位没行的人；不过开抽前检查不看核对模式退没退出。还有一种人两边都数不到：拿到 202、消息没进队列、位又在切主时丢了，他 Redis 里没位、库里没行。

## 四、压测和验证结果

### 4.1 测试条件

所有数字都在同一台笔记本上测：

| 项 | 规格 |
|---|---|
| 宿主机 | Apple M1 Pro，10 核（8 性能核加 2 能效核），16GB 内存 |
| 中间件 | 跑在 Colima 虚拟机里，4 vCPU、6GiB；同一台虚拟机里还有 4 个和这个项目无关的容器在跑 |
| 应用和压测客户端 | 都在宿主机上；JDK 21，`-Xms2g -Xmx2g`；除了压测用的库名、Redis db 和队列名，应用配置都用默认值 |
| MySQL | 8.4.13，`innodb_flush_log_at_trx_commit=1`，`sync_binlog=1` |
| Redis | 7.4.12，一主一从，复制经过 Toxiproxy；AOF，`appendfsync everysec` |
| RabbitMQ | 4.3.6，单节点 classic 队列 |

压测客户端是 `bench/LoadGen.java`，开 N 个并发的 worker，每个 worker 收到上一个响应就马上发下一个请求。所以同时在路上的请求固定是 N 个，每秒能发多少由系统处理得多快决定。

每一轮是这样跑的：

1. 建一场新发售，10 万个不同用户各登记一次；
2. 调接口把截止时间设成「Redis 现在的时间加 1 秒」，每 250ms 查一次开抽前检查，直到通过；
3. 直接查 MySQL，和收到 200 的人逐个对账。

每套压测之前先跑一次冒烟（1000 人）和一次预热（2 万人），这两次不计入结果。

### 4.2 切主演练

演练要能在本机上造出「主节点带着没复制出去的数据宕机」，用的是 **Toxiproxy**。它是一个 TCP 代理，把它夹在两个程序中间，就能通过它的 HTTP 接口给这段连接加延迟、断开连接，或者把连接改指向别的地址。compose 里应用连 Redis、从节点连主节点做复制，都经过 Toxiproxy：

| 谁连谁 | 经过哪个代理 | 演练时怎么动它 |
|---|---|---|
| 应用连 `redis-master` | `redis-app` | 切主后改指向 `redis-replica` |
| `redis-replica` 连 `redis-master` 做复制 | `redis-replication` | 加 1000ms 延迟 |

给 `redis-replication` 加延迟，从节点就落后主节点 1 秒左右；切主时只改 `redis-app` 指向哪里，应用的配置不用动。

最初的计划是「给复制链路加延迟，再 kill 主节点」。动手前先用 `bench/leak-check.sh` 验了一次（复制链路加 3000ms 延迟）：写一个标记以后 337ms 内 kill 主节点，6 秒后从节点上有这个标记；写标记以后 288ms 内禁用复制代理，6 秒后从节点上没有这个标记。也就是说，压在 Toxiproxy 延迟里的复制数据，主节点死了照样会送到从节点，只 kill 主节点的话一条都不会丢，演练就白做了。所以 `bench/drill.sh` 先断开复制链路，再 kill 主节点。每次演练的步骤：

1. 预热 2 万人、并发 200，确认主从的 key 数一致；
2. 给复制代理加 1000ms 延迟；
3. 主轮 10 万人、并发 200，第 20 秒切主。先禁用 `redis-app`，应用连不上旧主；再禁用 `redis-replication`，复制链路断开，这一刻记作隔离。接着对旧主拍快照，`docker kill` 旧主。最后从节点执行 `REPLICAOF NO ONE` 升为主，把 `redis-app` 改指向新主；
4. 主轮跑完，截止，等开抽前检查通过，和 MySQL 逐个对账。

隔离发生在主轮第 20016–20059ms，从禁用 `redis-app` 到它指向新主，全程 235.1–326.4ms。两种模式各做 3 次，结果：

| 模式 | 第几次 | 复制延迟实测 P50 | 新主上少的去重位 | 旧主 Stream 未投递 / 待确认 | 收到 200 的人 | 库里行数 | 收到 200 却不在名单里 |
|---|---|---|---|---|---|---|---|
| BROKER_CONFIRM | 1 | 1034ms | 1548 | 0 / 0 | 100000 | 100000 | 0 |
| BROKER_CONFIRM | 2 | 1028ms | 1281 | 0 / 0 | 100000 | 100000 | 0 |
| BROKER_CONFIRM | 3 | 1013ms | 1657 | 0 / 0 | 100000 | 100000 | 0 |
| REDIS_STREAM | 1 | 1033ms | 1619 | 20 / 128 | 100000 | 99980 | 20 |
| REDIS_STREAM | 2 | 1036ms | 2001 | 113 / 218 | 100000 | 99887 | 113 |
| REDIS_STREAM | 3 | 1010ms | 1933 | 23 / 384 | 100000 | 99977 | 23 |

对照组每次丢的人数，都正好等于切主那一刻旧主上 Stream 里还没投递给消费者的条数，这些人都是在隔离前 8–60ms 内拿到 200 的。

说准一点，对照组的一条登记最后不在名单里，要两件事同时成立：切主那一刻，它在旧主的 Stream 里还没投递给消费者；它也还没复制到从节点。只满足一条的不会丢。还没投递、但已经复制到从节点的，新主的 Stream 里有它，消费者改连新主以后照样能读出来写库。这一条是按 Redis 复制的原理推的，三次演练都没有覆盖到。

三次演练丢的人数正好等于没投递的条数，是因为这些人都是在隔离前 8–60ms 内拿到 200 的，复制延迟实测 P50 在 1 秒以上（上表 1010–1036ms），他们的条目全都还没复制过去。要是消费者落后得多，有些没投递的条目写进旧主已经超过了复制延迟，它们在新主上还在，丢的就只是最后那段没复制过去的，比没投递的条数少。对照组新主上少了 1619–2001 个去重位，这些人都有风险，实际丢多少取决于那一刻消费者落后多少。

已经投递给消费者、还没 `XACK` 的那部分也不会丢。对照组的消费者 `StreamRegistrationConsumer` 每次用 `XREADGROUP` 读一批，读到的条目已经在消费者进程里，处理时先写库、再 `XACK` 加 `XDEL`（它的 `process` 方法）。写库只碰 MySQL，Redis 切主不影响它，这些条目照样落库。就算切主以后新主把其中一些再投一次，再写库时也会被 `(drop_id, user_id)` 唯一索引吸收。上表里旧主的待确认是 128、218、384 条，丢的人却只有 20、113、23，这些待确认的都落了库。

`BROKER_CONFIRM` 的新主上同样少了 1281–1657 个去重位，但它只在 RabbitMQ 确认收下持久化消息以后才回 200，名单来自 RabbitMQ 和 MySQL，3 次都一人不丢。演练期间所有请求都返回 200，没有错误，也没有 202。

下面的组件回放这三次演练，左右两边是同一次演练的两种模式，从主轮开始，经过切主的七步，一直到对账，页签切换第几次。组件顶上写了数据来源：`bench/results` 下六次演练的 `summary.json`，组件里的数由 `course/figures/src/drill_data.py` 生成，生成时和上面这张表逐个核对过。

:::widget widgets/12-failover-drill.html height=1080

[第 2 次演练走到对账](#widget:12-failover-drill?run=2&step=end)，对照组那边旧主 Stream 里没投递的是 113 条，收到 200 却不在名单里的也是 113 人；`BROKER_CONFIRM` 那边新主上同样少了 1281 个去重位，丢的人是 0。

这几次演练时，主从两个 Redis 都开着 AOF。AOF 是 Redis 的一种持久化方式：节点把自己执行过的写命令追加到自己磁盘上的一个文件里，重启时读这个文件恢复数据。`docker-compose.yml` 里 `redis-master` 和 `redis-replica` 都带着 `--appendonly yes`，没有另设 `appendfsync`，`bench/REPORT.md` 记的是 `everysec`。

AOF 管的是同一个节点重启。演练结束以后，`bench/restore-redis.sh` 把旧主重新起来，旧主读的就是自己的 AOF。切主用不上它：上面的步骤先断开复制链路，再 `docker kill` 旧主，然后把从节点提升成新主、把应用的连接指过去，旧主在演练里没有再加回来。新主的内存和它自己的 AOF 里，只有复制链路送到的那部分写入。没送到的那些就算进了旧主的 AOF，之后也没有任何东西去读它；旧主的 AOF 里到底有没有这些写入，演练也没有查。

1.2 说用户拿到 200 时登记「只在旧主的内存里」。开着 AOF 的话，它也许还进了旧主的 AOF，可切主以后应用只连新主，结果是一样的。

### 4.3 切主以后换款式的演练

上面的演练里每人只登记一次，没有覆盖「切主以后换款式」。演练脚本加了一个开关：切主以后，从旧主和新主各取一份去重 BitMap 逐位比对，找出新主上丢了位的人，代理一切到新主就让他们提交另一个款式；对账时多比一列款式，数一数「回了 200、回显的款式和库里不一样」的人。复制延迟、切主时刻和人数都和上面一样，主轮并发也是 200；换款式那一轮和主轮同时跑，并发 50：

| 代码 | 次数 | 新主上少的去重位 | 换款式那一轮的响应 | 回了 200、款式和库里不一样 |
|---|---|---|---|---|
| 加核对模式之前 | 1 | 1795 | 1795 人都是 200 | 1795 |
| 加核对模式之后 | 3 | 1082、582、353 | 几乎都是 202，第 2、3 次各有 1 人 409 | 0、0、0 |
| 对照组，不改 | 1 | 313 | 313 人都是 200 | 313 |

加核对模式之前，丢了位的 1795 人换款式，都拿到了 200「登记成功」和新款式，库里留下的都是第一次的款式；加了之后三次都是 0。那两个 409 的人，主轮那次请求在切主以后又在新主上执行了一次，新主上已经有了他的去重位。

代价在「告诉成功」这一步。三次演练里，核对模式从切主后第一次登记一直持续到主轮结束、队列排空以后。主轮里分别有 81182、81045、91650 人拿到 202，补登一轮以后全部变成 200「已登记」。

最后一个人拿到 200 的时间也晚了。加核对模式之前，就是主轮结束的时候；加了以后，是主轮结束后 85.5、133.1、129.3 秒。

这里不拿 QPS 说核对模式慢了多少。这几次演练时宿主机上还有别的程序在跑，几次之间的绝对 QPS 不能比。

这组演练也有分不出来的地方。修复的第一版（核对模式下新登记也先查一次库）也演练过一次，换款式在隔离后 382.4ms 开始，1387 个换款式的人全部是 409，说明他们换款式的时候第一条都已经落库了：这台机器上消费端一直跟得上。「第一条还在队列里排着」的情况，只有集成测试 `RegistrationFailoverSkuIntegrationTest` 覆盖，它先停掉消费者，再删掉这个人在 Redis 里的记录来模拟切主。

### 4.4 登记压测

<callout kind="predict" title="同一台笔记本上，并发从 50 加到 500，BROKER_CONFIRM 的 QPS 会怎样">
- [ ] 跟着并发涨，500 时接近 50 时的 10 倍
- [ ] 涨到并发 200 就不再涨，大约是并发 50 时的 3 倍
- [x] 基本不动，三档都在 1500 上下

三档分别是 1608、1462、1505，对照组是 1861、1861、1884，也基本不动，只有延迟在涨。所有档位宿主机 CPU 平均都在 94% 到 97%，应用、压测客户端和容器虚拟机挤在一台笔记本上，机器先满了。
</callout>

每格是一轮 10 万人，每种模式、每档并发各跑了一次。并发 200 和 500 是先跑完 `BROKER_CONFIRM` 的两轮，接着跑对照组的两轮；并发 50 那两轮是切主演练之后另跑的，也是 `BROKER_CONFIRM` 在前。两种模式都没有交替着跑：

| 模式 | 并发 | 用时 s | QPS | P50 ms | P95 ms | P99 ms | 错误率 | 202 |
|---|---|---|---|---|---|---|---|---|
| BROKER_CONFIRM | 50 | 62.2 | 1608 | 27.8 | 53.6 | 86.8 | 0.00% | 0 |
| BROKER_CONFIRM | 200 | 68.4 | 1462 | 110.6 | 332.2 | 489.5 | 0.00% | 0 |
| BROKER_CONFIRM | 500 | 66.44 | 1505 | 303.5 | 566.2 | 830.5 | 0.00% | 0 |
| REDIS_STREAM（对照组） | 50 | 53.73 | 1861 | 23.2 | 52.3 | 83.2 | 0.00% | 0 |
| REDIS_STREAM（对照组） | 200 | 53.74 | 1861 | 89.3 | 254.7 | 366.1 | 0.00% | 0 |
| REDIS_STREAM（对照组） | 500 | 53.08 | 1884 | 246.4 | 418.4 | 542.1 | 0.00% | 0 |

按这张表算，`BROKER_CONFIRM` 比对照组：并发 50 时吞吐低 13.6%、P99 多 3.6ms；并发 200 时吞吐低 21.4%、P99 多 123.4ms；并发 500 时吞吐低 20.1%、P99 多 288.4ms。这些差值每个都只来自一次压测。同一组数画成图，一张看吞吐，一张看 P99：

![两种模式在并发 50、200、500 下的柱状图，蓝色是 BROKER_CONFIRM，灰色是对照组 REDIS_STREAM。左图是 QPS，两种模式三档都基本不动；右图是 P99，随并发上涨。](../figures/12-bench.png)

*并发从 50 加到 500，两种模式的 QPS 都基本不动，P99 跟着涨；每格只压了一轮 10 万人。*

并发从 50 加到 500，两种模式的 QPS 都基本不动，只有延迟在涨，原因是机器先满了：所有档位宿主机 CPU 平均都在 94%–97%。应用、压测客户端和容器虚拟机挤在一台笔记本上，QPS 测到的是这台机器的上限，所以这些数只能拿来比两种模式，不能当成 MySQL、Redis 或 RabbitMQ 的容量。

### 4.5 并发 200 的另外三组对比

上面并发 200 那一档的「吞吐低 21.4%、P99 多 123.4ms」只压了一次。同一台机器上还有另外三组可以比的数，就是前面切主演练的主轮，同样是 10 万人、并发 200，两种模式各做 3 次。这六次是穿插着跑的，先后是 `BROKER_CONFIRM`、对照组、对照组、`BROKER_CONFIRM`、对照组、`BROKER_CONFIRM`。和上面的压测比，演练主轮多了两样东西：复制链路上加了 1000ms 延迟，主轮第 20 秒切了一次主。条件和压测不完全一样，拿来看单次的数有多不稳够用了：

| 第几次 | BROKER_CONFIRM QPS / P99 | 对照组 QPS / P99 | 吞吐低 | P99 多 |
|---|---|---|---|---|
| 1 | 1654 / 410.1ms | 1893 / 367.8ms | 12.6% | 42.3ms |
| 2 | 1616 / 423.2ms | 1919 / 376.2ms | 15.8% | 47.0ms |
| 3 | 1569 / 449.0ms | 1863 / 398.4ms | 15.8% | 50.6ms |

后两列是按同一次的两种模式配对算出来的。四组画在一起是这样的：

![并发 200 的四组对比柱状图：一次主压测加三次切主演练的主轮，每组蓝色是 BROKER_CONFIRM，灰色是对照组 REDIS_STREAM。左图是 QPS，右图是 P99。](../figures/12-c200-compare.png)

*同样并发 200，四组里 BROKER_CONFIRM 的吞吐都比对照组低、P99 都比对照组高，差多少每组不一样，只压一次的那组差得最多。*

把这三组和上面那一次放在一起，同样并发 200，`BROKER_CONFIRM` 比对照组吞吐低 12.6%–21.4%、P99 多 42.3–123.4ms。只压一次的 21.4% 和 123.4ms 落在这个范围的最差一端，不能单独拿来当「代价就是这么多」。这台机器上的波动有时比这还大：同一份代码在同样的条件下（`BROKER_CONFIRM`、10 万人、并发 200）前后隔了 10 分钟左右跑两次，一次是 1267 QPS，另一次只有 359 QPS，那段时间宿主机的负载本来就高。

还要说清一点，这些都是端到端的差距，没有单独测过「等确认」这一段花了多久，压测时 CPU 又是满的，所以不能说这些差距全是 RabbitMQ 攒批写盘造成的。

### 4.6 截止之后

压测的 6 轮最终都正好是 100000 行，和收到 200 的人一个个对得上。6 轮共 60 万次登记，没有错误，也没有 202。

截止之前消费端就已经追平了。调完截止接口以后的第一次查询，离最后一个响应只有 159–201ms，这时按 Redis 的时钟离截止还有不到 1 秒，库里已经是 100000 行。

开抽前检查在截止后 15.1–15.3 秒通过，基本就是 15 秒的静置期。

主轮期间「已经回了 200、还没落库」的峰值，`BROKER_CONFIRM` 是 300–598 条，对照组是 82–373 条。

有一项没测出来：截止以后积压要多久排空。在这个吞吐下消费端一直跟得上，截止时没有积压，测不出有意义的数字。

### 4.7 数字的适用范围

- QPS 受宿主机 CPU 限制，只能比两种模式，不能当容量；
- 两种模式的吞吐和 P99 差距，四组对比之间就差了不少，单次的数不能当成定值；
- 没测出截止后积压排空要多久；
- 演练只测了一种组合：复制延迟 1000ms、主轮第 20 秒切主，旧主没有重新加回成为从节点，也没有 Sentinel，切主是脚本手动做的；
- 断开复制链路靠的是禁用 Toxiproxy 代理，真实的网络分区和主机宕机没有演练；
- 「一人不丢」只针对 Redis 切主。RabbitMQ 是单节点，确认只说明这一个节点写了盘，RabbitMQ 自己宕机的情况没有演练。

## 五、面试追问

**问：讲讲你做的这个登记模块？**

按「原版怎么做、出了什么问题、我怎么改、测出来的结果、代价」这个顺序讲，一两分钟能讲完，「我」是你自己：

原先登记照搬的是原版点评秒杀的做法：Lua 脚本里判截止、去重，判完 `XADD` 进 Redis 的 Stream，脚本一返回就告诉用户登记成功。登记的要求是，告诉过用户成功的人，名单里一个都不能少，少了他自己发现不了，要到抽签以后才会暴露。我做切主演练的时候发现，用户拿到成功的那一刻，这条登记只在 Redis 主节点的内存里，主从又是异步复制，主节点带着没复制出去的数据宕机，新主上就没有这条消息了。我用 Toxiproxy 给复制链路加 1 秒延迟，10 万人登记、并发 200，主轮第 20 秒切主，做了 3 次，分别有 20、113、23 人拿到「登记成功」却不在名单里。

所以我把确认点从 Redis 的内存挪到了 RabbitMQ 的磁盘上。Lua 脚本只负责判截止和去重，判完发一条持久化消息，打开 publisher confirm，broker 写盘以后回 ack，我才返回 200；3 秒内没等到确认就回 202「处理中」，用户再提交时先查库，库里没有就按第一次受理的款式重发。

等确认不占 Tomcat 的线程：接口返回 `CompletableFuture`，发送交给一个 8 个线程的池子。消费端每批最多 500 条、一条多行 INSERT，提交以后才 ack，`(drop_id, user_id)` 唯一索引兜住重复。同样的切主演练再做 3 次，都是 0。

截止也一起改了：截止判断放进同一个 Lua 脚本，用 Redis 的 `TIME`，所有实例看同一个钟。截止以后过 15 秒静置期，主队列和死信队列都排空，开抽前检查才通过。压测的 6 轮里，开抽前检查都在截止后 15.1 到 15.3 秒通过，每轮库里正好 10 万行，和拿到 200 的人逐个对得上。

代价是延迟和吞吐。同一台 M1 Pro 笔记本上并发 200，四组对比里吞吐比对照组低 12.6% 到 21.4%，P99 多 42.3 到 123.4 毫秒，单次的数会飘，所以我说范围。对登记来说，用户多等几百毫秒还能接受，名单里漏掉一个已经告诉成功的人，事后却没有办法补救。

具体的根据自己的外壳和自己测出来的数调整，没跑过的数不要说。讲之前把 Redis 主从复制和 RabbitMQ publisher confirm 的原理过一遍，面试官很喜欢从这两处往下问，下面是常见的追问。

**问：为什么不直接同步写库？**

登记没有竞争，是纯写入，但都挤在开放后和截止前那几分钟，同步写的话写入峰值全压在 MySQL 上。我用 RabbitMQ 把写库挪到后台，消费端每批最多 500 条、一条多行 INSERT。可靠性没有因为异步降下来，因为确认点放在 broker 写盘以后，确认之前不说成功。

要照实说的是，同步写库这个做法我没有单独压过，说不出它在多少 QPS 开始扛不住；我那台机器是 CPU 先满的，也测不出 MySQL 的上限。

**问：等 broker 确认要几百毫秒，为什么还选它，不用 Redis 的 WAIT？**

RabbitMQ 文档写了，持久化消息要写盘以后才确认，为了少做 fsync 是攒批写的，持续负载下确认能到几百毫秒。我测到的代价是：同样并发 200、10 万人，四组对比里吞吐比对照组低 12.6%–21.4%，P99 多 42.3–123.4ms，单次的数会飘，所以我说范围。选它是因为登记慢几百毫秒用户还能接受，漏掉一个已经告诉成功的人却补救不了。

`WAIT` 我没有实现，从原理上看从节点也只在内存里，而且 Redis 和 MQ 是两份数据，中间断了还要补偿。

延迟不占服务端线程：接口返回 `CompletableFuture`，发送交给 8 个线程的池子，请求线程不陪着等。

**问：你说对照组切主会丢登记，怎么证明的？**

做了切主演练。用 Toxiproxy 给复制链路加 1 秒延迟，10 万人登记、并发 200，主轮第 20 秒切主，两种方案各做 3 次。对照组 3 次分别有 20、113、23 人拿到「登记成功」、名单里却没有，broker 确认方案 3 次都是 0。

有个细节：一开始我只 kill 主节点，结果一条都不丢，因为压在延迟里的复制数据主节点死了照样会送到。所以改成先断开复制链路、再 kill 主节点，主节点死的时候，手里还有没复制出去的数据。

**问：Redis 主从复制是同步的还是异步的？新主上少了上千个去重位，为什么对照组每次只丢几十到一百多人？**

默认是异步的，主节点执行完写命令就回复客户端，不等从节点收到，所以切主会丢掉复制延迟里的写入。丢的人数比少掉的去重位少，因为丢掉的登记是 Stream 里还没投递的消息。对照组每次丢的人数，正好等于切主那一刻旧主上 Stream 还没投递给消费者的条数，已经被消费者读走的照常落了库。broker 确认方案新主上也少了 1281 到 1657 个去重位，但名单来自 RabbitMQ 和 MySQL，Redis 丢位不影响名单。

说准一点，一条登记要丢，得同时满足两条：切主那一刻它还没投递给消费者，也还没复制到从节点。已经投递的，消费者先写库再 `XACK`，照样落库；没投递、但已经复制过去的，新主上还有，照样会被消费，这一条是按原理推的，演练没有覆盖到。演练里没投递的那些都是隔离前几十毫秒写的，全都没复制过去，所以丢的人数正好等于没投递的条数。

**问：Lua 设了去重位，后面发 MQ 失败了，用户重试会怎样？**

第一次他拿到的是 202「处理中」，不会说成功。他再点一次，脚本看到去重位已经在，我先查库：库里有才算已登记；库里没有、冷却也过了，就按第一次受理的款式和时间重发一次，等确认，拿到了就是 200。冷却和确认超时一样长，3 秒，防止积压时一个人点一次就多一条消息。

这条有集成测试：临时解绑主队列让消息被退回，断言第一次 202、去重位在、库里没有，过了冷却再重试是 200 并且落库。

**问：被退回的消息，broker 也会回 ack？**

会。RabbitMQ 文档写了，路由不到任何队列的消息 broker 照样回确认；带了 mandatory 的话，先发 `basic.return`，再发 `basic.ack`。所以我判断确认成功时，先看有没有被退回，再看是不是 ack，不然「根本没进队列」会被当成成功。测试里就是靠解绑队列造出这种情况的。

**问：截止时还在队列里的登记算不算？截止怎么判？**

算。截止前登记的都算，看受理时间，也就是 Lua 脚本里 Redis 的时间，落库早晚不影响。截止也是在脚本里用 Redis 的 `TIME` 判的，所有实例一个钟，而且先判窗口再判去重，截止以后一律拒收。

所以开抽前要等：过了截止，再过 15 秒静置期，主队列和死信队列都排空，才能开抽。压测的 6 轮里，开抽前检查都在截止后 15.1 到 15.3 秒通过，每轮库里正好 10 万行，和收到 200 的人逐个对得上。

**问：Redis 切主丢了去重位，会不会一个人登记两次？**

同一个款式的话，会进两次队列，但名单里只有一行。库里有 `(drop_id, user_id)` 唯一索引，写库用的是 `ON DUPLICATE KEY UPDATE`，重复的按已存在处理，Redis 只负责挡掉大部分重复请求。

换一个款式就不一样了：新主会当成新登记，确认后回「登记成功 B」，库里留的是先落库的 A，演练里修复之前 1795 个丢了位的人都是这样。我的做法是让脚本比对 Redis 的 run_id，发现换了进程就进核对模式，只按库里的行说成功，等队列排空、按库重建之后再退出，修复后的三次演练都是 0。代价是核对期间新来的人都拿 202，要再提交一次，演练里最后一个人拿到 200 比主轮结束晚了 85.5 到 133.1 秒。

**问：你的 QPS 才一千多，是不是太低了？**

是低，瓶颈在这台机器上。应用、压测客户端和 Docker 虚拟机都在一台 M1 Pro 笔记本上，所有档位宿主机 CPU 都在 94% 到 97%。并发从 50 加到 500，broker 确认方案是 1608、1462、1505，对照组是 1861、1861、1884，基本不动，只有延迟在涨，这就是机器满了。所以这些数我只拿来比两种方案，不当容量说。

**问：RabbitMQ 自己挂了呢？**

broker 连不上的时候，登记回 202，不会说成功，这个有测试。但「确认过的消息不丢」我现在只能保证到单节点写了盘，因为用的是单节点 classic 队列。生产上应该是三节点集群加 quorum 队列，确认要等多数节点写盘才回来。RabbitMQ 宕机的演练我没有做。

## 六、简历怎么写

这一条写潮玩外壳。完整版：

> 登记洪峰与截止对账：针对开放后和截止前的登记洪峰，以及「提示成功却不在名单」的公平问题，用 Redis Lua + BitMap 在一个原子操作里完成截止判定（统一用 Redis 时钟）和一人一签去重；登记经 RabbitMQ publisher confirm 确认持久化之后才返回成功，没等到确认返回 202 并按首次受理的款式重发，消费端批量落库、唯一索引兜底，截止后过了静置期、队列排空才允许开抽。用 Toxiproxy 给 Redis 复制链路加 1 秒延迟，在 10 万人、并发 200 的登记中隔离并 kill 主节点，两种方案各做 3 次：对照组（Redis 受理即成功）每次 20–113 人提示成功却不在名单里，本方案 3 次都是 0；代价是同样并发 200 下吞吐比对照组低 12.6%–21.4%、P99 多 42.3–123.4ms。

精简版：

> 登记改为 RabbitMQ publisher confirm 之后才返回成功，Redis Lua + BitMap 去重并统一用 Redis 时钟判截止，队列排空才开抽；Redis 切主演练（10 万人、并发 200、复制延迟 1 秒、各 3 次）中，「提示成功却不在名单」从对照组的 20–113 人降为 0，代价是吞吐低 12.6%–21.4%、P99 多 42.3–123.4ms。

写之前要能讲清这几件事：

- **每个数从哪来。** 20–113 是对照组 3 次里最少和最多的（三次是 20、113、23）。吞吐和 P99 的范围来自同一台机器上并发 200 的四组对比：一次单独的压测（低 21.4%、多 123.4ms），加上三次切主演练的主轮（低 12.6%、15.8%、15.8%，多 42.3、47.0、50.6ms）。被问到「为什么是范围」，就说单次的数会飘，同一份代码前后隔 10 分钟左右能从 1267 QPS 跑到 359 QPS。
- **机器规格要能张口就来。** M1 Pro 笔记本单机，中间件在 4 vCPU 的虚拟机里，CPU 是满的。面试官问「QPS 怎么这么低」，用第五节「QPS 才一千多」那条回答。
- **想多写一句核对模式的话**，可以加「Redis 切主丢了去重位后换款式会拿到错误的 200（演练中修复前 1795 人），加核对模式后 3 次都是 0」。前提是你讲得清它怎么进入、怎么退出、代价是什么。
- **你自己跑的话，换成你的数**，并记下机器和并发。没跑过的数字不要写。
