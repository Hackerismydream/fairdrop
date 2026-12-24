# 设计说明

这篇写已经实现的部分为什么这样设计：表结构的取舍、外壳扩展点、登录和鉴权、管理接口、登记链路，以及已知的不足和与黑马点评的差异。整个产品（包括还没写的部分）的需求、库表和架构见 [requirements.md](requirements.md)、[database.md](database.md)、[architecture.md](architecture.md)。

接口的路径和错误码见 [api.md](api.md)，命令和真实输出见 [getting-started.md](getting-started.md)，测试和压测见 [testing.md](testing.md)、[benchmark.md](benchmark.md)。

## 设计要点

### 表结构

`src/main/resources/db/schema.sql` 一共五张表。表名都加了 `fd_` 前缀，因为 `user` 是 MySQL 关键字，`drop` 是保留字。

| 表 | 主要字段 |
|---|---|
| `fd_user` 用户 | 自增 id、手机号（唯一）、昵称、角色 USER/ADMIN、`real_name_hash`（唯一，允许 NULL） |
| `fd_store` 门店 | 名称（唯一）、x（经度）、y（纬度）、地址、营业开始和结束时间、是否启用 `enabled` |
| `fd_drop` 发售 | 标题、外壳、开放时间、截止时间、抽签时间、付款窗口分钟数、状态 |
| `fd_drop_sku` 发售款式 | 发售 id、款式名、总名额 |
| `fd_registration` 登记 | 发售 id、用户 id、款式 id、受理时间；`(drop_id, user_id)` 唯一索引 |

几个取舍：

- **发售状态只记生命周期**（DRAFT / PUBLISHED / DRAWN / CANCELLED）。「未开始 / 登记中 / 已截止」不落库，由服务端时钟和开放、截止时间现算。这样不需要定时任务去翻状态，也就不会出现定时任务晚跑几秒、截止后还能登记的问题。
- **时间统一用业务时区 Asia/Shanghai**。应用里所有「现在」都来自同一个 `Clock` bean；MySQL 容器的 `default-time-zone` 也是 `+08:00`。
- **登记表有两个时间**：`accepted_at` 是 Redis 受理时的时间，`created_at` 是落库时间。登记走「受理 → MQ → 批量落库」，两者会不同；判断是不是截止前登记的，只看 `accepted_at`。同步写库的 `SYNC_DB` 模式下，`accepted_at` 是应用的 `Clock` 判登记阶段的那个时刻，和 `created_at` 几乎同时。
- **不建外键**：按架构约定，每张表只归一个模块读写，建了外键，库就把两个模块绑在一起了。关联完整性由应用保证。这个项目不做分库分表。
- **用 CHECK 约束兜底**：比如开放时间早于截止时间、名额大于 0、经纬度在 Redis GEO 的合法范围内。

### 外壳扩展点

`com.fairdrop.skin` 下有三个接口。每个外壳为每个接口各提供一个实现，`skin()` 返回外壳 id。

| 接口 | 作用 | 潮玩的实现 | 现在的状态 |
|---|---|---|---|
| `EligibilityPolicy` | 谁能登记 | 完成实名才能登记 | 已实现，资格检查接口和登记接口在用 |
| `QuotaBucketing` | 名额怎么分桶 | 按款式分（REG-6 不做），读取发布快照里的款式名额 | 冻结名单和桶内排名 |
| `FulfillmentMethod` | 怎么履约 | 到店提货 `STORE_PICKUP` | 骨架；门店分时提货一章用 |

球鞋外壳（`sneaker`）的三个实现和潮玩规则一样，每个鞋码是一个 SKU，按鞋码分桶。

`SkinRegistry` 按配置 `fairdrop.skin` 选实现，默认值是 `trendy-toy`。配置的外壳缺少任何一个实现，或者有两个实现，应用启动时就失败，错误信息里会列出可选的外壳。

加一个外壳的做法：新建 `skin/<外壳>/` 包，为三个接口各写一个 `@Component` 实现，然后改配置 `fairdrop.skin=<外壳 id>`。

### 依赖暂时不可用

Redis 命令超时、连不上、只读和加载中，以及 MySQL 取连接失败，统一由 `DependencyFailures` 从异常链识别。全局异常处理器回 503 `SERVICE_BUSY`，让客户端按 `Retry-After` 等待后重试。WARN 记录路由模板、匹配的异常、底层原因和第一个业务栈帧，供压测后分辨故障位置。死锁、语句超时、脚本出错等仍走 500 和完整堆栈。登记等待 broker 确认到期仍回 202，日志按排队、取通道、发送、等确认记录各段耗时。如果 MVC 异步请求本身超时，单独回 503 `ASYNC_TIMEOUT` 并记 ERROR。

### 登录和鉴权

- **验证码**：
  - 6 位，用 `SecureRandom` 生成，5 分钟有效。
  - 同一手机号 60 秒内只能发一次：用 `SET NX EX` 一条命令同时完成判断和记录。
  - 校验和删除在一个 Lua 脚本里原子完成，用过即失效。
  - 最多试错 5 次，超过后这个验证码作废。
  - 三个 key 用 `{手机号}` 作 hash tag，在 Redis Cluster 下落在同一个 slot。
- **Token**：
  - 32 字节随机数，base64url 编码。
  - 在 Redis 里存成 Hash，记录用户 id、昵称、角色。
  - HSET 和 EXPIRE 放在同一个 MULTI 里，不会留下没有过期时间的 token。
  - 有效期 30 分钟。读到身份后尝试续期，续期命令遇到暂时故障时仍使用已读到的身份。如果只是 EXPIRE 的回复晚到，Redis 可能已经续期。
- **双拦截器**：
  - 第一层 `TokenRefreshInterceptor` 拦所有请求，从不拦截。带了有效 token 就续期，并把用户放进 ThreadLocal；`afterCompletion` 里清理 ThreadLocal。
  - 登记接口是异步的（返回 `CompletableFuture`）。请求线程交出去时 `afterCompletion` 不会被调用，所以在 `afterConcurrentHandlingStarted` 里也清一次。异步结果回来后的二次分派（ASYNC）不再查 token、不再判登录：第一次分派已经判过了。
  - 读取 token 遇到暂时故障时，第一层给当前请求标记 `AUTH_UNAVAILABLE`。公开页照常按匿名返回，第二层对受保护和管理接口回 503。401 会让客户端清理登录态，只有能确定未登录时才适用。
- **管理接口**：
  - 路由在 `/api/admin` 下的接口一律要求 ADMIN，不看 `@PublicApi`。
  - 判断依据是 Spring 匹配上的路由模板，不是原始 URL。`/api;x=1/admin/drops`、`/api//admin/drops` 这类写法照样会路由到管理接口，按字符串前缀判断就会被绕过；测试里专门覆盖了这几种写法。
  - 角色在登录时写进 token，改了角色要重新登录才生效。
- **实名**：
  - 证件号先检查格式和校验位，再算 `HMAC-SHA256(服务端密钥, 证件号)` 存进 `real_name_hash`。证件号和姓名明文都不落库，校验失败的响应里也不回显证件号。
  - 不用普通 SHA-256，是因为身份证号的取值空间小，库被拖走后可以逐个枚举还原；HMAC 的密钥不进数据库。
  - 唯一索引保证一证一号；更新条件带 `real_name_hash IS NULL`，保证一号只能实名一次。
  - 演示限制：没有接第三方实名核验服务，只能挡住手误，挡不住编造的号码。

### 管理接口的设计

门店和发售各三层，每层只做一件事：

| 层 | 门店 | 发售和款式 | 做什么 |
|---|---|---|---|
| Controller | `AdminStoreController` | `AdminDropController` | 把请求变成参数（Bean Validation 在这一层），把返回值变成响应 |
| Service | `StoreService` | `AdminDropService` | 事务和规则：什么状态能做什么、错误码 |
| Mapper | `StoreMapper` | `DropMapper`、`DropSkuMapper` | 只有 SQL |

几个取舍：

- **门店只停用、不删除**：后续章节的提货预约、核销记录会按 `store_id` 引用门店，表之间又没有外键。删了门店，这些记录就查不到门店名和地址了。停用还能恢复，删除不能。代价是停用的门店仍然占着名字（门店名唯一），而且多了一列，开发库要迁移（见 [getting-started.md 的「用管理接口建一场发售」](getting-started.md#用管理接口建一场发售)）。
- **400 和 409 分开**：
  - 400：请求本身不合法。必填、长度、取值范围用 Bean Validation 校验，和表上的 VARCHAR 长度、CHECK 约束保持一致：漏拦的话，数据库拒绝写入，用户拿到的是 500。字段之间的先后关系（营业开始早于结束，开放 < 截止 ≤ 抽签）写成请求对象上的 `@AssertTrue`，走同一个 400。
  - 409：请求没问题，和数据现在的状态冲突，比如重名、不是草稿、发布前检查不过。
- **唯一性交给唯一索引**：门店名、同一场发售里的款式名都是撞上 `uk_store_name`、`uk_drop_sku_name` 之后再转成 409 / 400，不先查一遍「有没有同名的」。两个请求同时查，都查不到，接着都插入，先查后插挡不住。
- **状态变化都是条件更新**：`UPDATE fd_drop SET status = 'PUBLISHED' WHERE id = ? AND status = 'DRAFT'`，影响 1 行才算这一次改成了。判断和修改在同一条语句里，同时来的请求被 InnoDB 行锁排成队，后一个看到的是前一个改完的状态。先 SELECT 状态、在 Java 里判断、再 UPDATE 的话，两个请求可能都读到 DRAFT。改草稿（`AND status = 'DRAFT'`）和取消（`AND status IN ('DRAFT', 'PUBLISHED')`）也一样。测试里 10 个请求同时发布同一场草稿，1 个 200、9 个 409。
- **发布先改状态、再检查**：在同一个事务里，先做上面的条件更新拿到行锁，再按库里的数据检查：时间先后、截止时间还没过（应用的 `Clock`）、至少一个款式、每个款式名额大于 0。检查不过就抛异常，整个事务回滚，状态还是草稿。反过来先检查后更新，检查完、更新前，草稿可能刚被别人清空了款式。
- **事务边界**：
  - 新建草稿：一行发售加 N 行款式，`@Transactional`。款式写入失败（款式名重复），前面写进去的发售跟着回滚。
  - 改草稿：条件更新、删掉旧款式、插入新款式，`@Transactional`。失败时原来的标题和款式都还在。
  - 发布：用 `TransactionTemplate`，因为预热 Redis 要放在事务提交之后，边界得写在方法中间。拆成同一个类里的另一个 `@Transactional` 方法不行：类内部调用不经过 Spring 的代理，注解不生效。
  - 取消，以及门店的所有写操作：都只有一条 SQL，一条语句本身是原子的，不开事务。
  - 测试把 `@Transactional` 去掉试过：两个事务测试都会失败。
- **发布后预热登记窗口**：沿用登记链路的 `RegistrationGate.warm`，登记链路本身没改。放在提交之后：Redis 不归数据库事务管，回滚了也撤不回来。预热失败只记一条 warn，发布照样成功：库里已经是 PUBLISHED，这时报错的话，管理员重试只会拿到「不是草稿」。第一次有人登记时，`tryAccept` 会从库里把窗口补上。
- **已发布的发售整场不能改**：登记按 Redis 里预热好的窗口判时间，改库里的时间 Redis 不会跟着变；款式和名额是用户登记时选的。要改只能取消了重建。
- **取消不动 Redis**：登记接口每次先按库里的状态判断发售是否可见，取消之后直接 404，走不到 Redis。预热过的窗口留着，到期自己过期。
- **分页没用 MyBatis-Plus 的分页插件**：插件要另加依赖，而且没配好时 `selectPage` 不报错，只会悄悄返回全部行、`total` 为 0。现在一页就是两条 SQL，一条 COUNT，一条 `LIMIT ? OFFSET ?`，写在 Mapper 里。`size` 最大 100。
- **代价**：
  - 取消要等正在处理的登记放开发售行的共享锁。取消提交以后，新的登记一律回 404。
  - `total` 和这一页是两条语句查的，中间有人新建的话，两者可能差一行。
  - OFFSET 翻得很深会慢，MySQL 要先数过前面的行。管理端数据少，现在不处理。
  - 发布时判断「截止时间还没过」用的是应用本机的时钟，登记判窗口用的是 Redis 的时钟。两边差几秒的话，离截止只剩几秒时发布的发售，可能一发布就截止了。
  - 改草稿是先删旧款式再插新款式。两个管理员同时改两场 id 相邻的草稿时，删除在索引上加的间隙锁可能互相等待，MySQL 判成死锁、回滚其中一个，现在会回 500，重试一次就好。没有测。

## 登记链路 v1

课程第 12 章「登记高峰和截止后的名单核对」的代码，包括登记接口、两种确认模式、批量落库和开抽前检查。压测和 Redis 切主演练的数字见 [benchmark.md](benchmark.md)。另有第三种确认模式 `SYNC_DB`（同步写库），是课程第 10、11 章用的基线，见下文[三种确认模式](#三种确认模式)。

### 一次登记怎么走

```
POST /api/drops/{dropId}/registrations   {"skuId": 1}
 │
 ├─ 发售对当前外壳可见、款式属于这场发售、用户存在      否 ─► 404 / 400
 ├─ 外壳资格规则（潮玩：完成实名）                      否 ─► 403，不占去重位
 ├─ register.lua：用 Redis 的 TIME 判窗口，SETBIT 去重，记下首次受理的款式和时间
 │     （执行脚本的 Redis 进程换过：进核对模式，下面三种结果都不按 Redis 说成功，见「切主之后：核对模式」）
 │     还没开放 / 已截止 ──────────────────────────────────────► 409
 │     新登记（去重位 0 → 1）：记首次受理，开始重发冷却 ──────┐
 │     去重位本来就是 1，这次换了款式 ─────────────────────────► 409 REGISTRATION_SKU_LOCKED
 │     去重位本来就是 1，款式一样 ─► 查库：有行 ─► 200「你已经登记过这场发售」（款式、时间取库里的）
 │                                       没行，冷却期内 ─► 202（不重发）
 │                                       没行，冷却已过 ─┤（上次没确认上，按首次受理的款式和时间重发）
 │                                                       ▼
 │       截止时刻 = 这次脚本返回 + confirm-timeout；请求线程把发送交给有界线程池，不等发送也不等确认
 │       发送线程：建连、拿通道、写进 socket；写之前已过截止时刻或连接被 broker 阻塞 ─► 不发
 │           截止前确认 ─► 200「登记成功」
 │           nack / 被退回 / 到点没确认 / 发不出去 / 池满 / 连接被阻塞 ─► 202「处理中，请稍后查看」
 ▼
队列 fairdrop.registration ─► 批量消费者：每批最多 500 条，凑一批最多等 1 秒
    ─► 一条多行 INSERT，(drop_id, user_id) 唯一索引兜底，重复的算已存在
    ─► 语句返回（自动提交）之后才 ack
    ├─ 数据类错误（DataIntegrityViolationException）─► 逐条写，只有坏行 nack ─► 死信队列 fairdrop.registration.dlq
    ├─ 其他错误（连不上、超时、死锁、只读 1290、磁盘满……）─► 整批退避重试，200ms 起翻倍、封顶 5 秒，不进死信
    └─ 消息格式不对 ─► nack ─► 死信队列
```

- **窗口用 Redis 的时钟判**：开放、截止时间预热进 Redis（启动时预热已发布、没截止的发售；漏了的在第一次有人登记时从数据库补上）。脚本里 `redis.call('TIME')`，所有应用实例看的是同一个钟。截止时间不含：`now == closesAt` 已经算截止。
- **先判窗口再判去重**：截止后一律拒收，去重位已经在的人也一样。这样截止之后不会再有新消息进队列，开抽前检查才站得住。
- **一人一签用 BitMap**：偏移量就是用户 id（稠密的自增编号），`SETBIT` 返回旧值，判断和记录是同一条命令。BitMap 的大小按最大用户 id 算，用户 id 到 1000 万时约 1.2MB（按 1 位一个用户算出来的，没有实测）。
- **换款式的 409 点名款式**：detail 是「你在这场发售已经选了「{款式名}」，登记后不能更换；登记状态请查看「我的登记」」，Problem Details 另带 `skuId`、`skuName`。款式名来自登记前判「款式属于这场发售」时一次查出的这场发售的全部款式（一场发售最多 20 个），不多查库；取不到名字时 detail 写「款式 {id}」，不带 `skuName`。三种确认模式都一样；核对模式下库里还没有行的那个分支不点名。
- **首次受理记录**：去重位只说明「受理过」，不说明受理的是哪个款式。新登记时同一个脚本里 `HSET reg:{dropId}:first <userId> "<skuId>:<受理毫秒>"`。之后的重发、「已登记」的回显、`/me` 的 PROCESSING 都用这一份，不用这次请求带来的款式和时间；这次请求换了款式，一律 409 `REGISTRATION_SKU_LOCKED`。不这样做的话，A 款的消息还在队列里排着时改选 B 款，重发 B 款拿到确认、回 200「登记成功 B」，库里留下的却是先落库的 A。
  - 这个 Hash 每个受理过的用户占一个字段，比 BitMap 大得多。实测（2026-11-28，Redis 7.4.12，`MEMORY USAGE <key> SAMPLES 0`，字段是用户 id 1..N，值是 `"<款式 id>:<13 位毫秒>"`，超过 512 个字段后是 hashtable 编码）：1000 人 64,312 字节，10 万人 7,172,984 字节；同样 10 万人的 BitMap 是 16,448 字节。更大的规模没有测。截止 30 天后和窗口、去重位一起过期。
- **切主之后：核对模式**（只有 BROKER_CONFIRM）：首次受理记录和去重位都在 Redis 里，切主时新主会少掉最近几百毫秒的写入。这些人换一个款式再提交，新主把这次当成新登记，确认后回 200「登记成功 B」，库里留下的却是先落库的 A：A 要么已经落库，要么还在队列里排在 B 前面。修复前的演练里，1795 个丢了去重位的人换款式，1795 人都是这样。新主自己分不清「真的新」和「丢了」，所以换了 Redis 进程之后，Redis 说的「新登记」和首次受理记录都不拿来回答成功：
  - **怎么发现换了进程**：登记窗口里记着 `runId`，是这场发售的数据一直写在哪个 Redis 进程上。脚本每次先读 `INFO server` 里的 `run_id`，和它不一样（切过主，或者重启过），就把 `runId` 改成当前进程、`verifySince` 记成现在，这场发售进入核对模式。核对期间又切了一次主也一样重记。预热不改这两个字段；窗口不在、库里却已经有这场发售的登记时，预热直接从核对模式开始。
  - **哪些发售会进**：脚本先判窗口，已截止回 409 截止、还没开放回 409 未开始，都走不到 `run_id` 的比对，所以已截止和未开放的发售不受影响。窗口开着的发售，换了进程以后第一个人登记时进。
  - **重启后才开放的发售不进**（开关 `verify.restart-exemption`）：重启前预热、重启后才开放的发售，旧进程活着的时候它还没开放，脚本对它只回过「未开始」，没受理过任何登记，也就没有东西可丢。开关打开时，`run_id` 不同、并且下面四项都对得上，才只把 `runId` 改成当前进程，不写 `verifySince`：
    1. 发售的 `opensAtMs` 不早于当前进程启动时刻的上界。`uptime_in_seconds` 是两个整秒相减，真正的启动时刻在 `[TIME 的秒 − uptime, TIME 的秒 − uptime + 1)` 里，脚本取 `(TIME 的秒 − uptime + 1) × 1000`，开放时间只会被判得更「早」；
    2. `INFO replication` 的 `role:master`；
    3. `master_replid2` 全是 0，`second_repl_offset:-1`；
    4. `INFO stats` 的 `total_net_repl_input_bytes:0`。

    `INFO` 只在 `run_id` 不同时多调，平常的路径不变。重启前窗口已经开着的发售照旧进核对模式：AOF 是 `everysec`，崩溃可能丢最后一秒的写入，脚本分不清正常关机和崩溃，按会丢处理。从节点被提升成主（切主）时，窗口开着的发售全部照旧进核对模式。对照组 `REDIS_STREAM` 不判这些。
  - **为什么是这四项**：用 `bench/redis-identity.sh` 实测了三种情况（2026-11-29，Redis 7.4.12，主节点 `appendonly yes`、`appendfsync everysec`、`aof-use-rdb-preamble yes`），每种都在事件刚发生和从节点重新连上（或者 10 秒后）各记一次：

    | 情况 | 命令 | `run_id` | `uptime_in_seconds` | `role` | `master_replid2` | `second_repl_offset` | `total_net_repl_input_bytes` |
    |---|---|---|---|---|---|---|---|
    | A. 正常重启 | `docker restart fairdrop-redis-master-1` | 变了 | 1，7 秒后 8 | master | 全 0 | -1 | 0 |
    | B. 崩溃重启 | `docker kill` 再 `docker start` | 变了 | 1，6 秒后 7 | master | 全 0 | -1 | 0 |
    | C. 从节点提升 | `docker exec fairdrop-redis-replica-1 redis-cli REPLICAOF NO ONE` | 没变 | 接着从节点的（26） | master | 旧主的复制 ID | 15 | 3983904（提升前就有，提升后不变） |

    A 和 B 从 AOF 加载后，`master_replid` 是新生成的，`master_replid2` 没有恢复成旧的复制 ID。A、B 在这几项上一样，所以脚本分不清正常关机和崩溃，上面「重启前已开放的照旧进」就是这个原因。C 在提升后 10 秒还是这个样子。
    另外在一次性的容器里试过：提升出来的主节点一直没有从节点连上，过了 `repl-backlog-ttl`（试的时候设成 3 秒，默认 3600 秒）以后，`master_replid2` 变回全 0、`second_repl_offset` 变回 -1，这两项就和重启出来的一样了；`total_net_repl_input_bytes` 不受影响，但 `CONFIG RESETSTAT` 会把它清零。所以四项一起判，任何一项对不上都不豁免。剩下的漏洞见[已知的不足](#已知的不足)。
    开关的默认值：代码里是 `false`，`application.yml` 里设成 `true`，依据就是上面三种情况能分开。原始命令和输出：

    <details><summary>bench/redis-identity.sh 的输出</summary>

    ```
    测试时间：2026-11-29 15:49:28，Redis server v=7.4.12 sha=00000000:0 malloc=jemalloc-5.3.0 bits=64 build=41e69bfad3e13021
    主节点参数：redis-server --appendonly yes --maxmemory 256mb --maxmemory-policy noeviction
    appendfsync：everysec，aof-use-rdb-preamble：yes

    --- 事件之前：主节点
    $ docker exec fairdrop-redis-master-1 redis-cli TIME
    1795938569 316921 
    $ docker exec fairdrop-redis-master-1 redis-cli INFO server   （只列 run_id、uptime_in_seconds）
    run_id:64990c3883ddaff93f5ec7781cf58a21fdc16e42
    uptime_in_seconds:10991
    $ docker exec fairdrop-redis-master-1 redis-cli INFO replication
    role:master
    connected_slaves:1
    master_replid:09da717979d79aa186a00ada1d1eea9f217c2cc3
    master_replid2:0000000000000000000000000000000000000000
    master_repl_offset:6252656
    second_repl_offset:-1
    $ docker exec fairdrop-redis-master-1 redis-cli INFO stats   （只列 total_net_repl_input_bytes）
    total_net_repl_input_bytes:0
    --- 事件之前：从节点
    $ docker exec fairdrop-redis-replica-1 redis-cli TIME
    1795938569 638007 
    $ docker exec fairdrop-redis-replica-1 redis-cli INFO server   （只列 run_id、uptime_in_seconds）
    run_id:53d2e6ab91fdd7e4e0f70b7432747d56418c7252
    uptime_in_seconds:8
    $ docker exec fairdrop-redis-replica-1 redis-cli INFO replication
    role:slave
    master_link_status:up
    connected_slaves:0
    master_replid:09da717979d79aa186a00ada1d1eea9f217c2cc3
    master_replid2:0000000000000000000000000000000000000000
    master_repl_offset:6252656
    second_repl_offset:-1
    $ docker exec fairdrop-redis-replica-1 redis-cli INFO stats   （只列 total_net_repl_input_bytes）
    total_net_repl_input_bytes:1327970

    === A. 正常重启：$ docker restart fairdrop-redis-master-1
    --- A 刚重启完：主节点
    $ docker exec fairdrop-redis-master-1 redis-cli TIME
    1795938571 157207 
    $ docker exec fairdrop-redis-master-1 redis-cli INFO server   （只列 run_id、uptime_in_seconds）
    run_id:4974b126de8273ecc33444253310f66e49cff6be
    uptime_in_seconds:1
    $ docker exec fairdrop-redis-master-1 redis-cli INFO replication
    role:master
    connected_slaves:1
    master_replid:874ee2e862d553072123d7cd067b4c78a48c292d
    master_replid2:0000000000000000000000000000000000000000
    master_repl_offset:0
    second_repl_offset:-1
    $ docker exec fairdrop-redis-master-1 redis-cli INFO stats   （只列 total_net_repl_input_bytes）
    total_net_repl_input_bytes:0
    --- A 从节点重新连上之后：主节点
    $ docker exec fairdrop-redis-master-1 redis-cli TIME
    1795938578 201537 
    $ docker exec fairdrop-redis-master-1 redis-cli INFO server   （只列 run_id、uptime_in_seconds）
    run_id:4974b126de8273ecc33444253310f66e49cff6be
    uptime_in_seconds:8
    $ docker exec fairdrop-redis-master-1 redis-cli INFO replication
    role:master
    connected_slaves:1
    master_replid:874ee2e862d553072123d7cd067b4c78a48c292d
    master_replid2:0000000000000000000000000000000000000000
    master_repl_offset:14
    second_repl_offset:-1
    $ docker exec fairdrop-redis-master-1 redis-cli INFO stats   （只列 total_net_repl_input_bytes）
    total_net_repl_input_bytes:0

    === B. 崩溃重启：$ docker kill fairdrop-redis-master-1 && docker start fairdrop-redis-master-1
    --- B 刚启动完：主节点
    $ docker exec fairdrop-redis-master-1 redis-cli TIME
    1795938580 292403 
    $ docker exec fairdrop-redis-master-1 redis-cli INFO server   （只列 run_id、uptime_in_seconds）
    run_id:ae0a640625afbb704d4e7b751a794676015117eb
    uptime_in_seconds:1
    $ docker exec fairdrop-redis-master-1 redis-cli INFO replication
    role:master
    connected_slaves:1
    master_replid:2f82bab88c03b1335a9b88a03a2d8912fcbea5a3
    master_replid2:0000000000000000000000000000000000000000
    master_repl_offset:14
    second_repl_offset:-1
    $ docker exec fairdrop-redis-master-1 redis-cli INFO stats   （只列 total_net_repl_input_bytes）
    total_net_repl_input_bytes:0
    --- B 从节点重新连上之后：主节点
    $ docker exec fairdrop-redis-master-1 redis-cli TIME
    1795938586 642983 
    $ docker exec fairdrop-redis-master-1 redis-cli INFO server   （只列 run_id、uptime_in_seconds）
    run_id:ae0a640625afbb704d4e7b751a794676015117eb
    uptime_in_seconds:7
    $ docker exec fairdrop-redis-master-1 redis-cli INFO replication
    role:master
    connected_slaves:1
    master_replid:2f82bab88c03b1335a9b88a03a2d8912fcbea5a3
    master_replid2:0000000000000000000000000000000000000000
    master_repl_offset:14
    second_repl_offset:-1
    $ docker exec fairdrop-redis-master-1 redis-cli INFO stats   （只列 total_net_repl_input_bytes）
    total_net_repl_input_bytes:0

    === C. 从节点提升：$ docker exec fairdrop-redis-replica-1 redis-cli REPLICAOF NO ONE
    --- C 提升之前：从节点
    $ docker exec fairdrop-redis-replica-1 redis-cli TIME
    1795938587 31178 
    $ docker exec fairdrop-redis-replica-1 redis-cli INFO server   （只列 run_id、uptime_in_seconds）
    run_id:53d2e6ab91fdd7e4e0f70b7432747d56418c7252
    uptime_in_seconds:26
    $ docker exec fairdrop-redis-replica-1 redis-cli INFO replication
    role:slave
    master_link_status:up
    connected_slaves:0
    master_replid:2f82bab88c03b1335a9b88a03a2d8912fcbea5a3
    master_replid2:0000000000000000000000000000000000000000
    master_repl_offset:14
    second_repl_offset:-1
    $ docker exec fairdrop-redis-replica-1 redis-cli INFO stats   （只列 total_net_repl_input_bytes）
    total_net_repl_input_bytes:3983904
    --- C 刚提升完：新主
    $ docker exec fairdrop-redis-replica-1 redis-cli TIME
    1795938587 533763 
    $ docker exec fairdrop-redis-replica-1 redis-cli INFO server   （只列 run_id、uptime_in_seconds）
    run_id:53d2e6ab91fdd7e4e0f70b7432747d56418c7252
    uptime_in_seconds:26
    $ docker exec fairdrop-redis-replica-1 redis-cli INFO replication
    role:master
    connected_slaves:0
    master_replid:94844fae60428740045fc2a2d472e7d2f6af40f4
    master_replid2:2f82bab88c03b1335a9b88a03a2d8912fcbea5a3
    master_repl_offset:14
    second_repl_offset:15
    $ docker exec fairdrop-redis-replica-1 redis-cli INFO stats   （只列 total_net_repl_input_bytes）
    total_net_repl_input_bytes:3983904
    --- C 提升 10 秒后：新主
    $ docker exec fairdrop-redis-replica-1 redis-cli TIME
    1795938598 133648 
    $ docker exec fairdrop-redis-replica-1 redis-cli INFO server   （只列 run_id、uptime_in_seconds）
    run_id:53d2e6ab91fdd7e4e0f70b7432747d56418c7252
    uptime_in_seconds:37
    $ docker exec fairdrop-redis-replica-1 redis-cli INFO replication
    role:master
    connected_slaves:0
    master_replid:94844fae60428740045fc2a2d472e7d2f6af40f4
    master_replid2:2f82bab88c03b1335a9b88a03a2d8912fcbea5a3
    master_repl_offset:14
    second_repl_offset:15
    $ docker exec fairdrop-redis-replica-1 redis-cli INFO stats   （只列 total_net_repl_input_bytes）
    total_net_repl_input_bytes:3983904

    恢复：bench/restore-redis.sh 之后从节点 role:slave master_link_status:up 
    ```

    </details>

  - **测试**：`RestartExemptionIntegrationTest`、`RestartExemptionOffIntegrationTest` 把窗口的 `runId` 改成别的值，模拟换了进程，开关开、关各测三种发售；`RestartExemptionRealRedisSlowTest`（`@Tag("slow")`，`make test-slow`）真的重启主节点、真的提升从节点。见 [testing.md](testing.md)。
  - **核对模式下怎么回答**：新登记照常发消息，确认了也只回 202，不带款式和时间，不查库。去重位已经在的提交先查库：有行就按行回答，款式一样 200「已登记」，不一样 409、提示和扩展字段里是库里的款式；没有行时，换了款式 409、不点名款式（不带 `skuId`、`skuName`），款式一样照常重发（冷却期内不发），确认了也只回 202。`/me` 不回显 Redis 里的款式。库里的一行写进去就不会再变，它就是最终款式。
  - **怎么退出**：`RegistrationVerifyRecovery` 每 5 秒检查一次：窗口记的是当前进程、从 `verifySince` 起过了 `settle-after-close`、主队列和死信队列都排空（和开抽前检查同一套查法）。满足了就按库把去重位和首次受理记录重建一遍（覆盖），再由 `verify_leave.lua` 核对 `verifySince` 和进程都没变之后删掉 `verifySince`。退出之后又按 Redis 回答。
  - 为什么不只是「新登记先查库」：A 还在队列里没落库时，查库查不到，B 照样拿到 200。别的做法和不选的原因见[课程第 12 章](https://huangtongxueh.com/fairdrop/12-registration)。
- **重发冷却**：同一个人一个 `confirm-timeout` 内最多发一条消息。新登记时同一个脚本里 `SET reg:{dropId}:resend:<userId> 1 PX <confirm-timeout>`，冷却从首次发送就开始；去重位已经在、库里没行时，脚本 `SET ... NX PX <confirm-timeout>`，拿到才重发，拿不到直接 202。冷却期内上一条要么还在等确认、要么已经在队列里，再发一条没有用；队列积压时不限的话，同一个人每点一次就多一条持久化消息。实测一个冷却 key 占 72 字节，到点自己过期。
- **受理时间是 Redis 的时间**：Lua 返回的时间随消息一起走，落库成 `accepted_at`；`created_at` 是落库时间。重发带的是首次受理的时间。
- **请求线程既不等确认，也不发送**：接口返回 `CompletableFuture`。发送在有界线程池里做（`publisher.threads` 个线程，队列 `publisher.queue-capacity`，都满了直接 202）。原因是 `CachingConnectionFactory` 在一把锁里新建连接：连接断了、新连接又握手不回时，并发的请求会在这把锁上排队，每个都要耗完 amqp-client 默认 10 秒的握手超时，Tomcat 线程被一起占住。
- **截止时刻从受理那一刻算**：截止时刻 = `register.lua` 返回时的 `System.nanoTime()` + `confirm-timeout`，计时在交给线程池之前就开始。排队、建连、握手、等确认都算在里面，到点没确认就是 202，之后才回来的确认不改结果。发送线程在消息写进 socket 之前再看一次：已经过了截止时刻，或者 broker 正阻塞着发消息的连接，就不发了（日志里有一行「登记消息放弃发送」）。`confirm-timeout` 必须小于 `spring.mvc.async.request-timeout`，否则启动失败。
- **broker 阻塞发消息的连接时直接 202**：内存或磁盘到了水位，broker 会对发消息的连接发 `connection.blocked`。代码在发消息的连接上挂了 `BlockedListener`，收到之后新的登记不再往这条连接里写，直接 202；收到 `connection.unblocked`、连接关闭或重建时清掉这个状态。

### 三种确认模式

配置项 `fairdrop.registration.ack-mode`：

| 模式 | 什么时候告诉用户成功 | 去重位已经在（`SYNC_DB`：已经登记过） | 怎么落库 |
|---|---|---|---|
| `BROKER_CONFIRM`（默认） | broker 确认收下持久化消息之后；Redis 切过主之后（核对模式）只有库里有行才说成功 | 换了款式 409；先查库：有行算已登记，没行且冷却已过，按首次受理的内容重发并等确认，冷却期内 202 | RabbitMQ 批量消费者 |
| `REDIS_STREAM`（对照组） | Lua 脚本返回就算，没有核对模式 | 换了款式 409；否则直接回已登记，款式和时间取首次受理记录 | 同一个 Lua 里 XADD，消费组 XREADGROUP 批量读 |
| `SYNC_DB`（同步写库，课程第 10、11 章的基线） | 请求线程里 INSERT 提交之后；不会回 202 | 没有去重位：INSERT 撞上 `(drop_id, user_id)` 唯一索引就查库，款式一样 200 已登记（款式和时间取库里的），不一样 409 | 请求线程里一条 INSERT，自动提交 |

对照组就是原版黑马点评秒杀的做法（Lua 里 `XADD stream.orders`，脚本返回就算下单成功）。用户看到「成功」时，这条登记只在 Redis 主节点的内存里。主节点在复制和落盘之前宕机，用户看到了成功，库里却没有这条登记。切主演练实测过：对照组三次分别丢了 32、126、90 人，BROKER_CONFIRM 三次都是 0，见[登记时切主](results/README.md#登记时切主)。

`SYNC_DB` 是最朴素的做法：课程第 10 章「第一版登记」讲它，第 11 章拿它压出基线。这个模式下登记接口换成 `registration/syncdb/` 下的 `SyncDbRegistrationController` 和 `SyncDbRegistrationService`。两个 Controller 的路由一样，按 `ack-mode` 只注册一个（`AckModeConditions`）。一次登记在请求线程里做完，Controller 是普通的同步方法，不返回 `CompletableFuture`：

```
POST /api/drops/{dropId}/registrations   {"skuId": 1}
 │
 ├─ 发售对当前外壳可见、款式属于这场发售、用户存在      否 ─► 404 / 400 / 401
 ├─ 外壳资格规则（潮玩：完成实名）                      否 ─► 403
 ├─ 按应用的 Clock 取「现在」（截到毫秒），判登记阶段   还没开始 / 已截止 ─► 409
 ├─ INSERT 一行，受理时间就是这个「现在」，自动提交 ──────────────► 200「登记成功」
 └─ 撞上 (drop_id, user_id) 唯一索引 ─► 查库：款式一样 ─► 200「你已经登记过这场发售」（款式、时间取库里的）
                                             款式不一样 ─► 409 REGISTRATION_SKU_LOCKED
```

- **截止和受理时间都看这台实例的 `Clock`**，不看 Redis 的 `TIME`。截止时间不含，`now == closesAt` 已经算截止。受理时间截到毫秒再判、再写：`accepted_at` 是 `DATETIME(3)`，多出来的微秒 MySQL 会四舍五入，截止前不到 1 毫秒受理的登记可能存成正好截止那一刻。
- **一人一签只靠唯一索引**：不先查「登记过没有」再插，同一个人同时提交几次，只有一条 INSERT 成功，其余撞唯一索引、回头查库回答「已登记」。连接是自动提交的，INSERT 返回时这一行已经提交，这时才回 200。
- **没有的东西**：不用 Redis 去重，不发 MQ，不回 202，没有重发冷却和核对模式。`/me` 只看库，只有 `REGISTERED`、`NOT_REGISTERED` 两种，`verifying` 总是 `false`。
- **先判资格再判阶段**，和另外两种模式的顺序一样：没实名的人在截止前后看到的都是 403。
- 开抽前检查在这个模式下按应用的 `Clock` 判截止和静置期，见下文[开抽前检查](#开抽前检查)；bench profile 的建发售、提前截止接口也按应用的 `Clock` 取「现在」。

切换模式（`REDIS_STREAM` 在本机跑通过；`SYNC_DB` 在本机是用 `bench/app.sh start SYNC_DB` 跑的，带 dev、bench 两个 profile）：

```bash
java -jar target/fairdrop-1.0.0.jar --spring.profiles.active=dev --fairdrop.registration.ack-mode=REDIS_STREAM
java -jar target/fairdrop-1.0.0.jar --spring.profiles.active=dev --fairdrop.registration.ack-mode=SYNC_DB
```

RabbitMQ 和 Stream 两种消费者在三种模式下都常驻：切换过模式的话，另一条通道里剩下的登记照样会落库，开抽前检查两条通道都看。

### 202 是什么意思

202 只说明「这次没拿到 broker 的确认」，不是失败，也不是成功：

- 到点没确认、等确认时连接断了、broker 回了 nack：消息可能已经进了队列，过一会儿会落库，也可能没进；
- 发不出去（连不上 broker）、被退回（不可路由）、发送线程池和队列都满了、连接正被 broker 阻塞、发送线程拿到通道时已经过了截止时刻：消息没进队列；
- 冷却期内的重复提交：这次没有发消息，上一条可能还在路上；
- 核对模式（Redis 切过主）下的新登记，以及库里还没有行的重复提交：消息照发，确认了也回 202。响应里不带 `skuId`、`acceptedAt`，提示是「处理中，最终款式以「我的登记」为准，请稍后查看」。

服务端日志能分清是哪一种（「未得到 broker 确认，返回 202」那一行的原因，以及「登记消息放弃发送」），用户这边看到的都是同一个 202。这几种情况去重位都已经占上了。所以前端拿到 202 之后，按 `GET /api/drops/{dropId}/registrations/me` 查，这个接口以数据库为准：

| 状态 | 条件 |
|---|---|
| `REGISTERED` | 库里有这条登记 |
| `PROCESSING` | 库里没有，但 Redis 去重位在：在路上，或者上次没确认上。带首次受理的款式和时间；核对模式下不带 |
| `NOT_REGISTERED` | 都没有。核对模式下提示「系统正在核对，刚提交过的请稍后再查」：去重位可能是切主丢的 |

响应里的 `verifying`：核对模式下的 `PROCESSING` 和 `NOT_REGISTERED` 是 `true`，其余都是 `false`（`REGISTERED` 以库为准，核对模式下也是 `false`）。前端靠它区分「核对中」和平常的处理中、未登记，不用从提示文字里猜。

用户再点一次登记（款式要和第一次一样）就会走「去重位已经在 → 查库 → 没行 → 冷却已过 → 重发」，拿到确认就是 200。冷却期内再点还是 202，不会多发消息。截止之前都可以这样补，截止之后不能再补。

### 开抽前检查

`GET /api/admin/drops/{dropId}/draw-readiness`（ADMIN）。下面全部满足，`ready` 才是 `true`；不满足的写进 `reasons`：

1. 按 Redis 时钟已经过了截止时间；
2. 截止后又过了静置期 `settle-after-close`（默认 15 秒）。截止前一瞬间受理的登记，确认可能还没回来，管理 API 的统计也还没刷新。发送的截止时刻最晚是「登记截止 + confirm-timeout」，过了就不再发，所以静置期过后这个应用不会再往队列里送新的登记（已经写进 socket 缓冲区的帧除外，见[已知的不足](#已知的不足)）；
3. 主队列、死信队列的 ready 和 unacked 都是 0（RabbitMQ 管理 API）。ready 还会用 AMQP 被动声明再查一次，取大的那个；
4. 对照组 Stream 的 pending、未投递数、死信长度都是 0；
5. 上面这些都查得到。查不到就当没排空。

响应里还有这场发售的数据库登记数 `dbRegistrations`，以及 Redis `BITCOUNT`。`BITCOUNT` 只用来和数据库对比做监控，不参与判断：202 的人也占着去重位，切主也可能丢位。

`SYNC_DB` 下第 1、2 条按应用的 `Clock` 判，因为这个模式的登记接口按它拒收；静置期等的不是确认，是截止前已经判过阶段、还没提交完的 INSERT。第 3 到 5 条不变：这个模式不往队列和 Stream 里写，平时都是 0，不用等；从别的模式切过来、里面还剩登记时照样要等排空。响应的字段不变，`redisTime` 照样是 Redis 的时间，`redisBitcount` 一般是 0。

队列和 Stream 是所有发售共用的。任何一场发售的消息没排空，这场也判成未就绪：判严了，但不会判松。

**为什么要静置期**：管理 API 的队列统计有延迟。2026-11-28 在本机实测过一次：Apple M1 Pro，Colima 虚拟机 4 vCPU、6GiB，RabbitMQ 4.3.6 单节点。测法是经管理 API 往持久化队列发 1 条持久化消息，每 50ms 查一次 `GET /api/queues/...`，记下 `messages_ready` 变化的时间，每种配置测 10 轮：

| 配置 | 发消息到统计变化 |
|---|---|
| 默认 | 4.23–9.27 秒 |
| `collect_statistics_interval = 1000`（compose 里用的） | 4.14–5.33 秒 |

默认静置期 15 秒 = 确认超时 3 秒 + 统计延迟最长约 5.3 秒 + 余量。测试 profile 里确认超时是 1.5 秒，静置期是 7 秒。核对模式的退出（见上文「切主之后：核对模式」）也等同一个静置期，从进入核对模式那一刻算。

### Redis key 和 RabbitMQ 拓扑

| key | 类型 | 内容 |
|---|---|---|
| `reg:{dropId}:window` | Hash | `opensAtMs`、`closesAtMs`（epoch 毫秒）；`runId`（这场发售的数据写在哪个 Redis 进程上）、`verifySince`（核对模式从什么时候开始，只有 BROKER_CONFIRM 写）；截止后 30 天过期 |
| `reg:{dropId}:bitmap` | BitMap | 去重位，偏移量是用户 id；截止后 30 天过期 |
| `reg:{dropId}:first` | Hash | 首次受理记录：字段是用户 id，值是 `<skuId>:<受理毫秒>`；截止后 30 天过期 |
| `reg:{dropId}:resend:<userId>` | String | 重发冷却，只有 BROKER_CONFIRM 用；`PX` 等于 `confirm-timeout`，到点自己过期 |
| `reg:stream` | Stream | 只有对照组写；字段 `dropId`、`userId`、`skuId`、`acceptedAtMs`；消费组 `fairdrop-registration` |
| `reg:stream:dead` | Stream | 对照组的死信 |

两种模式的脚本都带前四个 key（重发冷却只有 BROKER_CONFIRM 读写），都用 `{dropId}` 作 hash tag，在 Redis Cluster 下落在同一个 slot。对照组多带一个所有发售共用的 `reg:stream`，在 Cluster 下会报 CROSSSLOT，所以对照组只按单机 Redis 用。

加首次受理记录之前留下的去重位没有这条记录：脚本遇到这种情况，把这一次请求补记成首次受理。

RabbitMQ（启动时自动声明，都是 classic 持久化）：

```
交换机 fairdrop.registration（direct）──registration──► 队列 fairdrop.registration（x-dead-letter-exchange）
交换机 fairdrop.registration.dlx（direct）──registration──► 队列 fairdrop.registration.dlq
```

- 发消息用 correlated publisher confirm，带 `mandatory`。被退回的消息 broker 照样会回 ack，所以代码里把「被退回」判成失败。
- 发消息走单独的连接，broker 到内存或磁盘水位时阻塞的是发消息的连接，消费者不受影响。这条连接上挂了 `BlockedListener`，被阻塞期间登记直接 202。

测试 profile 里交换机和队列名后面都加 `.test`。

### 配置项

`fairdrop.registration` 下：

| 配置 | 默认值 | 说明 |
|---|---|---|
| `ack-mode` | `BROKER_CONFIRM` | 确认模式：`BROKER_CONFIRM`、`REDIS_STREAM`、`SYNC_DB`，见[三种确认模式](#三种确认模式) |
| `confirm-timeout` | `3s` | 从受理那一刻算，到这个时间还没确认就返回 202（排队、建连、握手、等确认都算在里面）；也是重发冷却的长度 |
| `settle-after-close` | `15s` | 截止后的静置期（`SYNC_DB` 下等截止前还没提交完的 INSERT） |
| `redis-retention` | `30d` | 窗口、去重位、首次受理记录在截止后保留多久 |
| `verify.recovery-interval` | `5s` | 核对模式多久检查一次能不能退出；`0s` 表示不在后台检查（测试 profile 里是 0，测试里手动调） |
| `verify.restart-exemption` | 代码里 `false`，`application.yml` 里 `true` | 换了 Redis 进程时，重启出来、没当过从节点的进程上，开放时间晚于它启动的发售不进核对模式，见[切主之后：核对模式](#一次登记怎么走) |
| `publisher.threads` / `publisher.queue-capacity` | `8` / `2000` | 发送线程池的线程数和排队上限，都满了直接 202 |
| `consumer.batch-size` | `500` | 每批最多多少条，上限 500；prefetch 跟它一样 |
| `consumer.batch-max-wait` | `1s` | 凑一批最多等多久 |
| `consumer.receive-timeout` | `100ms` | 等下一条超过这个时间，就先把手上的作为一批处理 |
| `consumer.db-retry-backoff` / `db-retry-max-backoff` | `200ms` / `5s` | 库整体写不进去（数据类错误以外的所有错误）时的退避：起始间隔，每次翻倍，封顶。一直重试到写进去，不进死信 |
| `stream.claim-idle` / `max-deliveries` | `30s` / `5` | 对照组：pending 超过 30 秒的认领过来重试，投递满 5 次进死信 |
| `management.url` | dev：`http://127.0.0.1:15674` | RabbitMQ 管理 API；dev 以外用环境变量 `FAIRDROP_RABBITMQ_MANAGEMENT_URL` |

## 已知的不足

- 抽签在内存排序。百万条登记未测，十万条的实测耗时见[抽签公示耗时](results/README.md#抽签公示耗时)。
- **每次登记还要查 2 次库**：带共享锁读发售状态，按主键查用户。款式走发售页缓存，未命中时多查一次。共享锁一直持有到 Lua 给出结果，所以登记和取消会互相等。
- **重发限了频，但没有限到零**：同一个人每个冷却期（`confirm-timeout`）最多发一条。队列积压得比冷却期久时，冷却过了还会再发，消费端的唯一索引把重复的吸收掉。冷却期内的 202 不说明上一条的情况。
- **确定失败时也要等满冷却期**：被退回、连不上这类「肯定没进队列」的失败，没有提前清掉冷却 key，用户要等满一个冷却期才能重发。清掉它要处理和下一次重发之间的竞态，现在没做。
- **换款式的 409 不会自己解开**：款式在首次受理时就定了。即使第一次是 202、消息根本没进队列，也只能按原来的款式重新提交，`/me` 返回原来的款式，409 的提示里也写了。要允许改款式，得另做一个改款接口。
- **切主之后的核对模式靠几个前提**：「Redis 丢了去重位和首次受理记录时，换款式又能拿到 200」已经修了（见上文「切主之后：核对模式」；演练里修复前 1795 人拿到错误的 200，修复后三次都是 0）。修法默认了这几件事，不满足时还是会错：
  - 切主前的消息先于切主后的消息落库。现在是单队列、消费者并发 1；改成多个消费者，或者消息被退回重投打乱了顺序，就不成立；
  - 登记窗口在切主前已经复制到从节点。开放前预热就是这样；窗口要是第一次有人登记时才懒加载的、又在复制延迟内切了主，新主上没有窗口、库里也还没有行，会被当成一场新发售；
  - 旧主不会回来。脑裂时应用要是又连回旧主，脚本看到的是旧主自己的 `run_id`，不会进核对模式；
  - 已经写进 socket 缓冲区、超时之后才到 broker 的帧（下面「发送挪出了请求线程」那条），也可能比退出核对模式还晚落库。
- **核对模式的代价落在用户身上**：从切主到退出，新登记一律 202，要再提交一次才拿到 200。退出要等主队列和死信队列都排空，洪峰里一直排不空，演练里核对模式一直持续到洪峰结束（修复后三次持续 93–229 秒，最后一个人拿到 200 比主轮结束晚 85–133 秒，修复前主轮一结束就都拿到了）。死信队列是所有发售共用的，一条死信没处理，所有在核对模式里的发售都退不出来。
- **Redis 重启以后，重启前已经开着的发售也进核对模式**：重启（正常关机和崩溃一样）会换 `run_id`。重启后才开放的发售在开关 `verify.restart-exemption` 打开时不进（默认打开，见上文「重启后才开放的发售不进」）；重启前窗口已经开着的照旧进，因为实测里正常重启和崩溃重启在 `INFO` 上分不开，崩溃又可能丢最后一秒的写入。开关关掉时，换了进程的开着的发售都进。
- **重启豁免认不出的一种从节点**：从节点被提升成主以后，一直没有从节点连上、过了 `repl-backlog-ttl`（默认 3600 秒），复制 ID 那两项就变回和重启出来的一样；这时再有人执行 `CONFIG RESETSTAT`，`total_net_repl_input_bytes` 也清零。这样的节点，脚本会把它当成重启出来的主节点，在它上面「开放时间晚于它启动」的发售不进核对模式。它的启动时刻是当从节点时的启动时刻，这种发售开放前的窗口来自旧主的复制，豁免它会漏掉切主丢的写入。要同时碰上「切主以后一个多小时没有从节点」和「有人清了统计」才会这样，没有为它改拓扑；担心的话把开关关掉。
- **重启豁免默认旧进程在当前进程启动之前就停了**：豁免的四项只看当前这个 Redis 进程自己的 `INFO`，看不到窗口里记的那个旧进程什么时候停的。同一个节点重启时，旧进程停了新进程才起，「发售在新进程启动之后才开放」就等于「旧进程没受理过这场发售的登记」。换成另一种切换就不成立：从备份或 AOF 拷贝提前起好一台备用实例（它从来没当过从节点），旧主在开放之后还在受理，然后应用切到这台备用实例。它和重启出来的主节点一样是从 AOF 加载起来的，按上面重启的实测，`role:master`、复制 ID 那两项、`total_net_repl_input_bytes:0` 都会对得上（这种情况没有单独测），开放时间也晚于备用实例启动，发售不进核对模式，旧主开放后受理的去重位和首次受理记录丢了也发现不了。现在的拓扑是一主一从、切主只提升从节点，没有这种备用实例；要用「从备份起一台新主」的方式切换，就把开关关掉。
- **退出核对模式时，整场发售的登记一次读进内存**：按库重建用的 `findAllByDrop` 不分页，10 万行时没有问题，更大的规模没测。
- **对照组没有核对模式**：对照组的定位就是原版做法，Lua 返回即成功。核对模式要求切主后先不说成功，等于改掉了这个本质，所以没加。对照组切主时本来就会「告诉了成功却不在名单里」（演练 20–113 人），丢位后换款式只是它的另一种表现。同样的演练测了一次（`redis-stream-drill-skuswitch-run1`）：313 人都有一个和库里不一样的 200，其中 52 人是主轮那次 200 错了（第一条跟着旧主丢了，换款式的那条落了库）。
- **首次受理记录占内存**：比 BitMap 大得多，实测 10 万人约 7.2MB（条件见上文「首次受理记录」）。
- **开抽前检查是全局的**：队列和 Stream 所有发售共用，一场发售没排空，所有发售都不 ready。
- **发送挪出了请求线程，还剩两个口子**：
  - 已经写进 socket 缓冲区的帧收不回来。broker 阻塞连接、网络卡住时，这些消息可能在恢复之后才进队列，甚至在静置期之后。用户那边早就拿到了 202，`/me` 会从 PROCESSING 变成 REGISTERED；但开抽前检查如果恰好在这之前判了 ready，这条登记就赶不上抽签。
  - 池里的线程可能卡在建连握手（amqp-client 默认 10 秒）或者通道的同步调用上。8 个线程全卡住时，新的登记在队列里排着，到点回 202；2000 的队列也排满之后直接回 202，直到连接恢复。请求线程不会被占住。
- **库写不进去时一直重试，没有上限**：数据类错误以外的错误都按「库暂时写不进去」处理，包括其实不会自己好的那种（比如 SQL 写错、账号权限被收回）。这时消费者一直卡着，开抽前检查一直是 false，只有日志里的 warn，现在没有告警。
- **对照组多实例时，长时间停库可能把消息送进死信**：单实例时消费线程卡在写库里，不会认领 pending 消息；多实例时，别的实例会把 pending 超过 `claim-idle` 的消息 XCLAIM 过去，每认领一次投递次数加 1，实例够多、停得够久就会到 `max-deliveries`，进死信 Stream。没有测。
- **改了发售时间，Redis 里的窗口不会自动跟着变**：管理接口只能改草稿，草稿还没有预热进 Redis；发布之后整场不能改，要改只能取消了重建（见[管理接口的设计](#管理接口的设计)）。能改已发布发售截止时间的只有 bench profile 的提前截止接口，它改完调了 `RegistrationGate.warm`。以后要加「改已发布发售的时间」，也要在改完之后调它。
- **截止前最后几秒拿到 202、又没来得及重试的人，这次登记就没了**：去重位占着，库里没有，`/me` 一直是 PROCESSING。截止前一个冷却期内拿到 202 的人，冷却过了也已经截止，重试不了。排空之后，开抽前检查里 `redisBitcount` 减 `dbRegistrations` 就是这类人数（切主丢过位的话会偏小），现在只展示、不告警。
- **死信没有重放工具**：死信队列不空时开抽前检查一直是 false，现在只能人工处理。
- **单节点 classic 队列**：确认只说明这一个节点写了盘。生产上应该是三节点集群 + quorum 队列。
- **`SYNC_DB` 的截止看各实例本机的时钟**：几台实例的时钟差几百毫秒，截止点就差几百毫秒；开抽前检查看的也只是被调用的那台实例的时钟。
- **`SYNC_DB` 的静置期不保证等到所有 INSERT**：判过阶段以后，INSERT 还要从连接池拿连接，洪峰时可能排队（HikariCP 默认最多等 30 秒），比 15 秒的静置期长。这样的登记受理时间在截止前，提交却在开抽前检查通过之后。没有测。
- **压测数字受本机环境限制**：所有压测档位都把宿主机 CPU 压满了（平均 94%–97%），QPS 是这台笔记本加容器虚拟机的上限，不是 MySQL 或 Redis 的上限。在这个吞吐下消费端一直跟得上，「截止后积压多久排空」没测出有意义的数字。

## 和黑马点评的差异

| 原版的问题 | 本仓库的处理 | 验证方式 |
|---|---|---|
| 匿名用户能调用管理接口（拦截器里排除了 `/shop/**`、`/voucher/**` 等路径） | 默认拒绝，`@PublicApi` 显式放行；`/api/admin` 下按路由模板要求 ADMIN | `AdminAccessIntegrationTest`：匿名 401、普通用户 403、管理员 200，路径变形不能绕过 |
| 上传接口可以路径穿越 | 现在没有上传接口。计划：以后加上传时，文件名由服务端生成，不使用用户传入的路径 | — |
| 逻辑过期缓存未命中时直接返回 null，改一次商户详情页就显示「店铺不存在」 | 发售页缓存（本机 Caffeine 加 Redis）未命中时回源重建；发售不存在时照常返回 404 | `CacheCancellationIntegrationTest`；`bench/cache/smoke.sh` 起两个应用实例核对失效 |
| 写死 Windows 路径（`D:\...`） | 不读写本地文件；连接信息走 profile 和环境变量 | — |
| 验证码打到日志里 | 任何环境都不打日志；dev 只把验证码放进响应，并标明仅限 dev | `DevProfileIntegrationTest` 抓取测试期间的控制台输出，断言里面没有验证码和 token |
| 登出不删 token | 登出时 `DEL` 掉 token | `AuthFlowIntegrationTest`：登出后 Redis key 消失，同一 token 返回 401 |
| 秒杀下单在 Lua 里 `XADD stream.orders`，脚本返回就告诉用户成功，这时订单只在 Redis 内存里 | 默认等 RabbitMQ 确认收下持久化消息才算成功，确认不到返回 202「处理中」；原版做法保留成对照组 `REDIS_STREAM` | `RegistrationIntegrationTest`：不可路由、broker 断开、确认超时都返回 202，恢复后重试成功；`RedisStreamAckModeIntegrationTest` 跑对照组 |
| 秒杀时间窗在 Lua 外面用应用本机的 `LocalDateTime.now()` 判：多个实例的时钟不一致，截止点就不一致；判完到执行 Lua 之间还隔着一次查库 | 登记窗口在同一个 Lua 里按 Redis 的 `TIME` 判，和去重是一个原子操作 | `RegistrationIntegrationTest`：等 Redis 时钟过了截止时间，新登记和重复登记都是 409 |

另外改掉的几处：

- 验证码有发送限频、一次性使用、试错上限。
- ThreadLocal 在 `afterCompletion` 里清理，有测试覆盖。
- Lua 脚本文件名全小写：原版的 `unlock.lua` 和 `unLock.lua` 大小写不一致，打成 jar 或在 Linux 上会找不到。
- 公共配置里没有数据库密码。

## 抽签承诺与复算

用户从发售详情进入公示页，可在名单里按自己的匿名编号核对。详情按公开状态刷新，本人结果在状态切换时重新读取。已取消的登记保留原编号，公示页从取消记录原文展示原因和时间差。

发布事务保存规范 JSON 原文、SHA-256 和预计冻结时间。v1 使用 UTF-8、按键名排序、无缩进或分隔空白的 JSON。款式按数值 id 排序，时间固定为带毫秒的 +08:00。链的第 r 轮产生时间为 genesis + (r − 1) × period，原轮次 R 取第一个产生时间达到 drawAt 的轮次。提前量也进入快照，默认 10 分钟，test 和 bench 为 5 秒。bench 提前截止调用 draw 的 `closeForBench`，在一个事务里锁发售行、检查名单是否冻结、调 drop 缩短截止时间，成功后置空 `config_hash`。下次读取快照时按新截止时间、原链参数和原提前量补算。常规发布后不可改时间。

`freezeAt` 是按原轮次 R 承诺的最晚时刻，等于 R 的产生时间减去承诺提前量。每秒扫描的 runner 从 `freezeAt − fairdrop.draw.freeze-margin` 起尝试自动冻结，且必须已截止、readiness 通过。余量必须为正，只影响扫描开始时间，可独立于承诺提前量设置。默认与 bench 使用 2 分钟，test 使用 2 秒。排期时建议抽签时间至少为「截止 + 静置期 + 承诺提前量 + 自动冻结余量」。管理员可以在 ready 后提前冻结。冻结锁发售行，在 READ COMMITTED 隔离级别读取剔除名单和登记游标。入围名单排序后每批插入 1000 行。最后锁本外壳日志链头，记录承诺时间，以原轮次和“承诺时间加提前量所需的最早轮次”中较大的一个为实际轮次。实际承诺超过 `freezeAt` 就按原规则顺延轮次。取种、排名完成和公布时间使用与信标相同的应用时钟，租约仍由数据库计时。日志与两份名单在同一事务提交。

v1 匿名编号是 UTF-8 的十进制 `drop_id:user_id` 用 entry-pepper 计算 HMAC-SHA256 后的前 16 个小写十六进制字符。编号冲突则整次回滚。dev 使用演示值，其他部署从 FAIRDROP_DRAW_ENTRY_PEPPER 注入。entries.csv 包含 entry_ref,bucket_key,seats，exclusions.csv 包含 entry_ref,reason_code。两份文件分别按 entry_ref 升序， UTF-8 编码，无表头，每行以 LF 结尾，空名单为零字节。两个哈希分别取文件原始字节的 SHA-256。

FixedBeacon 的 randomness 是 UTF-8 字符串 `fixed:<种子>:<轮次>` 的 SHA-256。它到约定时间才供 runner 读取。快照内的链身份同时绑定固定种子、genesis 和周期，运行中改配置的实例无法替换先前承诺的源。seed 等于 randomness，HMAC 密钥是十六进制解码后的 32 个字节，消息为 UTF-8 的 `drop_id:entry_ref`。每桶按小写十六进制分数、匿名编号升序排名，前 K 名中签，保留全部候补。每批 1000 条的结果与 DRAWN 状态同一个事务提交。下一事务同时写 PUBLISHED 与发售 DRAWN，提交后触发 drawn 通知，送达后记 notified_at。提交后宕机或通知失败时，后续扫描按 dropId 补送，接收方要能重复处理。

公示日志绑定 draw.json 里不可变的 commitment 对象。drawJsonSha256 是该对象规范 JSON 的 SHA-256。每个外壳一条链，seq 从 1 开始，首个 prevHash 为 64 个 0。entryHash 输入按顺序为 prevHash、skin、seq、dropId、roundNo、drawJsonSha256、createdAt，各字段之间为 LF，最后无 LF。日志仅追加。外部提前保存快照、承诺和日志后，可以核对轮次并发现历史改写。无人留档时，控制整库的平台仍能重写整条链。复算只验证给定名单和种子产生的顺序，验证不了账号是否代表不同真人。FixedBeacon 仅演示时间门槛和复算，种子可预测。

dev 默认发布到 drand quicknet。runner 按快照里完整的链身份选择适配器，事务外向中继取实际轮次，核对轮次、签名的 SHA-256 和随机数，成功后短事务先锁发售再按状态、租约和认领者写入。服务与脚本均未验 BLS 签名。四个中继依次尝试。全部失败时按轮次和整条链退避（默认从 2 秒翻倍到 60 秒），等待原轮次；更改 fixed 的种子、起点或周期后旧快照需要原链参数才能继续。

同一条链上，公告在发布事务内追加轮号 0 的行，摘要取公告锚定 JSON 原文，绑定标题加换行加正文的哈希、配置哈希、校验结论及可选的放行记录哈希。已存档的链前缀可发现重写，改过又恢复的内容需要改动期间的证据。

取消事务依次锁发售、抽签、日志头，然后读取时钟。实际轮次产生时间减取消余量是截止，达到时拒绝。允许取消时把原因和承诺摘要写入取消记录，追加轮号 −1 的行并一并提交发售状态。公示与两份名单继续开放。记录时间由平台填写，事后补写一行可以通过前缀检查；要发现这种补写，需要可信的先前存档时间，且该时间已过记录上写的取消时间。

## 模型请求的并发、熔断与预算

1. 结构化层渲染提示词并对初次 messages 取 SHA-256。守卫先插 PENDING；唯一键冲突时复用终态，在途返回 IN_FLIGHT。
2. 按可用性、熔断、信号量依次准入。每次 HTTP 前再查总期限、熔断和预算。实例内每个功能独占一个信号量、一个滑动窗口熔断器；多实例总并发上限是单实例值乘实例数。半开只放一个探测请求，直接按结果收尾。
3. 每个功能按上海日期写一行 MySQL 预算。条件 UPDATE 在同一行原子核对请求数与金额，持久化的额度对所有实例生效。预留额取配置、调用方传入值和 token 上限公式的最大值。公式为最大输入 token 数乘已配置的最高输入桶单价，加最大输出 token 数乘输出单价，以微元向上取整。调用方负责确保输入上限，HTTP 请求用 max_tokens 封住输出。
4. 每次请求单独结账，结账和累加 attempts 在同一个短事务提交。2xx 按四桶计价；超时、5xx、缺 usage 按预留额估；连接失败和明确拒绝处理的请求退回金额。未配置价格的有效桶让记录成本为 NULL，预算仍扣预留额。跨午夜仍结在原来的预留日。三个功能共用 1 秒的建连超时，各自的单次请求超时分别为公告 25 秒、帖子 3 秒、客服 20 秒。启动时逐功能比较两者，建连超时大于或等于单次请求超时会打 WARN，因为请求定时器可能先结束并按预留额扣款。明确未连通、握手失败和 4xx 退款，402 单独记 HTTP_402 并计入熔断失败。请求可能已发出、响应头到达前被重置时按超时估扣。收到 2xx 后断流且缺完整正文时按预留额结账，结构化层按无效 JSON 处理。
5. 结构化层对可重试故障做有截止时间的退避；输出校验失败时只带校验路径和原因再问。已发过请求后遇到熔断，保留最后一次请求的超时、错误或解析失败。成功只保存校验后的结构化结果。
6. 各次写库独立提交。调用方应在事务外发起调用。进程中断遗留的 PENDING 由清理任务在过期后改为 ABANDONED，保留未结算的预算预留。

## 公告校验与发布锚定

创建公告、启动校验、申请和确认放行时，先锁发售行再检查草稿状态。校验先提交 RUNNING 记录和 draw 快照，再向网关发送公告及参考日期。每个非空抽取值附原文，程序使用同一套规则比较正式公告和评测样本。先做 NFKC 归一化和引文子串检查，再按分钟、整数、归一化款名和金额比对。v2 草稿快照直接提供款式价格（分），0 分也参加比较。历史 v1 缺价的款式显示 NOT_CONFIGURED。

发布时 PublishHook 在 draw 固定快照后运行。在最新公告的最新 DONE 校验中，哈希与当前配置相同且结论一致或已有双人放行，才能通过强制门槛。锚定对象记录校验 id、结论、配置哈希、标题和正文的哈希、放行记录哈希、发布时间。更新公告、追加轮号 0 日志和推进日志头一起提交。PublicationSection 使登记期、冻结期、已取消及已公布的公示均可读取相同原文。

用复算脚本可查出公告正文、锚定结论、放行记录事后修改或删除。连同整条日志重写时，需要与事先保存的日志比对。改回原状后，只有当时的核对或归档可作证。发布前模型实际说了什么、管理员身份、模型和提示词版本以及网页显示内容均超出锚定能证明的范围。公开接口从锚定原文读取结论、配置哈希和放行理由，管理员身份只留在内部表。

## 帖子审核、降速与冻结

同一事务插入帖子、规则版本和下次派发时间。转发按 publisher confirm 区分已投递和待重试。消费者用状态及旧 attempt 作条件领租约，提交后才调用网关，同一次 attempt 共用 callKey。租约内重复消息延到租约期满。进程在网关返回后退出时，过期后允许下一次 attempt。IN_FLIGHT 等待 4 分钟，超过尝试上限走关键词。管理员先完成判定时，消费者的条件更新影响零行。

审核链按规则、模型、关键词、人工的顺序处理。一条明确违规的帖子可由规则直接收起。模型只返回枚举。模型不可用时可疑或关键词命中转人工，其他放行。原文与候选号码留在业务侧。人工纠正会更新证据和回流数据。

Spring AMQP 3.2.12 的 `setConcurrentConsumers` 在运行中增加订阅，或对多余消费者发出取消订阅。已投递的消息仍可能在处理，因此实际并发收敛还取决于当前处理的耗时。这里每个消费者只预取一条。默认每轮检查结束 5 秒后再查窗口，进入时设为 1 个消费者、全局每秒 2 条。并发设为 0 时停止容器，尚未投递的消息留在队列。窗口结束恢复到 4 个消费者。代价是窗口内的审核延迟增加，演练从 broker 读取实际消费者数来核对。见 [并发设置](https://docs.spring.io/spring-amqp/reference/3.2/amqp/listener-concurrency.html) 和 [3.2.12 容器实现](https://github.com/spring-projects/spring-amqp/blob/v3.2.12/spring-rabbit/src/main/java/org/springframework/amqp/rabbit/listener/SimpleMessageListenerContainer.java)。

账号须已登记。回看期默认 90 天，PHONE 依据帖子创建时间在截止前关联，AUTHOR 可在截止后关联。放过以后新证据使线索重新待复核。冻结时在发售行锁内重算候选、未复核记录和证据撤销的剔除。冻结后的新证据记 LATE，已冻结的名单按原快照复算。

## 中签支付和递补

发布快照 v2 固定每个款式的价格。公布后独立扫描发单，发单时间加默认 72 小时作为整场递补截止，迟公布的发售仍有完整窗口。金额为零直接记已付款。

入账只允许待付款且 `expire_at > NOW(3)`。到期前点付款、通知到达时已过期的，会收到退款。每场付款窗口不同，classic 队列的逐条 TTL 会受队头阻挡，因此用状态和到期时间的联合索引扫描关单。本人放弃待付款单也触发关单。订单条件更新失败时用加锁读确定最新状态和退款原因。

关单与 BACKFILL 消息在一个事务提交。转发在事务外等待 broker 确认。消费事务先锁桶游标，再按数据库当前时间判截止；截止前关单、截止后处理的名额会释放给先到先得。同名额同轮重复投递跳过。最后一个候补获配后游标标为用完。整场递补结束后，先到先得开卖前读取最新用户集合。

## 先到先得的确认与库存

同一库存桶内，Redis TIME 判开售、按用户去重和减库存原子执行。broker 确认后将 R 改为 C，消费者将 R 或 C 认领为 P。补偿只回收超龄 R。调拨先写持久化凭据，再在不同桶各执行一次幂等脚本。单机主从只验证调拨正确性。

建场次先锁发售，等递补结束。款式可售等于已释放名额加累计补货减有效抢购订单。建单事务只在 sold 小于 quantity 时加一，关单工作先减 sold 再退回 Redis。应用在各个位置退出，或者 Redis 切主丢了写入，用户和库存的去向见下面两张表。

| 应用退出的位置 | 用户和库存的去向 |
|---|---|
| 扣减库存之前 | 没有占用，用户重试时重新购买 |
| 扣减之后，消息没发出去或确认不明 | 同一个人重试时重发原单号。过了宽限期的 R 先写补偿凭据，再由 Lua 退回一件；晚到的消息按凭据丢弃 |
| 消息确认之后，HTTP 响应之前 | 预留是 C，不补偿，用户能在订单列表里看到 |
| 消费者认领之后，事务提交之前 | 消息重投时核对场次。场次已经结算就记 RESERVATION_LOST，留给人工核对；已提交的订单按单号幂等 |
| 跨桶调拨已取出，还没加到目标桶 | 按 STARTED 凭据重做两步，源桶返回第一次取出的数量 |
| 关单已提交，Redis 还没退库存 | 按关单记录重放，退回一件并原子写下退还凭据。确认不了时记 RETURN_UNKNOWN，留给人工核对 |


| 切主时丢失的写入 | 对买家的影响 | 库存核对依据 |
|---|---|---|
| 整个预留 | 消费者记录 RESERVATION_LOST，个人页提示联系客服 | 订单未建立，留下单号供人工核对 |
| 认领 P | 有已提交订单时回到 P | 只在实际将 R 或 C 改回 P 时记录 REDIS_LOSS |
| 用户去重位 | 新单落库时发现已有订单 | 拒绝新单并退回它占的一件 |
| 一次扣减 | Redis 可能多放一件 | sold 上限拒绝超额建单，结算核对两边单号 |
| 补偿或退库 | 补偿凭据仍在，已退库的旧 P 可能重新出现 | 超龄 R 可重做补偿，旧 P 由结算记 ORDER_DIFF，下场用数据库重算 |
| 仅确认 C | 应用无法辨认是否已回复 200；认领先到则建单，超时补偿则个人页显示名额已退回 | 数据库只能确认最终有无订单，不能还原原来的 HTTP 响应 |

## 客服工具与确认

ACP 支持复用进程、流式增量、工具批准和会话恢复。业务身份由 Java 在挂载时绑定，模型只能提供工具的业务参数。公开规则提供按款式计算的名额和全局门店。订单、登记和抽签读各自模块的查询服务。候补位次取抽签时的名次，是否递补另查本人的订单。

放弃操作分两次。模型可以针对本人的待付款订单创建待确认单。粉丝按卡片核对款式、金额、截止时间，点击确认后，Java 有条件地认领确认单并进入 payment 的放弃服务。重复点击读回已有结果。转人工会关闭 AI 对话，已有卡片在有效期内仍可确认。

插件按租约和 fence 提交事件。失联后的旧进程即使恢复，也必须带当前 fence 才能续租、写入或释放。每个模型步骤的重试由网关结算，补丁关闭 dsh 的 llm-retry，避免同一步重复申请。
