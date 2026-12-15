# 架构设计

这份文档写代码怎么分层、模块之间怎么依赖、每个中间件干什么、外壳怎么扩展、怎么部署，以及登记、抽签、付款三条链路的时序。需求编号见 [requirements.md](requirements.md)，表见 [database.md](database.md)。

**状态标注**：只有两种。

- **已实现**：代码在 main 上，有测试覆盖。细节以 [README](../README.md) 和代码为准；
- **计划中**：只有设计，代码里没有。图里虚线框、虚线箭头是计划中的。

---

## 1. 分层

一个业务包里通常是这几层：

| 层 | 放什么 | 例子 |
|---|---|---|
| Controller | 把 HTTP 请求变成参数（顺带做 Bean Validation 校验），把返回值变成 HTTP 响应。不写规则，不写 SQL | `AdminStoreController`、`RegistrationController` |
| Service | 业务规则、事务边界、调 Redis 和 MQ | `StoreService`、`AdminDropService`、`RegistrationService` |
| Mapper | MyBatis-Plus 的 `BaseMapper`，加上它没有的几条 SQL（条件更新、分页、批量写入） | `DropMapper`、`RegistrationMapper` |
| 实体、视图 | 实体对应一张表；视图是接口返回的 record，不直接把实体返回出去 | `Drop` / `DropView`、`Store` / `StoreView` |

几条约定（**已实现**）：

- **错误统一走 `BizException`**：Service 抛 `BizException.conflict(...)` 这类异常，`GlobalExceptionHandler` 转成 Problem Details（`application/problem+json`），带一个 `code` 字段。参数校验失败也转成同样的格式，`errors` 里列出每个字段；
- **分页是两条 SQL**：一条 `COUNT`，一条 `LIMIT … OFFSET …`，写在各自的 Mapper 里，返回 `PageResult`。没有用 MyBatis-Plus 的分页插件：没配好时它不报错，只是悄悄返回全部行；
- **状态变化用条件更新**：`UPDATE … WHERE id = ? AND status = <当前状态>`，看影响行数，不先查后改（见第 8.2 节）；
- **「现在」只有一个来源**：应用里的时间都来自 `ClockConfig` 提供的 `Clock` bean（业务时区 Asia/Shanghai）。登记窗口例外，用 Redis 的 `TIME`（见第 8.4 节）；
- **登录态在拦截器里**：`TokenRefreshInterceptor` 读 token、续期、放进 `UserContext`；`LoginRequiredInterceptor` 默认要求登录，标了 `@PublicApi` 的才放行，`/api/admin` 下按 Spring 匹配到的路由模板要求 ADMIN。两个都在 `WebMvcConfig` 里注册。

现在不按这几层走的地方（**已实现**，记下来，暂时不改）：

- **登记包直接用发售包的 Mapper**：`RegistrationService` 用 `DropSkuMapper` 查款式；`RegistrationWindowWarmer`、`RegistrationVerifyRecovery`、`DrawReadinessService` 用 `DropMapper` 查发售。没有经过发售包的 Service；
- **`dev` 和 `bench` 直接用各包的 Mapper 写种子数据**：它们只在 dev、bench profile 下加载，`BenchController` 还直接插 `fd_drop` 和 `fd_drop_sku`；
- **`RegistrationGate` 是 Redis 的适配层**：Lua 脚本在 `src/main/resources/lua/`，它负责调脚本、解析返回值，不算 Mapper，也不算 Service。

---

## 2. 包结构

顶层按业务分包。ai 模块内再分 interfaces、application、domain、infrastructure 四层。下面是 `com.fairdrop` 下的包（**已实现**）：

| 包 | 内容 | 对外的接口 |
|---|---|---|
| `ai` | 结构化调用、逐请求预留与结账、功能隔离、提示词注册表 | `LlmGateway`、`LlmGuard`、`/api/admin/ai/*` |
| `auth` | 发验证码、登录、登出；token 存取（`TokenStore`）；两个拦截器、`@PublicApi`、`UserContext`；`BenchTokenIssuer`（bench profile 批量发 token） | `/api/auth/*` |
| `auth.sms` | 短信通道：dev 把验证码放进响应，其他环境没配置时发码回 503 | |
| `user` | 用户、当前用户接口、实名绑定（证件号校验、HMAC） | `/api/users/me`、`/api/users/me/real-name` |
| `store` | 门店：用户端列表（只列启用的），管理端新建、修改、查、分页模糊查、停用和启用 | `/api/stores`、`/api/admin/stores/*` |
| `drop` | 发售和款式；用户端列表、资格检查；管理端草稿、发布、取消、分页、详情；发售阶段（`DropPhase`）现算 | `/api/drops`、`/api/drops/{id}/eligibility`、`/api/admin/drops/*` |
| `cache` | 发售页 Redis 共享快照、实例内 Caffeine 和发布、取消、开奖的失效通知 | `/api/drops/{id}`、登记受理 |
| `registration` | 登记链路 v1：接口、`RegistrationGate`（调 Lua）、`RegistrationWriter`（批量写库和错误分类）、窗口预热、核对模式的退出 | `/api/drops/{id}/registrations`、`/me` |
| `registration.broker` | BROKER_CONFIRM：交换机和队列声明、带确认的发送、批量消费者 | |
| `registration.stream` | REDIS_STREAM 对照组：Stream 消费组 | |
| `registration.syncdb` | SYNC_DB 同步写库：请求线程里判阶段、判资格、INSERT；`ack-mode=SYNC_DB` 时替换 `registration` 里的登记接口 | `/api/drops/{id}/registrations`、`/me` |
| `registration.readiness` | 开抽前检查：队列深度（RabbitMQ 管理 API）、Stream 积压、库里行数 | `/api/admin/drops/{id}/draw-readiness` |
| `skin` | 三个扩展点接口、`Registrant`、`SkinRegistry` | |
| `skin.trendytoy` | 潮玩外壳的三个实现 | |
| `skin.sneaker` | 球鞋外壳的三个实现，规则和潮玩一样 | |
| `config` | `FairdropProperties`、`ClockConfig`、`WebMvcConfig` | |
| `common` | `BizException`、`ErrorCodes`、`GlobalExceptionHandler`、`PageResult` | |
| `moderation` | 实名发帖和评论、审核队列、人审记录、证据与线索复核 | `/api/drops/{id}/posts`、`/api/admin/moderation/*`、`/api/admin/drops/{id}/scalper-leads` |
| `draw` | 冻结名单、承诺、取公开随机数、按桶排序、导出公示文件 | `/api/drops/{id}/draw`、`/api/draws/log` |
| `payment` | 发中签订单、模拟支付、退款、到期关单和按桶递补 | `/api/orders/*`、`/api/payments/callbacks/mock` |
| `fcfs` | 先到先得：场次、库存桶、扣减、调拨、对账和补偿 | `/api/drops/{id}/fcfs*`、`/api/admin/drops/{id}/fcfs*`、`/api/admin/fcfs-sales/*` |
| `announcement` | 发售公告、发布前的一致性校验、双人放行、公示锚定 | `/api/drops/{id}/announcement`、`/api/admin/drops/{id}/announcements/*`、`/api/admin/drops/{id}/publish-gate` |
| `ai` | 模型调用网关：按功能限并发和预算、熔断降级、调用记录 | `/api/admin/ai/*`、内部端口的 `/internal/ai/v1/messages` |
| `cs` | 粉丝客服：会话、MCP 工具服务、放弃确认单、转人工 | `/api/cs/*`、`/api/admin/cs/*` |
| `dev` | dev profile 的种子数据：4 家门店、一个管理员、一场带两个款式的发售 | |
| `bench` | bench profile：批量准备压测用户和 token、建发售、提前截止。只用于压测 | `/api/admin/bench/drops/*` |

计划中的包（**计划中**，名字到实现时可能会改）：

| 包 | 内容 | 需求 |
|---|---|---|
| `pickup` | 附近门店、提货时段、预约和改约、核销码、核销、爽约回收；店员 | PICK-1～6、AUTH-5 |

---

## 3. 模块和依赖

### 3.1 现在的依赖（已实现）

下图是按 `import` 统计出来的包之间的依赖（2026-12-01，main 上的 `fb5d2aa`），只看 `src/main`，子包并进上一级（`registration.broker` 算 `registration`）。除了 `skin`、`config`，所有包都依赖 `common`，图里没画。带底色的六个包按四层分（`domain`、`application`、`infrastructure`、`interfaces`），其余是早期写的平铺包。

```mermaid
flowchart LR
    cs --> ai
    cs --> auth
    cs --> draw
    cs --> drop
    cs --> fcfs
    cs --> payment
    cs --> registration
    cs --> store
    cs --> user
    moderation --> ai
    moderation --> auth
    moderation --> draw
    moderation --> drop
    moderation --> registration
    moderation --> skin
    moderation --> user
    announcement --> ai
    announcement --> auth
    announcement --> draw
    announcement --> drop
    fcfs --> auth
    fcfs --> draw
    fcfs --> drop
    fcfs --> payment
    payment --> auth
    payment --> draw
    payment --> drop
    draw --> auth
    draw --> drop
    draw --> registration
    draw --> skin
    registration --> auth
    registration --> config
    registration --> drop
    registration --> skin
    registration --> user
    drop --> auth
    drop --> registration
    drop --> skin
    drop --> user
    skin --> auth
    skin --> drop
    store --> auth
    user --> auth
    user --> config
    auth --> config
    auth --> user
    config --> auth

    classDef layered fill:#fdecee,stroke:#b8173a,color:#2a1a1d
    class ai,announcement,cs,fcfs,moderation,payment layered
```

`dev` 和 `bench` 没画：它们只在各自的 profile 下加载，`dev` 依赖 `config`、`draw`、`drop`、`skin`、`store`、`user`，`bench` 依赖 `auth`、`config`、`draw`、`drop`、`fcfs`、`registration`、`skin`、`user`，没有包依赖它们。

有四对互相依赖，都在平铺的老包之间：

| 互相依赖 | 这边用那边的 | 那边用这边的 |
|---|---|---|
| `auth` ↔ `user` | `AuthService` 用 `UserService` 找或建用户；`LoginUser` 用 `UserRole` | `UserController` 用 `UserContext` 取当前用户 |
| `auth` ↔ `config` | `TokenStore`、`AuthService` 读 `FairdropProperties` | `WebMvcConfig` 注册两个拦截器 |
| `drop` ↔ `skin` | `DropController`、`DropQueryService`、`AdminDropService` 用 `SkinRegistry` | `EligibilityPolicy.check` 的参数是 `Drop` |
| `drop` ↔ `registration` | `AdminDropService` 发布后调 `RegistrationGate.warm` 预热登记窗口 | 登记链路用 `Drop`、`DropQueryService`、`DropMapper`、`DropSkuMapper` |

`registration` 包里面也有两对：`registration` ↔ `registration.broker`（`RegistrationService` 调 `BrokerConfirmPublisher`；broker 包用 `RegistrationMessage`、`RegistrationWriter`、`RegistrationGate`、`RegistrationProperties`），`registration` ↔ `registration.readiness`（`RegistrationVerifyRecovery` 用 `RabbitQueueProbe` 查队列深度；readiness 包用 `RegistrationMapper`、`RegistrationGate`、`RegistrationProperties`）。`registration.stream` 只依赖 `registration`。

这些循环在一个 Spring 应用里能正常工作（构造器注入的 Bean 之间没有环，环只在包这一级）。代价是包不能单独拆出去。现在只记录，不改。

### 3.2 新模块之间的规矩

四层分包和跨模块访问的约定写在 `docs/handoff/build/_architecture.md`，新模块各带一个 ArchUnit 测试，查 domain 不依赖框架、别的模块不碰本模块的 infrastructure。几条主要的规矩：

- 新模块只用已有模块对外的 Service 或查询类，不直接用别的包的 Mapper；
- 依赖单向：抽签写结果，`payment` 读结果；关单之后要递补时，`payment` 在关单的事务里写一条本地消息（`fd_outbox`），由递补消费（第 7.3 节）；
- `drop` 不依赖 `draw`：发布和取消时要通知抽签，用 `drop` 定义的扩展点 `PublishHook`、`CancelHook`，由 `draw`（固定快照、取消记录）和 `announcement`（发布前的公告校验）实现；开抽前检查同样用 `registration` 定义的扩展点 `DrawReadinessContributor`，由 `moderation` 实现；
- `ai` 不依赖任何业务包，只接收要判断的文本和用途，返回结论，调用记录自己写。

老包（`auth`、`drop`、`registration` 等）按四层搬，排在主线之后单独做（计划待定 D13），还没做。

---

## 4. 中间件

| 中间件 | 版本 | 现在做什么（已实现） | 计划中还要做什么 | 说明 |
|---|---|---|---|---|
| MySQL | 8.4.13 | 登记名单、抽签承诺和结果、订单、支付、退款、消息表、候补游标、模型调用记录和每日预算、社区帖子和审核线索；开发库 `fairdrop`、测试库 `fairdrop_test`、压测库 `fairdrop_bench` | 提货、公告（[database.md](database.md) 第 4 节） | 单实例；业务时区 `+08:00` |
| Redis 主 | 7.4.12 | 验证码、发码冷却、登录 token；登记窗口、去重 BitMap、首次受理记录、重发冷却；对照组的 Stream，以及先到先得的库存桶和预留、发售页共享快照和失效通知 | 提货时段计数（备选） | 开了 AOF；`maxmemory 256mb`、`noeviction`：内存满了写入报错，不会悄悄淘汰去重位 |
| Redis 从 | 7.4.12 | **只给切主演练用**，应用不读它。经 Toxiproxy 的 `redis-replication` 复制主节点，演练时在这条链路上加延迟 | 生产形态里换成 Sentinel 或 Cluster（6.2 节） | **没有 Sentinel**。切主由 `bench/LoadGen.java` 手动做：从节点 `REPLICAOF NO ONE`，再把 Toxiproxy 的 `redis-app` 指到从节点 |
| RabbitMQ | 4.3.6 | 登记消息：交换机 `fairdrop.registration`、队列 `fairdrop.registration`，死信交换机和死信队列；带 `mandatory` 的 publisher confirm；发消息单独一条连接，挂了 `BlockedListener`；开抽前检查经管理 API 查队列深度。递补队列接收关单事件。`fairdrop.fcfs-order` 接收已预留的抢购单号。审核消息走 `fairdrop.moderation` 及其死信队列 | — | **单节点、classic 持久化队列**。broker 确认只说明这一个节点写了盘；它挂了期间登记全回 202 |
| Toxiproxy | 2.13.0 | **只在开发和测试环境**：应用到 Redis（`redis-app`）、从节点到主节点（`redis-replication`）、应用到 RabbitMQ（`rabbitmq-app`）三个代理；集成测试和演练用它断连、加延迟、扣住数据 | | RabbitMQ 管理 API 不经代理；生产环境没有它 |

还没有引入、计划中会用到的外部依赖：

| 依赖 | 用在哪 | 状态 |
|---|---|---|
| 本地缓存（Caffeine） | 发售页的一级缓存，多实例之间的失效通知 | 已接入发售详情和登记 |
| 公开随机数源（比如 drand） | 抽签种子 | FixedBeacon 与 drand quicknet 均已接入 |
| 模拟支付渠道 | 演示支付回调、重复回调、晚到的回调 | 已实现，渠道账保存在本进程 |

---

## 5. 外壳扩展点

一个部署只跑一个外壳，由配置 `fairdrop.skin` 决定（默认 `trendy-toy`）。`SkinRegistry` 启动时从每个扩展点的所有实现里挑出 `skin()` 等于这个值的那一个；某个扩展点没有实现，或者有两个，启动直接失败，错误信息里列出可选的外壳（**已实现**）。

| 扩展点 | 回答什么 | 潮玩的实现 | 现在谁在调 | 计划中谁会调 |
|---|---|---|---|---|
| `EligibilityPolicy.check(Registrant, Drop)` | 这个人能不能登记这场发售。不管时间窗口、名额、重复 | 必须实名 | `DropController`（资格检查接口）、`RegistrationService`（在 Lua 之前判，不合格的人不占去重位） | |
| `QuotaBucketing.bucketOf(BucketingInput)` | 一条登记落在哪个桶；同一个桶一起抽签、共享名额 | `sku:<款式 id>` | draw-core 冻结/排名 | 抽签按款式桶排序（DRAW-4）。FCFS 另按用户 id 在场次的库存桶数上取模（FCFS-5） |
| `FulfillmentMethod.type()` | 中签付款之后怎么履约 | `STORE_PICKUP` | **没有调用方** | 发核销码、核销、爽约回收（PICK-4～6） |

和外壳有关的其他约定（**已实现**）：

- 新建草稿时，`fd_drop.skin` 取当前部署的外壳，请求里不能填；
- 用户端只看得到当前外壳的发售（列表和单场都按 `skin` 过滤）；管理端看得到所有外壳的；
- `Registrant` 只有用户 id 和「是否已实名」，不把实名哈希这类数据传给规则。新外壳需要更多事实时往里加字段。

现在有潮玩和球鞋两个外壳，上表写的是潮玩的实现，球鞋的规则一样，按鞋码分桶。别的场景不加外壳，改成课程最后的包装章（2026-11-30 定，见 [requirements.md](requirements.md) 第 6 节）。

---

## 6. 部署

### 6.1 现在的开发和测试环境（已实现）

中间件用 docker compose 起（项目名 `fairdrop`），应用和压测客户端跑在宿主机上。所有端口只绑 `127.0.0.1`。

```mermaid
flowchart LR
    subgraph host["宿主机"]
        app["应用 :8080<br/>profile dev / test / bench"]
        load["压测客户端 bench/LoadGen.java"]
    end
    subgraph compose["docker compose，项目 fairdrop"]
        mysql[("MySQL 8.4.13<br/>宿主机 13306")]
        subgraph toxi["Toxiproxy 2.13.0，API 8474"]
            p1["redis-app :26379"]
            p2["redis-replication :26380<br/>只在容器网络里"]
            p3["rabbitmq-app :26381"]
        end
        rm[("Redis 主<br/>宿主机 16379")]
        rr[("Redis 从<br/>宿主机 16380")]
        mq[("RabbitMQ 4.3.6<br/>AMQP 15673，管理 15674")]
    end

    app -->|JDBC| mysql
    app -->|Redis| p1
    p1 --> rm
    rr -->|"replicaof toxiproxy:26380"| p2
    p2 --> rm
    app -->|AMQP| p3
    p3 --> mq
    app -->|"管理 API，不经代理"| mq
    load -->|HTTP| app
    load -->|"切主时改代理"| toxi
```

- 应用默认连 Toxiproxy 的 26379 和 26381，不直连 Redis 和 RabbitMQ，这样测试能在中间插故障；
- 测试库、压测库和开发库在同一个 MySQL 里；Redis 按 db 号分开（README：测试 db 1、压测 db 2）；队列名在测试和压测 profile 下分别加 `.test`、`.bench`；
- 表结构只在空数据卷上执行一次，改了表要重建数据卷或手动迁移（[getting-started.md 的「用管理接口建一场发售」](getting-started.md#用管理接口建一场发售)里写了 `fd_store.enabled` 的迁移）。

### 6.2 生产形态（计划中、没有搭过、没有测过）

下面是设想，只用来说明现在的开发环境缺了什么，不能直接照着部署。

```mermaid
flowchart LR
    lb["负载均衡"]
    subgraph apps["应用，多实例"]
        a1["实例 1"]
        a2["实例 2"]
        a3["实例 N"]
    end
    db[("MySQL 主从")]
    redis[("Redis Sentinel 或 Cluster")]
    mq[("RabbitMQ 三节点<br/>quorum 队列")]
    llm["大模型接口"]
    beacon["公开随机数源"]

    lb --> a1
    lb --> a2
    lb --> a3
    a1 --> db
    a1 --> redis
    a1 --> mq
    a1 -.-> llm
    a1 -.-> beacon

    classDef planned stroke-dasharray: 5 5
    class lb,apps,a1,a2,a3,db,redis,mq,llm,beacon planned
```

和现在比要变的地方：

- **RabbitMQ 换成三节点集群和 quorum 队列**：broker 确认的含义从「一个节点写了盘」变成「多数节点写了盘」；
- **Redis 自动切主**：现在的核对模式只看「执行脚本的 Redis 进程换没换」，自动切主之后照样触发。用 Cluster 的话，登记的 key 已经按 `{dropId}` 做了 hash tag，同一场发售落在同一个 slot；对照组用的 `reg:stream` 是全局 key，在 Cluster 下会报 CROSSSLOT；
- **多实例**：登记窗口用 Redis 的时钟判，各实例的本机时钟不影响截止；核对模式的退出检查每个实例都会跑，退出脚本 `verify_leave.lua` 只在 `verifySince` 和 Redis 进程都没变时删掉 `verifySince`，几个实例同时退出，只有一个删得掉。多实例下还有哪些问题，要实测才知道；
- **开抽前检查现在是全局的**：队列和 Stream 所有发售共用，一场没排空，所有发售都不 ready（[design.md 的「已知的不足」](design.md#已知的不足)）。

---

## 7. 时序图

### 7.1 登记（已实现）

默认的 BROKER_CONFIRM 模式，不在核对模式。完整的分支见 [design.md 的「一次登记怎么走」](design.md#一次登记怎么走)。

发布时先把窗口写进 Redis：

```mermaid
sequenceDiagram
    autonumber
    participant Admin as 管理员
    participant ADS as AdminDropService
    participant DB as MySQL
    participant Gate as RegistrationGate
    participant R as Redis

    Admin->>ADS: POST /api/admin/drops/{id}/publish
    ADS->>DB: 事务开始，UPDATE fd_drop SET status='PUBLISHED' WHERE id=? AND status='DRAFT'
    alt 影响 0 行
        ADS-->>Admin: 409 DROP_NOT_DRAFT
    else 影响 1 行
        ADS->>DB: 读发售和款式，检查时间、款式、名额
        ADS->>DB: 检查通过就提交，不通过回滚并回 409
        ADS->>Gate: warm(drop)，在事务提交之后
        Gate->>R: warm_window.lua 写 reg:{id}:window
        Note over ADS,R: 预热失败只记 warn，第一次有人登记时从库里补
        ADS-->>Admin: 200，状态 PUBLISHED
    end
```

应用启动时（`RegistrationWindowWarmer`）也会把已发布、截止时间在 5 分钟前之后的发售预热一遍。

登记：

```mermaid
sequenceDiagram
    autonumber
    participant U as 用户
    participant RC as RegistrationController
    participant RS as RegistrationService
    participant DB as MySQL
    participant R as Redis
    participant Pool as 发送线程池
    participant MQ as RabbitMQ
    participant L as 批量消费者

    U->>RC: POST /api/drops/{id}/registrations，带 skuId
    RC->>RS: register(userId, dropId, skuId)
    RS->>DB: 发售可见？款式属于这场？查用户
    RS->>RS: 外壳资格规则，不合格回 403
    RS->>R: register.lua，Redis TIME 判窗口，SETBIT 去重，记首次受理
    alt 不在窗口内
        RS-->>U: 409
    else 去重位已在，换了款式
        RS-->>U: 409 REGISTRATION_SKU_LOCKED
    else 去重位已在，款式一样
        RS->>DB: 查这个人的登记行
        Note over RS,DB: 有行回 200 已登记，没行且在冷却期内回 202，冷却已过就按首次受理的内容重发
    else 新登记
        RS->>Pool: 交给发送线程池，截止时刻 = 脚本返回 + confirm-timeout
        Pool->>MQ: 发持久化消息，带 mandatory
        alt 截止时刻前收到 ack，且没被退回
            MQ-->>Pool: ack
            RS-->>U: 200 登记成功
        else nack、被退回、超时、连接被阻塞
            RS-->>U: 202 处理中
        end
    end
    MQ->>L: 每批最多 500 条，最多等 1 秒凑一批
    L->>DB: 多行 INSERT ... ON DUPLICATE KEY UPDATE user_id = user_id
    alt 提交成功
        L->>MQ: ack 整批
    else 数据类错误
        L->>MQ: 拒绝这条，进死信队列
    else 库整体写不进去
        L->>L: 退避重试整批，200ms 起翻倍到 5 秒，不进死信
    end
```

- 200 的含义：broker 已经确认收下了这条持久化消息。此时库里不一定有行；
- 202 的含义：这一次没等到确认。消息可能已经进了队列，也可能没有；用户查「我的登记」，或者冷却期过后再提交一次；
- Redis 切主之后（核对模式），新登记确认了也只回 202，去重位已在的先查库，见 [design.md 的「一次登记怎么走」](design.md#一次登记怎么走)里「切主之后：核对模式」那一条。

### 7.2 抽签

前端 `web/src/draw` 通过公示、本人结果和管理接口读取同一场抽签。页面用发布快照定位信标轮次，由状态决定何时刷新、开放哪些文件。排名、候补位次和取消记录均由后端提供。

`AdminDropService.publish` 在发售行锁内检查发布条件，按顺序调用 `PublishHook`。draw 的 `DrawPinHook` 固定配置快照与原轮次，后续钩子若拒绝发布，快照与发售状态一起回滚。提交后用户可下载快照。

`DrawRunner` 每秒扫描到期发售，管理员也可提前请求冻结。`DrawRoster` 先锁发售行，检查 readiness 和剔除名单，再通过 `EntrySource` 调用 `RegistrationScanService`，在同一事务里流式读取登记、写入 `fd_draw_entry` 并追加承诺日志。其他管理员修改剔除名单时须取得相同的锁。

| 已提交状态 | 谁推进 | 事务内的操作 |
|---|---|---|
| COMMITTED | 取得 30 秒租约的 runner | 等约定轮次的 BeaconSource，取得 randomness 后把种子写入 SEEDED |
| SEEDED | runner | 读冻结名单，按桶排序，每 1000 行插入结果并改 DRAWN |
| DRAWN | runner | 同时把抽签改为 PUBLISHED、发售改为 DRAWN。提交后调用 DropChangeNotifier.drawn |
| PUBLISHED | 公开接口 | 提供 results.csv 和各桶中签人数。付款模块可从同一批完整排名发单 |

失败时保留最后一次提交的状态。实例退出后其他实例可在租约过期时接手。draw 按快照选用 FixedBeacon 或 drand。registration 通过自己定义的 MyRegistrationDrawLookup 批量取得抽签字段，drop 通过 CancelHook 在取消事务里检查承诺截止，两个扩展点均由 draw 实现。

### 7.3 付款、关单、递补（已实现）

payment 调用 draw 的 `DrawOutcomes` 读取已公布结果，payment 实现 draw 的 `WaitlistLookup` 提供候补结束状态。五个定时任务使用模块私有线程池，避免转发等待确认时阻塞抽签。

```mermaid
sequenceDiagram
    autonumber
    participant U as 中签用户
    participant OS as 订单服务
    participant Pay as 模拟支付渠道
    participant DB as MySQL
    participant OB as 本地消息转发
    participant MQ as RabbitMQ
    participant BF as 递补服务

    U->>OS: 发起支付，只在 expire_at 之前
    OS->>DB: INSERT fd_payment，状态 CREATED
    OS->>Pay: 下单
    Pay-->>OS: 支付回调，可能重复，可能晚到
    OS->>DB: UPDATE fd_payment 为 SUCCEEDED，条件是 status = CREATED
    alt 影响 0 行，重复回调
        OS-->>Pay: 回成功，不再入账
    else 影响 1 行
        OS->>DB: 同一个事务里 UPDATE fd_order 为 PAID，条件是待付款且 NOW(3) 早于到期时间
        alt 订单已关、已到期或已入账
            OS->>DB: 同一个事务里 INSERT fd_refund
        end
        OS-->>Pay: 回成功
    end

    OS->>DB: 扫描索引，取已到期的待付款单
    OS->>DB: UPDATE fd_order 为 CLOSED，条件是 status = PENDING_PAYMENT 且已到期
    alt 影响 1 行
        OS->>DB: 同一个事务里写一条递补事件到 fd_outbox，键是名额和下一轮
        OB->>MQ: 投递递补事件
        MQ->>BF: 递补
        BF->>DB: 锁候补游标，检查名额上一轮与递补截止
        Note over BF,DB: 撞名额加轮次的唯一索引说明处理过，回滚
        BF->>DB: 同一个事务里建下一轮订单并推进游标，或写释放记录
    else 影响 0 行，已经付过款
        OS->>OS: 什么都不做
    end
    Note over OS,DB: 对账任务按 status 和 expire_at 扫过期没关的订单，补发关单
```

支付回调和关单都只在「待付款」时生效，两条条件更新只有一条能改到行。

---

## 8. 设计原则

### 8.1 确认点

返回「成功」之前，这件事至少要落到哪里，这个位置叫确认点。原则是：没到确认点就不说成功，说「处理中」，并给用户一个以事实来源为准的查询入口。

| 场景 | 确认点 | 没到确认点时 | 状态 |
|---|---|---|---|
| 登记 | RabbitMQ 确认收下持久化消息（没有被退回） | 202，`/me` 以库为准 | **已实现** |
| 登记窗口预热 | 发布的事务提交之后才写 Redis | 预热失败不影响发布，首次登记时补 | **已实现** |
| 管理端改草稿、发布、取消 | 条件更新影响 1 行，事务提交 | 409，状态不变 | **已实现** |
| 抽签 | 结果写库、提交之后才公布 | 不公布 | **已实现** |
| 支付成功 | 支付记录和订单状态在一个事务里提交 | 用户接口可查询订单状态 | **已实现** |
| 先到先得抢到 | broker 确认并标记预留（FCFS-4） | 202，「我的订单」显示「订单生成中」 | 已实现 |
| 核销 | 预约状态改成已核销的条件更新提交 | 核销失败 | **计划中** |

### 8.2 幂等

每个会重复到达的东西都要能重复处理：消息重投、回调重发、用户重复点击、任务重跑。做法按可靠程度排是：唯一约束兜底 > 带当前状态的条件更新 > Redis 里的标记（会丢）。

**已实现**：

- **登记**：`fd_registration` 的 `(drop_id, user_id)` 唯一索引，批量写入用 `ON DUPLICATE KEY UPDATE user_id = user_id`，重复的消息什么都不改，消费者重投、应用重发都被吸收。Redis 的 `SETBIT` 返回旧值，挡掉绝大部分重复请求，但切主会丢；
- **重发**：重发带首次受理的款式和受理时间，不带这次请求的，库里留下哪一条都一样。重发冷却防止队列积压时同一个人反复加消息；
- **验证码**：`verify_login_code.lua` 在一个脚本里比对、计错、删除，一个码只能用一次；
- **门店名、款式名**：靠唯一索引，不先查后插；
- **发售状态**：改草稿、发布、取消都是条件更新，并发发布只有一次成功；
- **退出核对模式**：`verify_leave.lua` 核对 `verifySince` 和 Redis 进程都没变才退出。

**计划中**：

| 场景 | 幂等键 |
|---|---|
| 开抽 | `fd_draw(drop_id,round_no)` 唯一 |
| 支付回调 | `fd_payment` 的条件更新；`(channel, channel_txn_id)` 唯一 |
| 退款 | `fd_refund.payment_id` 唯一 |
| 递补 | `fd_order` 的 `(drop_id, bucket_key, slot_no, slot_round)` 唯一 |
| 本地消息 | `fd_outbox` 的 `(event_type, event_key)` 唯一 |
| 先到先得下单 | `fd_order` 的 `(drop_id, user_id)` 唯一 |
| 库存调拨 | `fd_stock_transfer.transfer_no` 唯一 |
| 核销 | 预约状态的条件更新；`fd_redemption.booking_id` 唯一 |
| 帖子审核 | `fd_post` 条件更新领取 model_attempt 并记录租约。结论只更新排队的帖子，每次尝试使用唯一网关调用键 |
| 模型调用 | `fd_ai_call.call_key` 唯一，重投时先查，不重复花钱 |

### 8.3 对账

两份数据描述同一件事时，要有一个事实来源，另一份定期和它比，差了按事实来源补。

**已实现**：

- **开抽前检查**：截止、静置期过了以后，看主队列、死信队列、对照组 Stream 是否排空，并列出库里行数和 Redis 的 `BITCOUNT`。`BITCOUNT` 只展示出来做对比，登记人数看库里的行数；
- **退出核对模式**：Redis 换了进程之后，等队列排空，按库把去重位和首次受理记录整个重建一遍，再按 Redis 回答；
- **切主演练的逐人对账**：`bench/` 的脚本把「收到 200 的人」和 MySQL 逐人比对，统计「告诉了成功却不在名单里」的人数。这一步在压测脚本里做，应用里没有这个功能。

**计划中**：

| 对账 | 事实来源 | 被核对的一方 | 差了怎么办 |
|---|---|---|---|
| 先到先得库存 | 支付有效订单、场次购买和退回凭据 | Redis 各桶剩余和预留 | 回收超龄 R，按单号修复丢失的认领，结算差额记入 `fd_reconcile_run` 待人工核对 |
| 到期没关的订单 | `fd_order` 的 `status` 和 `expire_at` | 延迟消息 | 补发关单 |
| 支付 | 支付渠道的流水 | `fd_payment` | 补记或退款 |
| 提货时段 | `fd_pickup_booking` | `fd_pickup_slot.booked`（或 Redis 计数） | 按预约数改回 |
| 库存调拨 | `fd_stock_transfer` 停在 STARTED 的 | Redis 两个桶 | 按调拨记录补做或回退 |

### 8.4 事实来源和时钟

- **每样数据只有一个事实来源**：登记名单、订单、支付、预约都以 MySQL 为准；Redis 里的东西是副本或加速，可以丢、可以重建；
- **每个判断只看一个钟**：登记窗口只看 Redis 的 `TIME`，所有实例一致。发售列表里的阶段和 `serverTime` 用的是应用的 `Clock`，在截止前后可能和 Redis 的判断差几毫秒到几秒，以 Redis 为准（**已实现**）。先到先得的开售时刻也用 Redis 的 `TIME`（已实现）；
- **拿不准时回 202**：确认点没到，或者核对模式里分不清一条登记是不是新的，都回 202，不回 200。代价是用户要再查一次或再提交一次。

### 模型调用网关

`LlmGateway.call` 渲染提示词、校验 JSON Schema 并处理重试，供公告校验和帖子审核接入。`LlmGuard.open` 单独暴露准入、每次请求的预留和结账、整次调用的终态，留给需要自己控制消息与响应的客服调用方。帖子审核和客服已接入，公告校验由后续模块完成。网关通过 domain 端口使用 MyBatis 和 JDK HttpClient；接口层提供只读管理 API、bench 探针和过期清理任务。

## 帖子审核和抽签复核

`moderation.interfaces` 接收 HTTP、定时触发和 RabbitMQ 投递，application 协调短事务，domain 执行归一化、审核链和线索候选判定，infrastructure 实现 JDBC 仓储与网关适配。发帖事务只写 MySQL。私有转发线程在 broker 确认后更新帖子，消费者调用 AI 网关前先提交 attempt。

生产队列 `fairdrop.moderation` 配独立死信队列 `fairdrop.moderation.dlq`。bench、test 使用带环境后缀的队列。登记服务通过 `DrawReadinessContributor` 取得审核阻塞原因。线索复核与冻结均先锁发售行。冻结前检查经只读 `DrawExclusionQuery` 访问剔除名单，证据变动提交后由审核模块自己的线程同步。

## 粉丝客服

浏览器带登录态向 Java 发消息。Java 认领一轮，从固定进程池选择 dsh，通过 ACP stdio 收到文本和工具状态并转成 SSE。模型请求走回环内部连接器上的 Messages 中继，中继持有供应商凭据并向网关申请调用和预算。dsh 持有单独的内部令牌。MCP 使用每次挂载新建的会话令牌，由服务端映射到本人。

cs 的入口、用例、领域和适配器分别位于 interfaces、application、domain、infrastructure。模型网关通过 CsCallContextResolver 取得本轮上下文。会话最多有一轮在跑，多个会话可以共用同一个进程。进程更换后从 MySQL 恢复已持久化的事件。
