# 登记洪峰与截止对账

<callout kind="info" title="前置知识">
[第一版登记](10-first-registration.md)，手上已经有一条判阶段、判资格、同步写库的登记接口；[短信验证码登录](08-login.md)，知道 `UserContext` 把当前用户放在 `ThreadLocal` 里；了解 QPS（每秒请求数）、P99（99% 的请求都能在这个时间内完成）和并发数的基本含义。
</callout>

<callout kind="abstract" title="这一章做什么">
把第一版同步写库的登记接口改成抗得住洪峰、切主演练也不缺席名单的版本。以一位买家的单次登记为例，请求一路要经过三个关键时刻：Redis 记下受理、RabbitMQ 服务进程（broker）确认落盘、MySQL 名单里出现这一行。

原版点评的秒杀在 Redis 脚本返回时就告诉用户成功，这时记录只在主节点内存里，主从切主就会丢。这一章把正常新登记的成功确认点挪到 RabbitMQ 写盘之后：Redis Lua 脚本统一用 Redis 时钟判截止并去重，等 broker 确认落盘才回 200，没等到确认回 202 处理中并支持按首次款式重发，消费端批量落库提交后再确认消费，截止后等静置期和队列排空才允许开抽，切主后进入核对模式只凭库内行说成功。

读完你能讲清确认点为什么放在 RabbitMQ、每个异步和降级分支在防什么，也能把本机压测和云端切主演练两套结果的条件与边界说清楚。
</callout>

## 一、为什么不能照搬原版秒杀

### 1.1 登记场景和原版秒杀怎么做

第 10 章写完的第一版登记很直白：校验阶段和实名状态，往 `fd_registration` 里 `INSERT` 一行，靠 `(drop_id, user_id)` 唯一索引挡重复。这套写法在日常流量下足够简单，但在这门课设定的限量发售场景里，一场发售通常开放登记两小时，绝大多数请求会挤在刚开放和截止前最后几分钟。同步写库模式下，涌进来多少请求，MySQL 就得接多少次写入，数据库前面没有任何缓冲。我们没有单独测过同步写库在多少 QPS 时达到瓶颈，但从结构上看，写入尖峰会原样打在数据库事务上。

想把瞬时写入挡在数据库前面，常见的思路是先让 Redis 接住，落库放到后台慢慢做。所参考的黑马点评优惠券秒杀就是这种做法，核心就一句话：在一段 Lua 脚本里判库存和一人一单，顺手用 `XADD` 把订单写进 Redis Stream（Redis 自带的一种消息队列），脚本一返回就告诉用户下单成功，后台消费者再从 Stream 里读出订单写进 MySQL。

把这个做法直接搬到限量发售登记上，难点和秒杀不一样。登记不扣库存，只记一笔我要参加这场抽签，真正要解决的是三件事：开放和截止前后的写入洪峰要接住；所有应用实例认定的截止时间必须一致；最关键的一条，凡是界面上告诉用户登记成功的人，最终抽签名单里一个都不能少。慢一点最多让用户多等一会儿，可一旦提示了成功却没进名单，用户自己根本发现不了，要到开奖那天才会暴露，到那时已经没法补救。

### 1.2 照搬秒杀会踩的三个坑

**问题1：告诉用户成功时，登记只停在 Redis 主节点的内存里**

生产环境里的 Redis 一般是一主一从。客户端的写命令发给主节点，主节点在内存里改完后无需等从节点确认收到就可以直接回复客户端成功，随后再把写命令传给从节点追平数据，这叫异步复制。平时从节点只落后几毫秒，一旦网络抖动或者主节点突发宕机，运维或哨兵把从节点提升成新主（也就是切主），那些主节点已经回复成功、却还没来得及传给从节点的写入，在新主上就丢失了。

如果照搬原版秒杀，切主瞬间就会出现下面图里的丢单现场，注意 ③ 是异步复制，④ 根本没有送到从节点：

![旧主给三人都回了登记成功，Stream 里甲和乙已投递，丙还在排队。切主时从节点只收到了甲的写入，乙的登记由消费者写进了库。](../figures/12-replication.png)

*切主后只丢了丙的登记，因为它既没投递给消费者，也没复制到从节点。*

为了验证这件事到底会发生多少次，FairDrop 把原版这种脚本返回即回成功的写法保留成了对照组 `REDIS_STREAM`，专门用 Toxiproxy（一个能给网络连接人为加延迟或断网的 TCP 代理）在本地笔记本和云服务器上分别做过切主演练。

演练给主从复制链路加上 1 秒延迟，10 万个不同用户以 200 并发登记，第 20 秒切断复制链路并杀掉旧主、把从节点升成新主。切主的时候，新主上除了会少掉还没复制过去的 Stream 消息，还会少掉一批记着这个人已经登记过的标记位（我们叫它去重位）。你可以先猜一下，本机第 2 次演练新主上少了 2001 个去重位时，最终到底丢了几个人：

<callout kind="predict" title="对照组第 2 次本机演练，新主上少了 2001 个去重位，收到 200 却不在名单里的有几人">
- [ ] 2001 人，少了几个去重位就丢几个人
- [x] 113 人
- [ ] 0 人，消费者早把 Stream 里的登记读走了
- [ ] 0 人，主从两边都开着 AOF

本机这三轮演练里，只有切主瞬间既没投递给消费者、又没复制到从节点的登记才会丢。第 2 次演练切主时，旧主 Stream 里没投递的 113 条刚好都没复制过去，而已经投递的 218 条在消费者继续运行的前提下照常写进了数据库。而且主从两边虽然都开着 AOF（把写命令记到磁盘上的持久化方式），切主后依然丢了人，原因在 4.3 节拆开讲。
</callout>

本机三轮切主下来，对照组分别丢了 20、113、23 人；后来在 2 核 3.6 GiB 云主机上重新跑的三轮正式切主里，对照组分别丢了 32、126、90 人。这些人手里拿到的都是 HTTP 200 登记成功，抽签名单里却查无此人。

**问题2：各台机器的截止时间对不齐**

第一版登记是在应用代码里用本机时钟判断是否过了截止时间；所参考的秒杀实现也在 Lua 外面用应用本机时间判时间窗。单机跑着看不出毛病，一旦多台实例同时接流量，两台服务器的系统时钟差个几百毫秒很常见。同一秒卡点提交的两个用户，落在机器 A 上算截止前受理，落在机器 B 上直接被拒，谁算卡点成功很难对齐。

**问题3：截止后什么时候能开抽**

先到先得抢完库存就散场，没有截止后汇总名单开抽这一步。抽签登记不一样：卡在截止前一秒受理的登记，这时可能还排在异步队列里等落库。要是截止时间一到立刻冻结名单开抽，队列里那批已经提示过成功的人就被漏在外面了；盲等又不知道该等多久。系统必须有一个可核查的条件，确认截止前收下的消息都落了库，才能放行开抽。

## 二、确认点选择和整体编排

### 2.1 什么时候才敢告诉用户登记成功

在后端给客户端返回登记成功之前，这条数据至少要稳稳落到哪个位置？我们把这个位置叫确认点。原版秒杀的确认点放在 Redis 主节点内存里，放眼整个链路，能选的成功判据一共有四种：

![四个确认点依次是 Redis 主节点内存、从节点内存、RabbitMQ 磁盘和 MySQL，蓝框标出项目选用的 RabbitMQ 磁盘。对照组三次切主分别丢了 20、113、23 人，WAIT 没写，SYNC_DB 已实现但没有压过。](../figures/12-confirm-point.png)

*四种确认点对照：原版在 Redis 主节点内存里就回成功，项目改成了等 RabbitMQ 写盘确认后再回；图里 20、113、23 人来自本机演练，SYNC_DB 的没有压过指还没单测极限吞吐（云端后来补测了它的切主一致性）。*

把这四种成功判据摆在一张表里比对（图里横轴只是排开四个位置，速度差异并没有对四个方案做过同条件吞吐实测）。表里提到的 `WAIT` 是 Redis 的同步阻塞命令，执行它的连接会阻塞等待前序写命令被指定数量的从节点确认收到，或者等到超时；命令直接返回实际确认的副本数，超时后检查这个返回值就能判断有多少从节点收到。而且从节点确认只说明内存收到了命令，整组掉电时能不能保住还要看两边的持久化配置。

| 方案 | 什么时候告诉用户成功 | 好处 | 代价 | 在 FairDrop 里的状态 |
|---|---|---|---|---|
| Redis 主节点内存 | Lua 脚本执行 `XADD` 后立刻返回 | 不等下游刷盘与落库，开销最小 | 切主会丢掉还没复制到从节点的写入 | 已实现为对照组 `REDIS_STREAM` |
| Redis `WAIT` 到从节点 | Lua 去重后同连接等至少一个从节点确认 | 比同步写库减少一次磁盘事务往返 | 从节点确认不等于写盘，整组掉电取决于持久化配置；如果架构上另发 MQ，中间断了要额外补偿 | 未实现，仅作原理分析 |
| 等 RabbitMQ 写盘确认 | Lua 去重后发持久化消息，等 broker 写盘回执才回 200；超时回 202 | 确认点落到磁盘上，写库依然在后台批量削峰 | 延迟和吞吐有损耗，多出一种 202 处理中状态要兜底 | 已实现为默认模式 `BROKER_CONFIRM` |
| 同步直接写 MySQL | 请求线程里 `INSERT` 提交事务才返回 | 返回成功时名单里一定已经有一行 | 写入洪峰原样打在 MySQL 上，缺少缓冲 | 已实现为 `SYNC_DB`，跑过云端切主一致性，未单测吞吐上限 |

代码里靠 `src/main/resources/application.yml` 下的配置项 `fairdrop.registration.ack-mode` 在 `BROKER_CONFIRM`、`REDIS_STREAM` 和 `SYNC_DB` 三者之间切换：

```yaml
fairdrop:
  registration:
    # BROKER_CONFIRM（默认，broker 确认落盘才算成功）/ REDIS_STREAM（对照组，Redis 受理即成功）
    ack-mode: BROKER_CONFIRM
    confirm-timeout: 3s
```

最后选定第三种（`BROKER_CONFIRM`），取舍很明确：对抽签登记来说，慢一些用户还可以再次查询或等待，可一旦界面回过成功、开奖却查无此人，事后没有任何补救办法。

### 2.2 优化后的整体编排

RabbitMQ 是独立运行的消息中间件服务，运行着的服务进程通常叫 broker（消息代理）。应用先把消息发给 broker 上的交换机（exchange，负责按规则把消息路由给队列的转发器），交换机再按路由键把消息放进持久化队列（durable queue）里。只要队列和消息都声明成持久化（persistent），broker 就会把消息刷到磁盘上，哪怕 RabbitMQ 进程重启消息也还在。

先看一遍改造后的全链路流转。消息通过持久化声明、实际路由成功进入持久化队列之后，链路在 RabbitMQ 处分叉出两条支路。

唯一必须遵守的先后关系只有两条：一是正常新登记的 ⑤（回 200）必须排在 ④（broker 写盘确认且未被退回）之后；二是 ⑧（消费确认）必须排在 ⑦（MySQL 提交）之后。至于消费支路 ⑥–⑧ 并不用等 ④ 完成，客户端何时收到 200（⑤）和消费者何时落库（⑥–⑧）可以交错发生（注：下方交互组件把正常回放画成了先 200 后写库的一种常见时序）：

![用户、应用、Redis 主节点和从节点、RabbitMQ、消费者、MySQL、开抽前检查八个部件，蓝框的 RabbitMQ 是确认点，① 到 ⑨ 标出先后。](../figures/12-overview.png)

*消息进队后分叉为两条支路：主线 ④ 写盘确认且未退回后才能通过 ⑤ 回正常新登记的 200，消费端 ⑥ 到 ⑧ 独立落库并在提交后 ack，截止后 ⑨ 检查队列排空才放行开抽。*

把不同场景下的响应口径先对齐，后面读源码才不会绕晕：

- 默认模式下**正常新登记**：等 broker 写盘确认且未退回后回 `200 REGISTERED`；3 秒确认预算内没等到确认，回 `202 PROCESSING`。
- 默认模式下**重复提交**：先过窗口检查，换款式直接在脚本层回 409 `REGISTRATION_SKU_LOCKED`；同款才查 MySQL，库里有行直接回 `200 ALREADY_REGISTERED`；库里没行且在 3 秒重发冷却期内不发消息直接回 `202 PROCESSING`，过了冷却才按首次款式重发（重发拿到确认也会回 `200 REGISTERED`）。
- **核对模式**（切主后进入）：新登记哪怕拿到 broker 确认也一律回 `202 PROCESSING`，并且省略 `skuId` 和 `acceptedAt`；查 `GET /me` 时如果库里没行，返回带 `verifying=true` 的 `NOT_REGISTERED` 或 `PROCESSING`，只代表当前还没在库里查到，结果看最终落库的那一行。

下面这个交互组件可以把正常提交、确认超时、拿到 202 后重发、换款式拦截和切主核对五条路径一步步拆开回放，建议先点一遍建立全局画面：

:::widget widgets/12-registration-flow.html height=1175

[正常路径走到最后](#widget:12-registration-flow?path=ok&step=end)能清楚看到，HTTP 200 是在 RabbitMQ 落盘回执到达之后才发给用户的，真正落库由消费端在独立支路上批量完成。

### 2.3 优化前后对照

| 维度 | 原版秒杀思路 | FairDrop 优化后做法 | 实测效果与代价 |
|---|---|---|---|
| 确认点位置 | Redis 主节点内存，脚本返回即成功 | 正常新登记等 RabbitMQ 持久化写盘确认后回 200 | 切主演练中提示成功却缺席人数从本机 20/113/23 人、云端 32/126/90 人降至 0 人 |
| 截止时间口径 | 应用各自读取本机时钟 | Lua 脚本统一读取 Redis 的 `TIME` | 所有实例看同一个钟（按架构与集成测试验证，未单测跨机时钟差） |
| 确认超时或失败 | 无此分支，脚本返回就算成功 | 先回 202 处理中，再提交时先查库、未落库则按首次款式重发 | 集成测试验证解绑队列返回 202，恢复且过冷却后重发拿到 200 并落库 |
| 截止后落库确认 | 无此步骤，先到先得不统一开抽 | 截止后再过 15 秒静置期，双通道排空且业务检查通过才冻结开抽 | 本机 6 轮压测均在截止后 15.1–15.3 秒就绪，库内每轮正好 100000 行 |
| 切主后改选款式 | 不做额外处理 | 核对模式：窗口内提交发现进程变更后，仅凭库内行回答成功 | 本机换款演练加核对前 1795 人错款 200，加后 3 次及云端 3 次均为 0 |
| 付出的额外开销 | 不等落盘回执 | 每次新登记多等一次 broker 确认 | 本机 200 并发四组对比：吞吐低 12.6%–21.4%，P99 高 42.3–123.4ms；云端切主核对主轮 202 占 19.181%–94.635% |

## 三、一步步拆解生产实现

明白确认点和响应口径之后，我们顺着买家点击登记后经过的每一关，看最简核心模型怎样一步步补上工程机制。

### 3.1 一个 Lua 脚本管住时钟和去重

去重最朴素的写法是两条 Redis 命令：先查这个人有没有登记过，没有再记一笔。手快的用户连点两下，两个请求同时到 Redis，两条查询都排在写入前面执行，两边都看到没登记，同一个人就被当成新用户受理了两次。

要让查询和写入之间插不进别的请求，就把它们写进同一段 Lua 脚本。Redis 处理命令是单线程的，客户端把整段脚本发过去以后，Redis 会把脚本从头到尾跑完再处理下一个命令，中间不会插入其他客户端的命令；如果脚本跑一半遇到运行时错误，前面已经写进去的命令不会撤销（没有回滚）。

数据结构上，FairDrop 用 BitMap（把 Redis 字符串按二进制位来用，每个偏移量占 1 bit）存去重位，键名是 `reg:{dropId}:bitmap`（花括号也是键名的一部分），偏移量直接填用户 `id`。举个最小例子：用户 42 连续点击两次 1 号发售登记，第一次执行 `SETBIT reg:{1}:bitmap 42 1` 返回旧值 `0`，脚本就知道他是新登记并把第 42 位置为 `1`；紧接着第二次执行同一条命令返回旧值 `1`，脚本立刻知道他已经受理过了。

BitMap 的内存占用取决于最大的用户 ID，10 万个连续用户（ID 1 到 10 万）实测位图键本身占 16,448 字节（Redis 7.4.12），若 ID 涨到 1000 万大约 1.25MB（首次受理 Hash 另占内存，不计在这 16,448 字节内）。

看 `src/main/resources/lua/register.lua` 之前，先把脚本用到的参数和返回值对照清楚（窗口 Hash 用来存放这场发售的开放和截止毫秒时间戳，以及进程身份与核对标记）：

| 类别 | 名称 | 作用 |
|---|---|---|
| `KEYS[1..5]` | 窗口 Hash、去重 BitMap、首次受理 Hash、重发冷却 String、对照组 Stream | 前四个带 `{dropId}` 落在同一槽位；`KEYS[5]` 仅在对照组 Stream 模式传入 |
| `ARGV[1..6]` | 用户 id、模式（`broker` / `stream`）、发售 id、款式 id、冷却毫秒、重启豁免开关 | 传入当前请求上下文与开关 |
| 返回数组 | 拒绝窗口（`-3` 未预热、`-1` 未开放、`-2` 已截止）仅返回前两项 `{code, now}`；受理分支（`1` 新登记、`0` 同款已存在、`-4` 换款已存在）返回 6 项 | 第 3、4 项为首次款式与受理时间，第 5 项是发送许可（`1`/`0`），第 6 项是核对状态（`0`/`1`/`2`） |

`register.lua` 开头读取 Redis 自己的 `TIME` 命令取毫秒时间戳，再一次性读取窗口字段并判开放与截止时间：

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

所有实例都看这一台 Redis 的时钟，`now >= closesAtMs` 直接返回 `-2`，截止时间那一毫秒本身已经拒收，已登记过的人在截止后提交也会被挡在门外。窗口检查通过后，中间省略的两段逻辑会先算出 `broker`（`ARGV[2] == 'broker'`）以及比对 `run_id` 后的核对状态 `verify`（3.7 节展开），随后脚本才执行 `SETBIT` 并把首次受理的款式和时间记进 `reg:{dropId}:first`：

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

如果 `old` 是 `1`，说明去重位本来就在，脚本用 `HSETNX` 兜底补齐首次记录后比对款式：换了款式返回 `-4`（默认模式下直接回 409 `REGISTRATION_SKU_LOCKED`），同款则在默认模式下尝试用 `SET ... NX PX` 抢重发冷却许可后返回 `0`。

源码另外在三个地方做了工程处理：

- 实名资格检查在脚本前完成，不满足外壳资格直接回 403，不占去重位；`RegistrationService.register` 外层带了 `@Transactional(isolation = Isolation.READ_COMMITTED)` 并调用 `dropQueryService.lockVisibleForRegistration(dropId)` 给发售行加短共享锁。如果刚接触并发，这里先知道它是为了把正常登记和后台取消发售（排他锁）串行化、防止刚取消的发售继续受理就行，名单写库依然在后台异步完成。
- 窗口返回 `-3` 时由应用回库补写预热；第 07 章的发布接口 `AdminDropService` 在事务提交之后也会调用 `warmRegistrationWindow` 预热一次，放在事务外是因为 Redis 不随数据库回滚，且预热失败也不阻断已经提交成功的发布：

```java
    private void warmRegistrationWindow(Drop drop) {
        try {
            gate.warm(drop);
        } catch (RuntimeException e) {
            log.warn("发布后预热登记窗口失败，改为首次登记时再预热：dropId={} {}", drop.getId(), e.toString());
        }
    }
```

- 前四个 key 带上的 `{dropId}` 叫 hash tag（Redis Cluster 分片时只拿花括号里的内容算哈希槽），保证同一个脚本碰到的四个键在同一台分片节点上；对照组另外碰了全局共用的 `reg:stream`，只按单机或主从拓扑使用。

### 3.2 等 RabbitMQ 写盘确认：为什么有了 ack 还要防退回

调用 RabbitMQ 客户端发送方法返回，只代表客户端已经把发送调用交了出去，broker 有没有收下写盘还不知道。打开 `spring.rabbitmq.publisher-confirm-type: correlated` 后，每条消息可以带上一个 `CorrelationData`（相关性凭证，用来把发出的消息和异步回来的确认绑定在一起）。

当持久化消息进入持久化队列时，RabbitMQ 需要调用操作系统的 `fsync`（把内存页缓冲区里的数据刷到物理磁盘）之后才回 `basic.ack`。为了减少磁盘同步次数，broker 会攒一批消息一起刷盘，因此官方文档明确说明持续负载下确认延迟可能达到几百毫秒。

这里容易踩空的是不可路由消息：如果消息到了交换机，却找不到任何匹配的队列绑定，broker 默认直接丢弃，但依然照常回 `basic.ack`。只看 `confirm.isAck()` 会把压根没进队列的消息当成成功。因此配置里同时打开了 `spring.rabbitmq.template.mandatory: true` 和 `publisher-returns: true`——遇到不可路由消息，broker 会先通过 `basic.return` 退回消息，再发 `basic.ack`。

`src/main/java/com/fairdrop/registration/broker/BrokerConfirmPublisher.java` 严格按出错、被退回、是否 ack 三个顺序翻译回执：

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

只要等确认出错、消息被退回、收到 `nack` 或者超时，统一按未确认降级，返回 HTTP 202 处理中，[在交互组件里点开确认超时路径](#widget:12-registration-flow?path=timeout&step=end)能直接看到完整流转。

### 3.3 别让 Tomcat 线程陪着等确认

一次 broker 确认可能要几百毫秒，Spring Boot 默认的 Tomcat 工作线程池只有 200 个线程，不能让请求线程停在原地等确认。这里用 `CompletableFuture`（表示异步结果的容器，先把容器交还给 Spring，等确认结果填进去再写响应）把请求线程提前释放出来。看 `src/main/java/com/fairdrop/registration/RegistrationController.java`：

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

请求线程按顺序做完入参校验、发售行共享锁、执行 Lua（以及重复提交或核对模式下必要的查库）、把发送任务投进有界线程池之后，返回 `CompletableFuture` 才把请求线程还给 Tomcat。注意 `UserContext` 存在请求线程的 `ThreadLocal` 里：正常同步接口在请求结束时走 `afterCompletion` 清理，异步接口在交出 future 时触发的是 `afterConcurrentHandlingStarted`，`src/main/java/com/fairdrop/auth/TokenRefreshInterceptor.java` 必须在这里也清掉 `UserContext`，防止当前用户身份留在复用的线程池线程上（同时拦截器 `preHandle` 开头也会防御性再清一次）：

```java
    @Override
    public void afterConcurrentHandlingStarted(HttpServletRequest request, HttpServletResponse response,
                                               Object handler) {
        UserContext.clear();
    }
```

等确认回调完成时，Spring 会触发一次 `DispatcherType.ASYNC` 二次分派写回 HTTP 响应，拦截器看到这个标记直接放行，不用再查一遍 Redis token。

光把等确认改成异步还不够，连发消息动作本身也交给了默认 8 线程、排队上限 2000 的有界线程池。因为 Spring AMQP 的 `CachingConnectionFactory` 是在一把同步锁里新建连接的；如果 broker 断网或者建连握手卡住，并发请求会在那把锁上排队等待，直接占用 Tomcat 线程。整个交接关系如下：

![Redis 记下丙的去重位、A 款和受理时间 T，请求线程提交发送任务后返回 CompletableFuture。发送线程池把消息发到 RabbitMQ，写盘确认由回调处理，批量消费者另将同一条登记写进 fd_registration，提交后才 ack。](../figures/12-architecture.png)

*请求线程提交发送任务并交出 future 后还给 Tomcat，写盘确认触发回调后 Spring 才写回 200；消费者在另一条支路上批量落库。*

每次发送的截止时刻由 `RegistrationService.publishAndAwait` 用**本次** `register.lua` 返回时的本机单调时钟 `answeredAtNanos` 加上 `confirm-timeout`（3 秒）算出，再传给 `src/main/java/com/fairdrop/registration/broker/BrokerConfirmPublisher.java` 的 `publish` 方法：

```java
    public CompletableFuture<Outcome> publish(RegistrationMessage registration, long deadlineNanos) {
        SendTiming timing = new SendTiming(deadlineNanos - confirmTimeoutNanos);
        CompletableFuture<Outcome> result = new CompletableFuture<>();
        result.thenAccept(outcome -> {
            if (outcome.status() == Status.TIMED_OUT) {
                timing.logTimeout(registration, deadlineNanos);
            }
        });
        long remaining = deadlineNanos - nanoTime.getAsLong();
        if (remaining <= 0) {
            result.complete(timeout);
            return result;
        }
        String blocked = blockedReason;
        if (blocked != null) {
            result.complete(blockedOutcome(blocked));
            return result;
        }
        result.completeOnTimeout(timeout, remaining, TimeUnit.NANOSECONDS);
        try {
            sender.execute(() -> send(registration, deadlineNanos, result, timing));
        } catch (RejectedExecutionException e) {
            result.complete(Outcome.failed("发送线程池和队列都满了，没有发"));
        }
        return result;
    }
```

这里要分清三个超时配置：`spring.rabbitmq.connection-timeout: 2s` 管 TCP 建连，amqp-client 默认 `10s` 管 AMQP 握手，`confirm-timeout: 3s` 则是这次发送从排队、建连、握手到等回执的发布确认预算。

3 秒一到，`completeOnTimeout` 会先以超时完成 future（随后由 Spring 触发一次异步分派写回 HTTP 202），排队中途过点、线程池队列满或 broker 触发 `connection.blocked` 也会跳过未进入发布的调用直接完成为 202；但如果发送线程已经进入阻塞的 socket I/O 调用，3 秒只停掉等待结果，不能强行打断正在执行的系统调用，消息仍可能晚到。此外 `RegistrationWindowWarmer` 启动时会校验 `confirm-timeout` 必须严格小于 `spring.mvc.async.request-timeout`（10 秒），配错了直接拒绝启动。

### 3.4 拿到 202 再提交怎么处理

202 可能是这次没拿到 broker 确认、还在冷却期内没重发、或者处在核对模式下先返回处理中，消息可能已经落盘排队，也可能根本没发出去。拿到 202 后前端会轮询 `GET /api/drops/{dropId}/registrations/me`：MySQL 里已有记录就回 `REGISTERED`，库里没有但去重位在就回 `PROCESSING`，两样都没有时返回 `NOT_REGISTERED`（核对模式下另外带 `verifying=true`）。

这带来一个表面矛盾：去重位是在 Lua 脚本里先写下的，broker 确认是后来才回来的。假如上次确认失败、消息没进队列，此时去重位已经是 `1` 了；如果用户再次提交时像对照组那样直接回已登记，他就永远进不了名单。

因此 `src/main/java/com/fairdrop/registration/RegistrationService.java` 在正常模式下按这个顺序处理重复请求：先过窗口检查和 Redis 首次款式比对，换了款式直接在脚本层拦截回 409 `REGISTRATION_SKU_LOCKED`；同款才进 `onAlreadyMarked` 查一遍 MySQL，库里有行回 `200 ALREADY_REGISTERED`，库里没行且没拿到发送许可（还在 3 秒冷却期内）不发消息直接回 `202 PROCESSING`，冷却过了才按首次受理记录重发（重发拿到确认后也会回 `200 REGISTERED`）：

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

这里有两处常见的方案取舍：

- **不在回 202 时撤掉去重位**：因为超时不代表消息没进队列。集成测试 `confirmTimeout_returns202_andTheMessageMayStillLand` 用 Toxiproxy 把 broker 确认延迟了 3 秒（超过测试配的 1.5 秒上限），观测到接口先回 202，随后库里照常查到了登记行。如果当时撤掉去重位，用户以为失败并换款重提，新消息照样确认回 200，可库里留下的是第一条老款式，立刻对不上。
- **不用本地消息表兜底发送**：本地消息表要求业务受理和消息记录在同一个 MySQL 事务里提交，可登记受理是在 Redis 里完成的，热路径碰一次写事务会把写入压力引回 MySQL（FairDrop 只在低频的支付关单和递补里使用本地消息表）。代价也明确：截止前最后几秒拿到 202 且消息没进队列、本人又来不及再点的用户，系统不会自动替他补发。

为了防止队列积压时用户连续点击把消息量放大，脚本最后用 `SET key 1 NX PX <ms>`（键不存在时才写入并带毫秒级过期时间）做了一道 3 秒重发冷却：冷却期内再点直接回 202 不重发，过了冷却才按首次受理记录重发（重复消息由唯一索引吸收）。

<callout kind="question" title="为什么重发必须用首次受理时的款式，不用这次请求传的新款式？">
数据库唯一索引留下的是先落库的那一条。假设用户先选了 A 款、消息还在队列里排着，他又换 B 款再提交；如果重发带的是 B，确认后告诉他登记成功 B，库里却早就落成了 A。因此款式在首次受理那一下就定死了，换款式提交在脚本层直接拦截并回 409 REGISTRATION_SKU_LOCKED。
</callout>

[在组件里看去重位在但库里没行时的重发路径](#widget:12-registration-flow?path=resend&step=end)以及[换款式被拦截的路径](#widget:12-registration-flow?path=sku&step=end)，对应源码里的集成测试 `RegistrationIntegrationTest`（通过临时解绑队列触发退回再恢复）和 `RegistrationResendIntegrationTest`。

### 3.5 消费端批量落库与故障分流

后台消费者不只处理拿过 200 的消息，也会收到用户端拿到 202 但消息依然进了队列的登记。它每批最多攒 500 条（最多等 1 秒，没凑满也照样落库），拼成一条多行 `INSERT` 写进 MySQL，等自动提交的语句返回后才发消费确认 `basicAck`。注意这里的 ack 是消费者回给 RabbitMQ 的，和 3.2 里 broker 回给发送端的 `basic.ack` 方向正好相反：必须先落库提交再 ack，否则收完消息先确认删除、写库一崩就真丢了。

先看怎么让同一个人的两条消息（比如重发时同一批里夹着用户 42 的两份相同登记）在一条 `INSERT` 里只留先到的那一行。`src/main/java/com/fairdrop/registration/RegistrationMapper.java` 的写法如下：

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

这条语句末尾故意写成 `ON DUPLICATE KEY UPDATE user_id = user_id`，原因对比几种常见写法就一目了然：

| 批量插入写法 | 遇到的问题 | 是否采用 |
|---|---|---|
| MyBatis-Plus `saveBatch` | 底层是逐条插入，撞上 1 条重复就让整批失败 | 不用 |
| `INSERT IGNORE` | 会把非空列缺失、数据截断这类真错误降成警告，悄悄塞进默认值 | 不用 |
| `ON DUPLICATE KEY UPDATE id = id` | 同批夹着同一个人的两条消息时，改写自增列 `id` 会触发 MySQL 报错让整批失败 | 不用 |
| `ON DUPLICATE KEY UPDATE user_id = user_id` | 只吸收重复键冲突，其他字段错误和库异常照常抛出 | 采用 |

数据库连接在项目里默认自动提交，所以这条多行 `INSERT` 语句成功返回后，`RegistrationBatchListener` 才用一次 `channel.basicAck(lastSucceeded, true)` 确认到本批最大成功编号。

消费端遇到异常时分两层处理，绝不能一刀切地把整批都打进死信队列（DLQ，专门存放程序无法自动处理、等待人工排查的消息队列）：

- **解析或字段校验失败**：消息进入 SQL 之前就在 `RegistrationBatchListener` 里直接通过 `basicNack(tag, false, false)` 单独送进死信队列 `fairdrop.registration.dlq`，不连累同批里的正常登记；此外监听器还兜底捕获未预料的运行时异常，尝试把当时尚未确认的消息送入死信队列。
- **进入 SQL 后的数据库异常**：交由 `RegistrationWriter` 区分两类。如果是 `DataIntegrityViolationException`（数据类错误，如字段超长或约束冲突），拆成逐条写入，仅把坏行拒收进死信，其余照常入库确认；不过如果一批大于 1 行且每一行都报数据类错误，按保守启发式规则判成疑似表结构或代码故障，整批继续退避等待。如果是库整体不可用（连不上、超时、死锁、数据库切主期间报 1290 只读错误或磁盘满），绝对不进死信，因为里面很多登记已经给用户回过 200；`RegistrationWriter` 留在消费线程上从 200ms 起翻倍退避重试（封顶 5 秒一次），期间消息保持 `unacked`，等数据库恢复后自动全部写完；如果途中通道断了或应用关闭，直接放弃不确认，让 RabbitMQ 重新投递。

### 3.6 截止口径和开抽前检查

一场发售里哪些登记有效，提交时就由时间窗校验拦截（`accepted_at` 记下当时的 Redis 时间，`SYNC_DB` 下取应用 `Clock`），截止后脚本已不再受理新登记；等真正冻结名单时，`DrawRoster.freeze` 按 `drop_id` 读出全部已落库行并减去剔除名单（查询本身不再按 `accepted_at` 过滤）。开抽前，管理员可以调 `GET /api/admin/drops/{dropId}/draw-readiness` 查询就绪状态，而 `DrawRoster.freeze` 自己也会先调一次 `readiness.check(dropId)`：手动冻结未就绪回 `409 DRAW_NOT_READY`，自动定时冻结未就绪直接返回等下一轮。

`DrawReadinessRules` 负责判定五项基础规则，`DrawReadinessService` 再汇总附加的业务就绪检查（如黄牛线索复核），全部通过 `ready` 才会返回 `true`（下面配图展示五项基础规则通过的样子）：

![15 秒静置期包含 3 秒确认期限、当前配置下管理 API 实测最长 5.33 秒的统计延迟和余量，甲、乙、丙的登记在这段时间落库。开抽前检查截止时间、静置期、主队列和死信队列、对照组 Stream，以及这些状态是否都查得到。](../figures/12-draw-ready.png)

*截止后先过 15 秒静置期（含 3 秒确认期限、compose 下实测最长 5.33 秒统计延迟和余量）并采样确认双通道队列归零；具体检查规则见下方五条。*

1. 默认模式下按 Redis 时钟已经过了截止时间（`SYNC_DB` 按应用 `Clock` 判）；
2. 截止后又过了 15 秒静置期（`settle-after-close: 15s`）：这段配置值按 3 秒确认期限加上 RabbitMQ 管理 API 刷新延迟（compose 配 `collect_statistics_interval = 1000` 下本机实测最长 5.33 秒）再加余量定出，在没有网络字节跨过静置期晚到和死信未处理的前提下等待队列落定；
3. RabbitMQ 主队列和死信队列的待投递数（`ready`）与已投递未确认数（`unacked`）在检查采样时均为 0；
4. 对照组 Redis Stream 的未投递、已投递未确认和死信也全都是 0（防止中途切过确认模式留下尾巴）；
5. 上面四项探针全部查询成功，只要有一项查不到就判未就绪。

这里还有两处工程取舍：`BITCOUNT`（去重位数量）只随接口返回做监控对比，不拦开抽，因为切主会丢位、拿到 202 没落库的人也占着位；另外主队列是所有发售共用的，任何一场还在排队都会让当前发售判成未就绪，判得偏严，可至少不会在明确还有积压时放行开抽。

### 3.7 切主以后换款式：核对模式怎么进、怎么退

前面解决了切主不丢名单，却还有一个更隐蔽的串款漏洞。首次受理记录和去重位都放在 Redis 里，切主发生时，新主会丢掉复制延迟内最近几百毫秒（演练里约 1 秒）的去重位和首次受理记录。如果此时一个刚登记过 A 款的用户立刻换 B 款再提交，新主上没有他的任何记录：

| 顺序 | 发生了什么 | 用户收到的响应 | 最终数据库 |
|---|---|---|---|
| 1 | 用户选 A 款登记：旧主记去重位 1、首次受理 A，MQ 确认后回 200 | 200 登记成功 A | 队列排队或已落库 A |
| 2 | Redis 切主，新主漏掉了这个人的去重位和首次记录 | 无请求 | 依然是 A |
| 3 | 用户改选 B 款再提交：新主当成全新登记，发消息并拿到确认 | 200 登记成功 B | 消息 B 进队列 |
| 4 | A 先落库，B 后到撞上唯一索引被吸收 | 用户手里握着 200 B | 库里留的是 A |

这件事最棘手的地方在于：就算让新登记每次先查一次库也拦不住，因为第 1 步发出的 A 可能正排在队列里还没落库，新主查库同样查不到，还是会给 B 回 200。

解法是让 Lua 脚本自己比对 Redis 进程身份。每个 Redis 进程启动时都会生成随机的 `run_id`（通过 `INFO server` 读取）。从节点升主后保留着自己的 `run_id`；只要在默认模式 `BROKER_CONFIRM` 的登记窗口内收到提交，脚本就会顺手比对 `run_id` 和窗口字段 `runId`。一旦对不上（且不满足重启豁免），这场发售就切进**核对模式**（如果在核对途中又切一次主，就重记一次进入时间）：

```lua
-- 对照组保持原版做法，不判核对模式，也不多调一次 INFO
local verify = 0
if broker then
    local server = redis.call('INFO', 'server')
    local me = string.match(server, 'run_id:(%x+)')
    if not window[3] then
        -- 窗口里没有 runId（加进程身份之前预热的窗口）：认下当前这个
        redis.call('HSET', KEYS[1], 'runId', me)
    elseif window[3] ~= me then
        if ARGV[6] == '1' and restartedBeforeOpening(server, window[1]) then
            redis.call('HSET', KEYS[1], 'runId', me)
        else
            redis.call('HSET', KEYS[1], 'runId', me, 'verifySince', nowText)
            verify = 2
        end
    end
    if verify == 0 and window[4] then
        verify = 1
    end
end
```

这里 `runId` 存的是进程身份，`verifySince` 存的是进入核对模式的 Redis 时间。把进程比对放进 Lua 脚本里，比在应用里监听哨兵事件更严密，因为哨兵通知到达之前进来的请求照样会答错，放进脚本里才能让比对和受理处于同一次原子执行。

核对模式下，系统只认 MySQL 里已经落定的行（一行写进去就不会再变），回答策略在 `RegistrationService.whileVerifying` 里收紧：

- **脚本判为新登记**：照常发消息，但哪怕拿到了 broker 确认，也一律回 `202 PROCESSING` 且省略 `skuId` 和 `acceptedAt`（[在组件里看核对模式路径](#widget:12-registration-flow?path=verify&step=end)），也不预先查一次 MySQL，以免让核对期间洪峰里的每个真实新用户都多查一次库。
- **脚本判为去重位已存在**：先查库。库里有行就直接按库里的款式回答 `200 ALREADY_REGISTERED` 或 409 点名错款；库里没行时，如果这次换了款式，回 409 但不点名款式（因为 Redis 里的首次记录可能是切主后才补上的），款式相同则按冷却规则重发并继续回 202。另外核对期间用户调 `GET /me` 查不到库行时，返回的 `PROCESSING` 或 `NOT_REGISTERED` 都会带上 `verifying=true`，只说明当前没查到库行（切主后第一条可能还在队列里）。

后台恢复线程 `RegistrationVerifyRecovery` 以固定延迟每 5 秒扫描一次状态为 `PUBLISHED` 且截止未满 5 分钟的候选发售（每轮最多 1000 场），同时满足三条就从 MySQL 读出全部已有登记，按库行覆盖写入 Redis 的去重位和首次受理 Hash（只覆盖库里有行的用户，不清除库里没有的位）：

1. 窗口里记的 `runId` 就是当前连接的 Redis 进程；
2. 从 `verifySince` 起已经过了 15 秒静置期；
3. 在这一次采样里，RabbitMQ 主队列和死信队列的 `ready` 与 `unacked` 都是 0（采样归零只能依据既定静置期与当前队列状态放行重建，无法证明所有曾尝试发送的字节都已到达，也覆盖不了 3.8 节说的晚到情形）。

重建完成后再由 `src/main/resources/lua/verify_leave.lua` 分步执行退出检查：同时核对检查开始时读到的 `verifySince`、当前进程 `run_id` 以及窗口 `runId` 均一致，才执行 `HDEL verifySince` 退出核对模式。

最后交代核对模式的代价与边界：核对期间新登记都要先拿一次 202 并等后续补查或再提交才拿到 200，如果队列一直排不空，核对模式就会一直挂着；平时不切主时每次执行脚本多了一次 `INFO server` 调用（没有增加网络往返）。

另外为避免未开放场次遇到同节点 Redis 正常重启也误进核对模式，`restart-exemption` 默认打开，但该判断依赖旧进程在当前节点新进程启动前已停止（无法排除从备份预先启动的独立备用实例）。核对模式本身也依赖三个前提：单实例单消费者保证处理顺序（`concurrency: 1` 只管单个应用实例的容器并发，多实例部署不保证全局先后）、窗口已在切主前复制到从节点、不会脑裂连回旧主。

### 3.8 这套设计还有哪些边界

下面七处局限目前还没有解决，面试被追问到可以直接坦白边界：

1. **截止前最后几秒的 202**：用户在截止前最后一个冷却窗口里拿到 202 且消息确实没进队列时，已经来不及重发，查询 `/me` 会停在 `PROCESSING`；开抽前检查能看到去重位数与入库行数的差值，但目前只展示不告警。
2. **Socket 缓冲区里的晚到消息**：已经写进连接缓冲区的字节收不回来，如果网络阻塞刚好跨过 15 秒静置期才恢复送达，这条消息赶不上本场抽签。
3. **写库退避无限重试无告警**：遇到 SQL 语法变更或账号权限被撤这类不会自愈的故障，消费者会按 5 秒封顶一直打 warn 重试，目前没有接入告警。
4. **死信队列缺少自动重放工具**：死信非空会挡住开抽前检查，目前只能人工排查后手动处理。
5. **单节点 RabbitMQ**：当前测试和演练都基于单节点 classic 队列，确认只说明单节点写了盘；生产上三节点集群加 quorum 队列（多数派落盘才回确认）是一种常见的高可用部署选项，目前尚未演练。
6. **Redis 整组连不上**：对携带 bearer token 的受保护接口，当 `TokenRefreshInterceptor` 读 Redis 抛出可归类的依赖异常（连接异常可能立刻抛出，命令超时最多等待 `spring.data.redis.timeout` 配的 2 秒）并留下不可用标记后，`LoginRequiredInterceptor` 会统一返回 `503 SERVICE_BUSY` 并带 `Retry-After: 1` 头（标了 `@PublicApi` 的公开接口不触发登录拦截）。
7. **未命中页面缓存时的前置查询**：虽然款式列表在命中 `DropPageCache` 时省掉了款表查询，每次登记依然需要在 `READ_COMMITTED` 短事务里对发售行加共享锁并查一次用户表，切主核对和重复提交还会再查一次登记表。

## 四、压测和切主演练：两套环境下的真实表现

### 4.1 两套环境的实验设计和指标

这一章的实验数字来自前后两套不同环境、各自聚焦不同验证目标的测试批次，阅读和面试引用时要把两者的证据边界分清：

- **本机笔记本全套压测与初始切主演练**：在一台 Apple M1 Pro（10 核 16GB，中间件跑在 Colima 4 vCPU 6GiB 虚拟机内，应用堆 2GB）上完成，早于核对模式合入之前运行（换款演练另行在合入前后对比）。它覆盖 50 / 200 / 500 三档并发吞吐与 P99 延迟对照、本机 3 轮普通切主、换款式切主以及截止后开抽就绪时间，对应下面的 `12-bench.png`、`12-c200-compare.png` 和切主回放组件。
- **云主机正式切主与换款复验**：在一台 2 核 3.6 GiB 的 Linux 云服务器上用同一份交付 JAR 连续跑完 15 场（每场先预热 2 万人，再以 200 并发跑 10 万人主轮，换款轮 50 并发），涵盖 `BROKER_CONFIRM`、`REDIS_STREAM` 各 3 轮普通切主与 3 轮换款切主，以及 3 轮 `SYNC_DB` 普通切主。云端窗口专门验收切主与换款的一致性数字，没有复测三档并发 QPS 与 P99，也没有单测 `SYNC_DB` 极限吞吐。

两套环境都通过 `bench/LoadGen.java` 和 `bench/drill.sh` 执行，且都从接口层（QPS、P99、HTTP 错误率与 202）、业务层（截止后逐人核对 200 响应集合与 `fd_registration` 最终名单）、系统层（宿主机与容器 CPU、旧主 Stream 滞留条数、新主丢失去重位数）三层采集指标。业务层最容易在压测时漏掉：有时接口全回 200、错误率是 0%，不对账根本不知道名单已经缺了人。

### 4.2 吞吐和延迟代价（本机三档并发）

本机测试中，每一档并发各跑 1 轮 10 万个不同用户登记（200 和 500 并发先跑 `BROKER_CONFIRM` 再跑对照组，50 并发在演练后另跑），六轮错误率与 202 均为 0。

<callout kind="predict" title="在同一台笔记本上，并发从 50 加到 500，BROKER_CONFIRM 的 QPS 会怎样">
- [ ] 跟着并发涨，500 时接近 50 时的 10 倍
- [ ] 涨到并发 200 就不再涨，大约是并发 50 时的 3 倍
- [x] 基本不动，三档都在 1500 上下

实测三档 QPS 分别为 1608、1462、1505，对照组为 1861、1861、1884，两边都基本走平，只有 P99 延迟随并发升高。因为六轮压测期间宿主机平均 CPU 已经达到 94%–97%，机器算力先触顶了。
</callout>

| 模式 | 并发 50（QPS / P99） | 并发 200（QPS / P99） | 并发 500（QPS / P99） |
|---|---|---|---|
| `BROKER_CONFIRM` | 1608 / 86.8ms | 1462 / 489.5ms | 1505 / 830.5ms |
| `REDIS_STREAM`（对照组） | 1861 / 83.2ms | 1861 / 366.1ms | 1884 / 542.1ms |

![两种模式在并发 50、200、500 下的 QPS 和 P99 柱状图，蓝色是 BROKER_CONFIRM，灰色是对照组 REDIS_STREAM。](../figures/12-bench.png)

*并发从 50 加到 500，两种模式的 QPS 都基本走平，P99 随并发升高；每个柱子对应本机 1 轮 10 万人实测。*

从容器资源监控看，六轮里 `redis-master` 容器 CPU 只有 16%–21%（按单核 100% 计），RabbitMQ 在 `BROKER_CONFIRM` 三轮为 67%–68%，MySQL 为 54%–70%，应用 JVM 吃掉 2.04–2.21 核，压测客户端占 0.54–0.84 核。整台宿主机已经接近满载，但写盘确认本身单独贡献了多少延迟没有从端到端里拆出来。

为了减少单轮机器波动的偏差，还可以把本机 200 并发一组主压测和三组切主演练主轮（主轮复制链路加 1000ms 延迟并在第 20 秒切主，演练顺序为 B1、R1、R2、B2、R3、B3）的四组配对放在一起看：

![并发 200 的四组对比柱状图：一次主压测加三次切主演练的主轮，左图 QPS，右图 P99，蓝色是 BROKER_CONFIRM，灰色是对照组 REDIS_STREAM。](../figures/12-c200-compare.png)

*本机 200 并发下，四组里 BROKER_CONFIRM 吞吐均低于对照组、P99 均高于对照组，单跑一次的主压测落在差值最大的一端。*

合起来算区间，本机 200 并发下 `BROKER_CONFIRM` 比对照组吞吐低 12.6%–21.4%，P99 高 42.3–123.4ms（其中三次演练主轮分别为低 12.6% / 15.8% / 15.8%、多 42.3 / 47.0 / 50.6ms）。这组区间属于当时两种链路的端到端观察区间。

### 4.3 切主演练：本机与云端均做到 0 缺席

切主演练的做法是用 Toxiproxy 给 Redis 主从复制连接加上 1000ms 延迟，10 万用户以 200 并发登记，进行到第 20 秒时执行切主：先禁用复制和主节点代理把旧主隔离开，再 `docker kill` 杀掉旧主进程，随后把从节点 `REPLICAOF NO ONE` 升成新主，最后把应用流量切向新主。

注意一定要先断开复制链路再杀旧主：我们单独做过验证，如果只杀主节点容器，压在 Toxiproxy 延迟缓冲区里的复制字节依然会被代理送到从节点，造不出数据丢失的现场。

:::widget widgets/12-failover-drill.html height=1093

把本机与云主机两套环境的三轮普通切主结果放在一张表里对照（本机 3 轮演练在核对模式之前进行，两种模式主轮均全员回 200，`BROKER_CONFIRM` 全员入库，对照组分别缺了 20、113、23 人；云端 3 轮在核对模式合入之后进行，主轮 `BROKER_CONFIRM` 分别只有 5,645、80,819、5,365 人直接收到 200，其余人在补登后全部收到 200 并进入最终名单）：

| 环境与条件 | 对照组 `REDIS_STREAM` 收到 200 却缺席名单（人） | `BROKER_CONFIRM` 收到 200 却缺席名单（人） | `SYNC_DB` 收到 200 却缺席名单（人） |
|---|---|---|---|
| 本机 M1 Pro（10 万人，200 并发，3 轮） | 20、113、23 | 0、0、0 | 未在同窗口跑 |
| 云服务器 2 核 3.6 GiB（预热 2 万 + 主轮 10 万，200 并发，3 轮） | 32、126、90（中位数 90） | 0、0、0 | 0、0、0 |

翻开本机第 2 次演练的系统层快照，能看清那几轮演练里对照组丢人的具体位置：

| 本机第 2 次演练系统层拆解 | 对照组 `REDIS_STREAM` | `BROKER_CONFIRM` |
|---|---:|---:|
| 新主上少掉的去重位 | 2001 | 1281 |
| 切主时旧主 Stream 里已投递但未确认的 | 218 | 0 |
| 切主时旧主 Stream 里还没投递的 | 113 | 0 |
| 收到 200 却不在最终名单里 | 113 | 0 |

在这三轮本机演练里，对照组缺席人数与隔离时旧主 Stream 未投递条数相等（113 对 113，第 1、3 轮也是 20 对 20、23 对 23）。因为当时消费者继续运行，已经投递未确认的 218 条照常写进了数据库（若消费者同时故障未提交，这一段仍可能丢失），只有切主瞬间既没投递又没复制到从节点的登记才会丢。而 `BROKER_CONFIRM` 在本机少了 1281–1657 个去重位照样 0 丢失，因为名单的唯一来源在 RabbitMQ 磁盘和 MySQL 里。

云端正式复验还提供了核对模式代价的边界数据：三轮 `BROKER_CONFIRM` 主轮首次收到 202 的人数分别为 94,355、19,181、94,635（按每轮全部 10 万买家计，占比 19.181%–94.635%），从主轮结束到最后一位买家首次收到 200（包含补登安排）间隔 172.511、36.729、173.135 秒。

为什么第 2 轮的 202 比例比另两轮低这么多？把请求结束时间与升主确认时刻对齐后发现，第 2 轮从进入核对模式到退出只用了 57.384 秒（第 1、3 轮分别为 247.234 秒和 257.641 秒），在主轮结束前就恢复了正常模式。

升主确认后才收到主轮响应的买家三轮里分别有 100%、20.260%、100% 拿到 202（第 2 轮 94,673 人中 19,181 人拿 202，75,492 人直接在主轮内拿到 200）。核对模式持续时间与补登节奏合在一起，让最后一位拿到 200 的时刻从三十多秒跨到近三分钟。

最后回答前面互动框留下的疑问：主从两边都开着 AOF（`appendonly yes`，`appendfsync everysec`），为什么切主还是照样丢人？因为 AOF 管的是同一个节点崩溃重启时从自己的本地磁盘文件里恢复数据；切主之后应用全部切到了新主上，那些压根没复制到从节点的写入就算躺在了旧主的 AOF 里，新主也不会去读它。

### 4.4 切主后换款式：核对模式拦住错款 200

为了实测 3.7 节的串款漏洞，另建换款演练场次：在切主瞬间比对旧主和新主的 BitMap，找出新主上丢失去重位的用户，代理切到新主后让这批人以 50 并发换另一个款式提交，最后把每个用户所有 200 响应的回显款式和数据库最终款式核对并按用户去重：

| 环境与版本 | 轮次 | 丢失去重位后换款表现 | 任一次 200 回显与库里款式不一致（人） |
|---|---|---|---|
| 本机：加核对模式之前 | 1 | 1795 人换款全部拿到 200 与新款式 | 1795 |
| 本机：加核对模式之后 | 3 | 1082 / 582 / 353 人换款（1082 / 581 / 352 人回 202，后两轮各 1 人 409） | 0、0、0 |
| 本机：对照组 `REDIS_STREAM` | 1 | 313 人全部回 200 | 313 |
| 云主机：`BROKER_CONFIRM` | 3 | 306 / 457 / 384 人换款全部回 202 | 0、0、0 |
| 云主机：对照组 `REDIS_STREAM` | 3 | 402 / 383 / 349 人换款（390 / 383 / 349 回 200） | 390、383、349（中位数 383） |

其中云端对照组那 390 / 383 / 349 人统计的是任一次 200 回显错款的去重人数（仅看换款那一次请求回显错款分别为 239 / 298 / 200 人）。本机加核对模式后，主轮里分别有 81,182、81,045、91,650 人先拿到 202，最后一位拿到 200 比主轮结束晚了 85.5、133.1、129.3 秒。此外由于本地压测机上消费者跟得很快，演练里换款时第一条往往已经落库；第一条还在队列里排着就发起换款的极端边界是由集成测试 `RegistrationFailoverSkuIntegrationTest` 停掉消费者后专门验证的。

### 4.5 截止后对账与数字的适用范围

本机压测的 6 轮在截止前最后一次查询（距截止还剩 974–979 ms）时库里就已经有 100,000 行，说明消费端在截止前就已经追平；开抽前检查都在截止后 15.1–15.3 秒通过静置期和就绪检查。主轮期间按秒采样 `ok200 - dbRegistrations` 的峰值在 `BROKER_CONFIRM` 50 / 200 / 500 并发下分别是 449、598、300 人。云端切主 15 场最终也全部对账通过。

把这组数字带进项目总结或简历时，要同时交代清楚下面五条适用范围：

- **本机 QPS 受限于单机 CPU**：宿主机 CPU 占满 94%–97%，且在另一组修复前后的高负载测试中，同一份代码间隔 10 分钟跑两次曾测出 1267 QPS 与 359 QPS 的剧烈波动（低值那轮还出现了 2 次客户端超时和 2 次 202），因此本机吞吐数字只能用来做方案间相对比较，不能当成中间件极限容量。
- **两套环境数据不混用**：本机测了三档并发 QPS/P99 与初始切主；云主机测了 2 核 3.6 GiB 下的正式切主、换款与 `SYNC_DB` 切主一致性，没有复测三档并发 QPS，也没有单测 `SYNC_DB` 的吞吐瓶颈。
- **未测出本机截止后大积压的排空曲线**：本机吞吐下消费者一直追平，没造出截止后还剩几万条积压再排空的耗时曲线（云端核对模式持续时间虽有记录，但也只是该配置下的切主后观察）。
- **切主方式单一**：演练只测了 1000ms 复制延迟、第 20 秒手动断代理并强杀旧主的场景，没有演练旧主重新加回或 Sentinel 复杂网络分区。
- **RabbitMQ 单节点局限**：0 丢失结论只针对 Redis 切主，RabbitMQ 自身宕机没有演练。

## 五、面试怎么讲

### 5.1 先抛半分钟大白话钩子

面试官让你讲讲这个登记模块时，白板上顺手画出 2.2 那张整体编排图（八个框、两条支路，外加主从之间一根异步复制），先用三四句大白话把踩的坑、怎么改和代价抛出去，其余实现名字和细节留给追问：

> 限量发售登记最怕界面告诉用户成功了，开奖名单里却没有他。我们在对照演练里测到，如果沿用 Redis 脚本返回即成功的做法，切主时三轮分别有 32 到 126 人收到 200 却不在最终名单里。所以我把正常新登记的成功确认点挪到了 RabbitMQ 写盘确认之后：请求先在 Redis 判截止和去重，等 broker 落盘确认再回 200，超时回 202 支持重发，后台批量写库提交后才确认消费。改完后本机和云端切主演练均为 0 缺席，代价是本机 200 并发下吞吐比只写 Redis 低一两成。

这段话相当于给面试官留个钩子（hook，或者你可以理解为埋下伏笔，方便对方往你准备好的方向追问）。下面按必拿和加分两档准备后续追问，必拿题靠讲透逻辑和边界就能拿稳，加分题留到深水区追问再用。

### 5.2 高频追问怎么接

**【必拿】问：为什么不能用同步写库，或者只用 Redis 的 `WAIT`？**

同步写库（`SYNC_DB`）虽然不会在 Redis 切主时丢人，但在结构上把开放和截止前的写入峰值直接打在了 MySQL 事务上，中间没有队列缓冲（项目实现了它用于一致性对比，但没有单测吞吐上限）。至于 Redis `WAIT`，它只能让同一条连接阻塞等至少一个从节点内存收到命令（超时还要再查实际确认副本数），并不能保证已经落盘，整组掉电仍受持久化配置影响；如果架构上还要再发 MQ，中间断了也得另写补偿，不如直接把成功判据落在 RabbitMQ 的持久化确认上。

**【必拿】问：用户拿到 200 和拿到 202 分别代表什么？为什么正常新登记刚收到 `POST 200`，立刻查 `GET /me` 还可能看到 `PROCESSING`？**

这是新手面试最容易答错的坑。对于正常新登记或重发确认成功的请求，`POST 200` 只代表 RabbitMQ 已经收下持久化消息并写了盘，不代表后台消费者已经把行写进 MySQL；因为 `GET /me` 查的是数据库，在消息还没被消费落库的那几十到几百毫秒窗口里，库里没有行但 Redis 去重位已经在了，所以 `/me` 会回 `PROCESSING`。

如果重复提交查到了库行，接口回的是 `200 ALREADY_REGISTERED`，这时 `/me` 就已经是 `REGISTERED`。而 `POST 202` 可能是这次没在 3 秒内拿到 broker 确认、还在冷却期内没重发，或者处在核对模式，所以用户再点时要先查库，库里没行且过了 3 秒冷却才按首次款式重发。

**【必拿】问：发给 RabbitMQ 的确认和消费端回的确认有什么区别？怎么保证消费端不丢数据、重复消息不报错？**

两者名字都叫 `basic.ack`，方向正好相反：发送端是 RabbitMQ 写盘后回给应用的确认，而且我打开了 `mandatory` 并先查 `basic.return` 再查 `isAck`（防止不可路由消息也被 broker 默默认成 ack）；消费端是应用把一批最多 500 条消息用 `INSERT ... ON DUPLICATE KEY UPDATE user_id = user_id` 提交进 MySQL 之后，再回给 RabbitMQ 的手动确认。

之所以写 `user_id = user_id` 不写 `id = id`，是因为同一批里如果夹着同一个人重发的两条消息，修改自增列会让整批报错；至于库整体不可用（如超时或只读），消费端会在本地退避重试不进死信，只把格式、校验或单行数据错误以及监听器兜底捕获的未预料运行时异常送进死信队列。

**【必拿】问：截止那一刻还在队列里排队的登记算不算数？怎么防止提前开抽漏人？**

算，判断截止在提交时就已经按 Lua 脚本里的 Redis 时间判完了（`SYNC_DB` 按应用 `Clock`），并把受理时间记进 `accepted_at`。为了防止截止前受理的消息没落完就冻结名单，除了管理员可查的 `draw-readiness` 接口，真正冻结名单的 `DrawRoster.freeze` 自己也会先检查条件：手动冻结未就绪回 `409 DRAW_NOT_READY`，自动冻结直接返回等下一轮。检查同时看五项基础条件（按对应时钟已过截止、过了 15 秒静置期、RabbitMQ 主/死信队列和对照组 Stream 采样都归零）加上附加业务检查，全部通过才按 `drop_id` 读取已落库名单冻结。

**【必拿】问：你的本机压测 QPS 才一千五左右，是不是太低了？**

直接报机器前提和瓶颈定位，不乱改数字：本机压测把应用、压测客户端和 Docker 虚拟机全挤在一台 M1 Pro 笔记本上，50 到 500 并发下宿主机 CPU 全在 94%–97%，三档 QPS 停在 1500 上下、只有 P99 跟着涨，同一份代码隔 10 分钟的高负载测试还能跑出 1267 和 359 QPS 的波动。所以这组 QPS 只用来比较两种方案的相对差距，不拿来当中间件容量。

**【加分】问：请求线程怎么做到不陪着等 3 秒确认？连不上 RabbitMQ 时为什么不会把线程池外的主线程也拖垮？**

接口返回 `CompletableFuture`，请求线程做完参数校验、发售行共享锁、Lua 脚本和必要的库查询后，把发送任务提交给 8 线程、2000 队列的有界线程池才释放回 Tomcat，同时在 `TokenRefreshInterceptor.afterConcurrentHandlingStarted` 清理 `ThreadLocal` 避免身份留在复用线程上。

之所以发送本身也要放进池子，是因为 Spring AMQP 的 `CachingConnectionFactory` 在一把锁里新建连接，一旦 broker 断网触发 2 秒 TCP 建连或 10 秒默认 AMQP 握手超时，直接在请求线程发消息会把 Tomcat 工作线程也锁在连接锁上。每个请求从本次 Lua 返回起算 3 秒发布确认预算，超时先由 `completeOnTimeout` 完成 future 再异步分派回 202（但不能中断已经阻塞在 socket 上的系统调用）。

**【加分】问：对照组切主时少了上千个去重位，为什么只丢几十到一百多人？开了 AOF 为什么救不了？**

本机第 2 次演练新主少了 2001 个去重位，但当时消费者继续运行，旧主 Stream 里已投递未确认的 218 条照常落库，最终缺席的 113 人正好等于切主瞬间旧主 Stream 里还没投递出去的 113 条（第 1、3 轮也是 20 对 20、23 对 23）。如果消费者同时崩溃没提交，已投递未确认的同样可能丢。至于 AOF，它只管同一个 Redis 节点崩溃重启时从本地磁盘恢复，切主之后应用连的是从节点升上来的新主，旧主 AOF 里的未复制写入新主不会去读。

**【加分】问：切主丢去重位后，用户换个款式再点，核对模式是怎么进、怎么退的？**

普通切主丢了首次记录后，哪怕新登记先查库也挡不住第一条还在队列里排队的情况。于是我在 `register.lua` 里读取 `INFO server` 的 `run_id`，只要默认模式窗口内收到提交时发现 `run_id` 与窗口记的 `runId` 不同（排除符合前提的未开放场次同节点重启），立刻记下 `verifySince` 切进核对模式：期间新登记确认了也只回 202 不回显款式，重复提交先查库并只在查到行时回答明确款式，`/me` 没查到行时带 `verifying=true` 提示等入库后再查。

后台 `RegistrationVerifyRecovery` 每 5 秒扫描候选发售，在 `verifySince` 过了 15 秒静置期且主队列和死信队列采样归零后，按数据库已有行覆盖重建 Redis 去重位与首次记录，再由 `verify_leave.lua` 分步校验检查开始时的 `verifySince`、当前进程 `run_id` 以及窗口 `runId` 均一致后退出。本机加核对前 1795 人错款 200，加后本机和云端各 3 轮全为 0。

**【加分】问：Lua 脚本串行执行、加上 key 都带 `{dropId}`，单场流量再涨十倍怎么扩？**

先报容器实测再讲扩展思路：本机压测时 `redis-master` 容器 CPU 只占 16%–21%，Redis 容器内单测 `INFO server` 加 `SETBIT` 的微基准也能跑到每秒 4.2 万–4.8 万次，当前单机瓶颈先在应用宿主机。如果未来真要扩到 Redis Cluster 接单场十倍洪峰，因为 `{dropId}` 把整场发售绑定在单个哈希槽上，需要把去重键按用户 `id` 分段换用不同的 hash tag（例如 `{dropId:shard}`），同时把窗口截止判断和核对模式状态同步拆分到每个分片上，这部分目前停在方案推演，仓库尚未实现。

**【加分】问：RabbitMQ 或 Redis 自己整组挂了怎么办？**

分两个依赖交代实测与边界：RabbitMQ 断连或触发阻塞标记时，未进入发布的请求直接在 3 秒发布确认预算内按超时或阻塞降级回 202，不会误报成功；但当前演练用的是单节点 classic 队列，线上高可用部署可选三节点集群加 quorum 队列，Broker 自身宕机目前未演练。

至于 Redis 整组不可用，对携带 token 的受保护接口，拦截器读 Redis 抛出可归类的依赖异常（连接异常可能立即抛出，命令超时最多等 2 秒）并留下不可用标记后，会由 `LoginRequiredInterceptor` 统一返回 `503 SERVICE_BUSY` 并附带 `Retry-After: 1` 头。

### 5.3 简历怎么写

下面按默认的潮玩外壳给出一长一短两个版本，分别写清普通切主与换款两组演练场次以及两套环境的各自条件，不把云端和本机的数据混成同一次运行。

完整版：

> 登记洪峰与截止对账：针对限量发售登记洪峰及切主后提示成功却缺席名单的公平问题，用 Redis Lua + BitMap 原子完成统一时钟截止判定与一人一签去重；将正常新登记确认点后移至 RabbitMQ 持久化确认，超时回 202 并支持冷却期防放大与按首次款式重发，消费端批量落库提交后确认，截止后过 15 秒静置期且队列排空方允许冻结开抽，并设计基于 Redis `run_id` 比对的核对模式拦截切主丢位后的换款错回。在 2 核 3.6 GiB 云主机每轮 10 万人、主轮并发 200（换款另建场次以 50 并发提交）、复制延迟 1 秒、补登后对账的正式演练中，普通切主 3 轮对照组 `REDIS_STREAM` 分别有 32/126/90 人提示成功却缺席名单，换款 3 轮对照组分别有 390/383/349 人任一次 200 回显与库内款式不符，本方案两类 3 轮均为 0；代价是本机 M1 Pro 200 并发下吞吐低 12.6%–21.4%、P99 高 42.3–123.4ms，且云端切主期间主轮有 19.181%–94.635% 买家先拿 202。

精简版：

> 登记链路改为 Redis Lua 统一时钟去重 + RabbitMQ 落盘确认后回 200，超时回 202 支持按首次款式重发，切主进核对模式防串款；在 2 核 3.6 GiB 云主机 10 万人、主轮并发 200（换款并发 50）、复制延迟 1 秒、补登后对账下，普通切主 3 轮缺席与换款 3 轮任一次错款均从对照组 32–126 人、349–390 人降至 0，本机 200 并发吞吐代价为 12.6%–21.4%。

写进简历前再自己默对一遍：32/126/90 与 390/383/349 来自云主机各自 3 轮正式复验，12.6%–21.4% 与 42.3–123.4ms 来自本机四组 200 并发对照。如果你自己在本地或云机器重跑了压测，换成你自己的机器规格和实测数字。
