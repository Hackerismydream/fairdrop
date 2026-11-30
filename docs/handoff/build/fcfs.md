# 模块 fcfs：先到先得的失败路径

| 模块 id | 依赖（合并前必须在 main 上） | 迁移文件 | 分支 |
|---|---|---|---|
| fcfs | payment（以及它依赖的 draw-core、draw-layering、draw-api）；dep-timeouts（#32，用它的 `SERVICE_BUSY` 和 `DependencyFailures`） | `db/migrations/0005-fcfs.sql` | `feat/fcfs` |

- 撑简历第四版第 4 条（先到先得的失败路径），课程第 16 章「先到先得与写热点」。旧的 `fcfs.md` 是按「发售分玩法」写的，作废，这份整篇重写。
- 计划里定了的、这份照着写的：
  - **DROP-5**：发售不分玩法，`fd_drop` 不加玩法字段。先到先得只卖两种名额：补货批次的名额；payment 释放出来的名额（递补截止、候补用完、登记人数少于名额）。
  - **D9**：放弃中签和超时关单都先递补，递补结束剩下的才进先到先得。
  - **REG-6 不做**：名额只按款式算，不按门店分。
  - payment 第 26 节七条（主人 11-30 定）：一人一场最多一张订单，关过单、放弃了的人这场不能再买。
- 对照的版本：payment 的说明已经合进 main（#26，最后一次是 `7c6bdf0`），这份依赖它第 17.2 节给的接口，以 main 为准；draw-core 是 #11 的 `a131628`。
- 流程照 `docs/handoff/build/_process.md`；分层和模块之间怎么调用照 `docs/handoff/build/_architecture.md`。本模块是新模块，分四层，带 ArchUnit 测试。

## 先读

- `docs/requirements.md`：1.2、4.7，DROP-5，FCFS-1 到 FCFS-6，第 8 节待定 6。
- `docs/database.md`：4.3 的 `fd_order`，4.6（这份说明改了它的做法，见第 9 节）。
- `docs/handoff/build/payment.md`：第 7 节（订单表、一人一场一单），第 9 节（发订单和门槛），第 13 节（释放），第 17.2 节（给本模块的接口）。
- 代码：
  - `src/main/resources/lua/register.lua`、`warm_window.lua`：脚本怎么用 Redis 的 `TIME`、key 怎么带 hash tag、预热怎么写；
  - `registration/broker/BrokerConfirmPublisher.java`、`RegistrationBrokerConfig.java`，`RegistrationService` 里异步请求和等确认的写法；
  - `src/test/java/com/fairdrop/support/TestStateReset`（Redis 前缀和测试队列的清单）、`IntegrationTestBase`；
  - `bench/lib.sh`、`bench/LoadGen.java`、`bench/app.sh`（bench-scaffold 合进 main 以后）。

## 1. 要解决的问题

黑马点评的秒杀用一个 Lua 判库存、判一人一单，再发消息异步建订单。这条路上有几处失败没有处理：

1. 消息没发出去，或者 broker 没确认，用户已经被告诉「抢到了」；
2. 抢到以后马上去查订单，订单还没落库，查不到；
3. 应用在扣了库存、还没发消息的时候被杀，这份库存就没了；
4. Redis 命令超时，不知道脚本到底执行了没有；
5. 一个爆款所有请求都扣同一个 key，这是写热点。

本模块要做到：

- 判开售、一人一单、扣库存在同一个 Lua 里，用 Redis 的时钟；
- 下单消息经 broker 确认才回「抢到了」，回了就一定会有订单；
- 落库前，「我的订单」按 Redis 里的预留显示「订单生成中」；
- 对账任务找出「扣了库存、一直没变成订单」的预留，把库存补回去；
- 库存按用户分成几个桶，一个桶空了从总池和别的桶调拨，调拨中途挂了能补齐；
- Redis 超时回 503 和 `Retry-After`，重试是幂等的；
- 库存以数据库为准：落库时按场次的上限条件加一，Redis 切主丢了数据也不会超卖；回了 200 却没有订单的，多数由消费者落库时发现、记下、告诉粉丝；只丢了「改成已确认」这一步的，系统分不出这个人有没有收到 200，只能在 `/fcfs/me` 列出他被补偿的单号（第 13、18 节）。

主轮中 `kill -9` 应用，守恒差是 0，「提示抢到却没订单」的人数是 0（第 22 节）。

## 2. 和旧说明比改了什么

| 旧说明 | 现在 | 为什么 |
|---|---|---|
| `fd_drop` 加 `mode`，发售分抽签和先到先得两种 | 不加。先到先得是挂在发售下面的**场次** `fd_fcfs_sale`，管理员在抽签公布以后建 | DROP-5 |
| 一场先到先得只卖一个款式 | 一个场次卖这场发售的所有款式，一人一场一单 | 发售本来就有多个款式；一人一单按整场算（payment 第 26 节第 6 条） |
| 依赖 backfill、ids 模块，订单 id 带分片基因 | 依赖 payment；单号由 payment 生成（随机、不可推算） | 第四版合并了模块、不分片 |
| 收到 200 的人靠「宽限期 + 队列排空」不被补偿 | 预留自己记着「有没有告诉用户成功」，补偿和落库在同一个 Redis key 上互斥（第 10、15 节） | 消费者积压超过宽限期时，旧做法会把已经告诉成功的预留补偿掉 |
| 关单退库存走 outbox | 关单的事务里记一行 `fd_fcfs_return`，由本模块的任务退（第 16 节） | `fd_outbox` 只归 payment 写 |
| 「我的订单」两种读法做对照（只查库） | 只做一种：库里的订单加 Redis 里的预留 | 简历这一条的数字不含可见性对照；查得到由演练里的检查保证 |

## 3. 不做

- Redis Cluster 的搭建和压测。本机的 Redis 是一主一从，分桶在这里测不出吞吐收益，文档照实写（第 8 节）。
- Redis 切主后的核对模式（登记有，这里没有）。切主会丢最近的写入：数据库的上限保证不超卖；「回了 200 却没订单」可能发生，多数能发现、会告诉粉丝、要人工处理，只丢了确认的那一种发现不了，只能让粉丝自己在页面上看到这一单没有成交。后果、怎么发现、怎么处理见第 18 节。
- 按门店分库存（REG-6 不做）。
- 预约购、购物车、一次买多件。
- 场次的公告校验（ai-rule 只管发售的公告）。
- 自动开场次。释放出来的名额等管理员建下一个场次（第 27 节第 5 条）。
- 把三份「发消息、等 broker 确认」的代码（registration、payment、本模块）抽成公共组件。登记那份带着切主核对的逻辑，抽出来要动登记的代码和测试，留给 D13。
- 购买资格（antiscalper 的 pass）和限流。

## 4. 范围和前提

- **前提：** payment 合进了 main，并且照 main 上 `payment.md` 的 17.2 节（#26 的 `7c6bdf0`）给出了接口：`FcfsOrders`、扩展点 `PendingOrderSource`、领域事件 `OrderClosed`。
- **本模块做：**
  - 场次：建、预热、取消、结算（第 7、17 节）；
  - 库存桶和总池（第 8 节）；
  - 抢购：Lua、确认点、异步落库（第 10、11、13 节）；
  - 跨桶调拨（第 12 节）；
  - 「订单生成中」：实现 payment 的 `PendingOrderSource`（第 14 节）；
  - 对账和补偿（第 15 节）；
  - 先到先得的订单关单后退库存（第 16 节）；
  - 用户和管理端的接口（第 19 节）；
  - `kill -9` 演练（第 22 节）。
- **别的模块不用改代码。** payment 的接口在 #26 里已经按这份说明定了。

## 5. 包结构和对外接口

```
com.fairdrop.fcfs
├── interfaces/
│   ├── FcfsController            GET /api/drops/{id}/fcfs、GET /api/drops/{id}/fcfs/me、POST /api/drops/{id}/fcfs/purchases
│   ├── AdminFcfsController       场次的建、查、取消、手动对账
│   ├── FcfsSchedules             @Scheduled：刷新场次缓存、预热、对账、退库存、结算，交给本模块的线程池跑（第 20 节）
│   ├── FcfsOrderListener         @RabbitListener，收下单消息
│   └── dto/
├── application/
│   ├── SaleService               建场次、取消（第 7 节）
│   ├── SaleWarmer                预热（第 10.3 节）
│   ├── ActiveSales               进程里缓存当前的场次，每秒刷新
│   ├── PurchaseService           抢购（第 11 节）
│   ├── StockTransferService      调拨（第 12 节）
│   ├── FcfsOrderWriter           落库，带库里的上限（第 13 节）
│   ├── FcfsRejections            落不了库的：记一行、处理 Redis 里的预留（第 13 节）
│   ├── FcfsPendingOrders         实现 payment 的 PendingOrderSource（第 14 节）
│   ├── FcfsReconciler            对账和补偿（第 15 节）
│   ├── OrderClosedHandler、ReturnWorker   关单退库存（第 16 节）
│   ├── SaleSettler               结算（第 17 节）
│   └── FcfsProperties            @ConfigurationProperties("fairdrop.fcfs")
├── domain/
│   ├── Sale、SalePhase、SaleSku
│   ├── Sellable                  可卖数量怎么算（第 7 节）
│   ├── StockBuckets              用户落哪个桶、数量怎么分（第 8 节）
│   ├── Reservation、ReservationState（RESERVED、CONFIRMED、PERSISTING）
│   ├── PurchaseOutcome           脚本返回码到结果的对应
│   ├── TransferPlan              调拨从哪些桶取、取多少（第 12 节）
│   ├── 仓储接口：SaleRepository、TransferRepository、PurchaseRepository、ReturnRepository、ReconcileRepository、CompensationRepository、RejectionRepository
│   └── 端口：StockStore（Redis 里的库存和预留）、OrderMessages（发下单消息、等确认）
└── infrastructure/
    ├── *Mapper、*RepositoryImpl
    ├── RedisStockStore           调第 10 节的脚本；脚本放 src/main/resources/lua/fcfs_*.lua
    └── RabbitOrderMessages、FcfsQueueConfig
```

类名可以改，分层和职责不能改。

**用别的模块：**

| 模块 | 用什么 | 说明 |
|---|---|---|
| payment | `FcfsOrders`（17.2）；实现扩展点 `PendingOrderSource`；监听 `OrderClosed` | 门槛、可卖数量、去重名单、单号、建单 |
| drop | `DropQueryService`（发售可见、外壳、款式）；`DropStateService.lockForUpdate`（draw-layering 加的） | 建场次时锁发售行 |
| auth | `UserContext`、`@PublicApi` | |

**依赖方向：** fcfs → payment、drop。payment 不 import fcfs：「订单生成中」走 payment 定义、本模块实现的扩展点；退库存走 payment 的领域事件。

## 6. 用到的模式

| 模式 | 用在哪 | 为什么 | 不用会怎样 |
|---|---|---|---|
| 端口和适配器 | domain 定 `StockStore`、`OrderMessages`，infrastructure 用 Redis 脚本和 RabbitMQ 实现 | 抢购、调拨、补偿的判断（第 11、12、15 节）可以不起 Redis 做单元测试 | 判断散在脚本返回码和 RedisTemplate 调用里，只能靠集成测试 |
| 预留的状态机，用比较后再改的脚本推进 | Redis 里每条预留有三个状态（第 10.2 节），每次改都是一个 Lua：先看当前状态和单号，对得上才改 | 落库和补偿可能同时碰同一条预留，谁先改成谁的，另一边看到状态变了就不做 | 落库和补偿各改各的，会出现「订单建了、库存也补回去了」，超卖 |
| 扩展点（依赖倒置） | payment 定义 `PendingOrderSource`，本模块实现 | 「我的订单」归 payment，要显示本模块的预留；payment 不能反过来依赖本模块 | payment import fcfs，成环 |
| 领域事件 | 监听 payment 的 `OrderClosed`，`BEFORE_COMMIT` 记退库存的一行 | 关单和「要退库存」一起提交 | 关单提交以后再记，进程在中间挂了库存就少一件 |
| 幂等的两步操作 | 调拨：先在库里记一行，再从来源取、给目标加，两步各自按调拨号只做一次（第 12 节） | 跨 hash tag 的两个 key 一个 Lua 做不完 | 中途挂了，库存从来源扣了、目标没加，凭空少了 |
| 快路加数据库兜底（Redis 走快路，数据库说了算） | 抢购只看 Redis；落库时 `UPDATE … SET sold = sold + 1 WHERE sold < quantity`（第 13 节） | Redis 异步复制，切主会丢最近的写入，它的数不能当最终的数 | Redis 切主以后可能超卖，只能事后靠对账发现 |

**考虑过但不用的：**

- **用分布式锁包住整个抢购**（比如 Redisson）。抢购本身靠 Lua 原子，不需要锁；只有调拨用一把短锁，作用是少做重复的调拨，正确性不靠它（第 12 节）。
- **同步落库**（待定 6）。简历第 4 条定了异步：消息经 broker 确认就回成功，订单由消费者建。同步落库在开售那一刻把写压力都放到 MySQL 上。
- **一个场次只用一个库存 key**。那就是写热点本身；分桶的理由和代价见第 8 节。

## 7. 场次和可卖数量

**场次**（`fd_fcfs_sale`）是挂在一场发售下面的一次先到先得：管理员定开售、停售时间，填各款式这次补货多少；释放出来的名额自动算进去。

**建场次的条件**（`SaleService.create`，一个事务，先 `DropStateService.lockForUpdate(dropId)` 锁发售行）：

1. 发售存在、是当前外壳、状态是 `DRAWN`（抽签结果已公布）。否则 404 `DROP_NOT_FOUND` 或 409 `DROP_NOT_DRAWN`。
   - 发布时固定的配置快照是 v1（payment 合并以前发布的，没有价格）：409 `DROP_HAS_NO_PRICE`。payment 建订单的金额照快照取（payment 17.2），v1 快照没有价格，金额没有定义。
2. `fcfsOrders.backfillFinished(dropId)` 是 true。否则 409 `BACKFILL_NOT_FINISHED`，带上递补截止时间。理由见 payment 17.2：递补还没结束时开卖，抢到的人可能又被递补发了订单，他的先到先得订单落库时撞一人一单，被告诉抢到了却没有订单。`backfillFinished` 返回 true 以前，会等正在进行的递补事务提交（payment 17.2），递补截止那一刻也没有空隙。
3. 这场没有 `ACTIVE` 的场次（库里有唯一约束，第 9 节）。否则 409 `SALE_ALREADY_ACTIVE`。
4. `opensAt >= NOW + min-lead`（默认 2 分钟，留给预热），`closesAt - opensAt` 在 1 分钟到 24 小时之间。否则 400 `INVALID_REQUEST`。
5. 补货数量：每个款式 `0 ≤ restock ≤ 1_000_000`，款式属于这场发售。
6. 算每个款式这次能卖多少（下面），全是 0 回 409 `NOTHING_TO_SELL`。
7. 插 `fd_fcfs_sale`、`fd_fcfs_sale_sku`、`fd_stock_bucket`（第 8 节怎么分）。提交以后由预热任务写进 Redis（第 10.3 节）。

**可卖数量**（domain 的 `Sellable`，按款式算）：

```
可卖 = 已释放的名额（fcfsOrders.releasedBySku）
     + 这场所有场次填过的补货数量之和（包括这次）
     − 活着的先到先得订单数（fcfsOrders.liveFcfsOrdersBySku：待付款、已付款）
```

这次建的场次把可卖的全拿走。这个式子为什么对：

- **两个场次不会卖同一件。** 同一时刻最多一个 `ACTIVE` 场次；建新场次时上一个已经结算（第 17 节），它没卖掉的库存不在任何活订单里，Redis 里那份也不再卖了，所以式子把它算回来；建场次锁着发售行，两次建不会同时算。
- **建场次以后才释放的名额**：这次没算进去，下个场次的式子会算到。
- **场次结算以后才关单的订单**（付款窗口最长 1440 分钟，可能远晚于停售）：关单以后不再是活订单，下个场次的式子自然算到；这时它所在的场次已经结算，`fd_fcfs_return` 标 `SKIPPED`，不往旧场次的 Redis 里退（第 16 节），不会算两遍。
- **还没结算的场次里关单的订单**：退回这个场次的 Redis（第 16 节）。停售以后退回去的卖不掉，结算以后同样由下个场次的式子算回来。

`fd_fcfs_sale_sku` 记 `restock_qty`（管理员填的）和 `quantity`（这次实际放进 Redis 的）。`quantity >= restock_qty`：活订单只能来自以前放出去的数量。

**取消**（`POST /api/admin/fcfs-sales/{id}/cancel`）：先提交 `cancelled_at`，再给每个桶的窗口写上取消标记（第 10.1 节），之后的抢购回 409 `SALE_CANCELLED`。写 Redis 出错照样回 200：以库里的 `cancelled_at` 为准，对账每一轮给取消了的场次重写一遍标记（第 15 节），最多晚一轮生效。已经预留的照常落库、照常结算。没开售就取消的，结算以后库存全部回到可卖数量里。

## 8. 库存桶

- 每个场次分 `N` 个**库存桶**（`stock_buckets`，1–32，默认 8）加一个**总池**。
- 用户落在 `floorMod(userId, N)` 号桶，整个场次不变。用取模不用哈希：压测脚本要造「一半人落在同一个桶」的倾斜，取模最好造。
- 每个款式的数量这样分：总池 `floor(quantity × pool_percent / 100)`（`pool_percent` 0–50，默认 20）；剩下的 `r` 平均分给 `N` 个桶，第 `i` 号桶 `floor(r / N) + (i < r mod N ? 1 : 0)`。
- **名字不要和 payment 混。** payment 和 draw 说的「桶」是名额桶，键是 `sku:<id>`（`bucket_key`）。本模块一律叫「库存桶」，列名 `stock_bucket`，类名 `StockBucket*`，不用 `bucket_key`。

**为什么这样分。** 简历要求一个 Lua 里判开售、判一人一单、扣库存。在 Redis Cluster 下一个 Lua 只能碰同一个 slot 的 key，所以每个库存桶的窗口、去重位、预留、各款式库存用同一个 hash tag（第 10.1 节）；用户固定落一个桶，一人一单只要查这个桶的去重位就够了，一个场次的多个款式也在这一组 key 里。不同的桶 hash tag 不同，在 Cluster 下分到不同的 slot，写压力就分开了。

**代价和照实写的部分：**

- 本机 Redis 是一主一从，所有 key 在一个节点上，分桶测不出吞吐收益。文档和面试都照这个说：分桶是为 Cluster 准备的；在这台机器上测的是调拨的正确性。
- 桶之间库存不均时要调拨，调拨跨了 slot，要两步（第 12 节）。
- 用户落哪个桶是固定的，这个桶空了而别的桶还有时，要等一次调拨，请求慢一点。

## 9. 表（`db/migrations/0005-fcfs.sql`）

`schema.sql` 写最终形态，迁移文件照 `database.md` 第 1 节的写法能重复执行。新表按依赖顺序加进 `src/test/resources/db/test-drop-tables.sql`。时间列和 `fd_drop` 一样按 Asia/Shanghai 存 `DATETIME(3)`；Redis 里的窗口是 epoch 毫秒。

### `fd_fcfs_sale` 场次

| 列 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `id` | `BIGINT` | PK 自增 | |
| `drop_id` | `BIGINT` | NOT NULL | |
| `opens_at`、`closes_at` | `DATETIME(3)` | NOT NULL | 开售、停售。停售不含：`now == closes_at` 已停售 |
| `stock_buckets` | `INT` | NOT NULL | 库存桶数 N |
| `pool_percent` | `INT` | NOT NULL | 总池占的百分比 |
| `status` | `VARCHAR(16)` | NOT NULL | `ACTIVE`、`SETTLED`。还没开售、正在卖、停售了还没结算都是 `ACTIVE`，哪个阶段由时间现算 |
| `active_drop_id` | `BIGINT` | 生成列 `IF(status = 'ACTIVE', drop_id, NULL)` STORED | 只为下面的唯一键 |
| `warmed_at` | `DATETIME(3)` | NULL | 预热完的时间 |
| `cancelled_at` | `DATETIME(3)` | NULL | |
| `settled_at` | `DATETIME(3)` | NULL | |
| `created_by` | `BIGINT` | NOT NULL | 管理员 id |
| `created_at`、`updated_at` | `DATETIME(3)` | NOT NULL | |

- 唯一键 `uk_fcfs_sale_active (active_drop_id)`：一场发售最多一个 `ACTIVE` 场次。MySQL 唯一键允许多个 NULL，已结算的不冲突。
- 索引 `idx_fcfs_sale_drop (drop_id, id)`、`idx_fcfs_sale_status (status, closes_at)`。
- CHECK：`opens_at < closes_at`；`stock_buckets BETWEEN 1 AND 32`；`pool_percent BETWEEN 0 AND 50`；`status IN ('ACTIVE','SETTLED')`；`(status = 'SETTLED') = (settled_at IS NOT NULL)`。

### `fd_fcfs_sale_sku` 场次的款式

| 列 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `sale_id`、`sku_id` | `BIGINT` | PK (sale_id, sku_id) | |
| `restock_qty` | `INT` | NOT NULL | 管理员这次填的补货数量 |
| `quantity` | `INT` | NOT NULL | 这次放进 Redis 的数量（第 7 节的可卖数量） |
| `sold` | `INT` | NOT NULL DEFAULT 0 | 这个场次这个款式活着的订单数：落库时条件加一，关单退库存时减一（第 13、16 节）。库里的上限，不看 Redis |

CHECK：`restock_qty >= 0`；`quantity >= restock_qty`；`sold BETWEEN 0 AND quantity`。

### `fd_stock_bucket` 库存桶

| 列 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `id` | `BIGINT` | PK 自增 | |
| `sale_id`、`sku_id` | `BIGINT` | NOT NULL | |
| `stock_bucket` | `VARCHAR(8)` | NOT NULL | `'0'` 到 `'31'`，总池是 `'pool'`；和 Redis key 里的那一段一样 |
| `initial_stock` | `INT` | NOT NULL | 开售前分到的数量 |

唯一键 `uk_stock_bucket (sale_id, sku_id, stock_bucket)`。CHECK：`initial_stock >= 0`；`stock_bucket = 'pool' OR stock_bucket REGEXP '^[0-9]{1,2}$'`。

### `fd_stock_transfer` 调拨记录

| 列 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `id` | `BIGINT` | PK 自增 | |
| `transfer_no` | `VARCHAR(64)` | NOT NULL | `<saleId>:<skuId>:<目标桶>:<序号>`，幂等键 |
| `sale_id`、`sku_id` | `BIGINT` | NOT NULL | |
| `from_bucket`、`to_bucket` | `VARCHAR(8)` | NOT NULL | |
| `requested` | `INT` | NOT NULL | 想取多少 |
| `taken` | `INT` | NULL | 实际从来源取到多少；做完才有 |
| `status` | `VARCHAR(16)` | NOT NULL | `STARTED`、`DONE` |
| `created_at`、`updated_at` | `DATETIME(3)` | NOT NULL | |

唯一键 `uk_stock_transfer_no (transfer_no)`；索引 `idx_stock_transfer_status (status, created_at)`、`idx_stock_transfer_sale (sale_id, id)`。CHECK：`requested > 0`；`taken IS NULL OR taken >= 0`；`status IN ('STARTED','DONE')`；`(status = 'DONE') = (taken IS NOT NULL)`；`from_bucket <> to_bucket`。

### `fd_fcfs_purchase` 先到先得订单属于哪个场次、哪个桶

`fd_order` 没有场次和库存桶的列（那是 payment 的表）。本模块在建订单的同一个事务里记一行（第 13 节）。

| 列 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `order_id` | `BIGINT` | PK | `fd_order.id` |
| `order_no` | `VARCHAR(32)` | NOT NULL | |
| `sale_id`、`drop_id`、`user_id`、`sku_id` | `BIGINT` | NOT NULL | |
| `stock_bucket` | `VARCHAR(8)` | NOT NULL | 用户落的桶（不会是 `'pool'`） |
| `accepted_at` | `DATETIME(3)` | NOT NULL | Lua 受理的时间（Redis 时钟） |
| `created_at` | `DATETIME(3)` | NOT NULL | |

唯一键 `uk_fcfs_purchase_no (order_no)`；索引 `idx_fcfs_purchase_sale (sale_id)`。

### `fd_fcfs_return` 关单退库存

| 列 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `order_id` | `BIGINT` | PK | 一张订单只退一次 |
| `sale_id` | `BIGINT` | NOT NULL | |
| `status` | `VARCHAR(16)` | NOT NULL | `NEW`、`COUNTED`（`sold` 已经减了，还没退回 Redis）、`DONE`（退回了 Redis）、`SKIPPED`（场次已结算，不退） |
| `created_at` | `DATETIME(3)` | NOT NULL | |
| `finished_at` | `DATETIME(3)` | NULL | |

索引 `idx_fcfs_return_status (status, created_at)`、`idx_fcfs_return_sale (sale_id, status)`。CHECK：`status IN ('NEW','COUNTED','DONE','SKIPPED')`；`(status IN ('NEW','COUNTED')) = (finished_at IS NULL)`。

### `fd_fcfs_compensation` 补偿过的预留

对账补偿一条预留以前先记一行（第 15 节第 2 步）。消费者认领失败时靠它分辨「被补偿了」和「Redis 丢了数据」（第 13 节）；`/fcfs/me` 靠它列出这个人没有成交的单号（第 19 节）。

| 列 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `order_no` | `VARCHAR(32)` | PK | |
| `sale_id`、`drop_id`、`user_id`、`sku_id` | `BIGINT` | NOT NULL | |
| `stock_bucket` | `VARCHAR(8)` | NOT NULL | |
| `accepted_at` | `DATETIME(3)` | NOT NULL | 预留里记的受理时间（Redis 时钟），`/fcfs/me` 显示用 |
| `created_at` | `DATETIME(3)` | NOT NULL | |

索引 `idx_fcfs_compensation_sale (sale_id)`、`idx_fcfs_compensation_user (user_id, drop_id)`。

### `fd_fcfs_rejection` 确认了却落不了库的

下单消息确认了（用户可能已经被告诉抢到了），消费者却建不了订单的，记一行（第 13 节）。正常运行时这张表是空的，有行就说明 Redis 丢过数据或者有 bug。

| 列 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `order_no` | `VARCHAR(32)` | PK | |
| `sale_id`、`drop_id`、`user_id`、`sku_id` | `BIGINT` | NOT NULL | |
| `stock_bucket` | `VARCHAR(8)` | NOT NULL | |
| `reason` | `VARCHAR(24)` | NOT NULL | `OVERSOLD`（库里的上限满了）、`HAS_ORDER`（这个人这场已有订单）、`RESERVATION_LOST`（Redis 里没有这条预留，也没补偿过） |
| `accepted_at` | `DATETIME(3)` | NOT NULL | 消息里的受理时间 |
| `created_at` | `DATETIME(3)` | NOT NULL | |

索引 `idx_fcfs_rejection_user (user_id, drop_id)`、`idx_fcfs_rejection_sale (sale_id)`。CHECK：`reason IN ('OVERSOLD','HAS_ORDER','RESERVATION_LOST')`。

### `fd_reconcile_run` 对账记录

照 `database.md` 4.6 的列。本模块建表、写 `kind = 'FCFS_STOCK'` 的行；以后别的模块要用，加自己的 `kind`，通过本模块 application 的方法写。`scope_key` 是 `sale:<saleId>:sku:<skuId>`；`action` 是 `NONE`、`COMPENSATED`、`MANUAL`；`detail` 放各桶的数。

### 对已有表的改动

无。`fd_drop` 不加 `mode`（DROP-5）；`fd_order` 不加列。

## 10. Redis 的 key 和脚本

key 前缀 `fcfs:`，加进 `TestStateReset.REDIS_PREFIXES`。

### 10.1 key

场次 `S` 的第 `n` 号库存桶（`n` 是 `0`…`N-1`），hash tag 是 `{S:n}`：

| key | 类型 | 内容 |
|---|---|---|
| `fcfs:{S:n}:win` | Hash | `opensAtMs`、`closesAtMs`、`cancelled`（0/1）、`ready`（预热完写 1） |
| `fcfs:{S:n}:stock` | Hash | 款式 id → 剩余数量 |
| `fcfs:{S:n}:dedupe` | BitMap | 偏移量是用户 id。1 表示这场已经有订单，或者在这个场次里已经预留 |
| `fcfs:{S:n}:resv` | Hash | 用户 id → `单号|款式id|状态|受理毫秒`，状态见 10.2 |
| `fcfs:{S:n}:xfer` | Hash | 调拨号 → 这个桶在这次调拨里取出或加入的数量（12 节的幂等标记） |
| `fcfs:{S:n}:xseq` | String | 调拨序号 |
| `fcfs:{S:n}:xlock:<skuId>` | String | 调拨锁，带过期 |
| `fcfs:{S}:soldout:<skuId>` | String | 售罄标记，`PX 1000`（第 12 节）。不在哪个桶的 hash tag 里，只用 `GET`、`SET`，不进 Lua |

总池的 hash tag 是 `{S:pool}`，只有 `stock`、`xfer` 两个 key。所有 key 在预热时设 `EXPIREAT 停售 + 7 天`。

### 10.2 预留的三个状态

| 状态 | 什么时候进 | 意思 |
|---|---|---|
| `R`（RESERVED） | 抢购脚本扣了库存 | 消息还没确认，没告诉用户成功 |
| `C`（CONFIRMED） | broker 确认了消息、回 200 之前 | 用户会被告诉抢到了。**补偿永远不碰 `C`** |
| `P`（PERSISTING） | 消费者要建订单之前 | 消费者认领了，订单在建或已经建好 |

规则：

- 补偿只碰 `R`，并且要受理超过 `reserve-grace`（默认 60 秒）。
- 消费者认领时，看到 `R`、`C`、`P` 都改成 `P` 再建订单；看到预留没了或单号对不上，按第 13 节第 1 步分辨是被补偿了、已经处理过，还是 Redis 丢了数据。
- 两边都是比较后再改的 Lua，在同一个 key 上串行执行：补偿先执行，消费者就看不到预留；消费者先执行，补偿就看到 `P`，不补。
- 回 200 一定先把 `R` 改成 `C`；改不成（预留没了、Redis 出错）就回 202。所以**回了 200 的预留不会被补偿，最后一定变成订单**（除非 MySQL 一直写不进去，那条消息进死信，见第 18 节）。

Redis 里这个式子一直成立（每个款式）：

```
各桶剩余 + 总池剩余 + 各桶预留条数（R、C、P） + 调拨中取出还没加进去的 = 这个场次这个款式的 quantity
```

抢购、补偿、退库存、调拨每一步都是一个 Lua，各自保持这个式子：扣一件就多一条预留；补偿、退库存删一条预留就加回一件。

库里另有一个上限：每个款式 `fd_fcfs_sale_sku.sold ≤ quantity`，落库时条件加一（第 13 节）。Redis 的式子管快路，库里的上限管「不超卖」。两者只在 Redis 丢了数据时才会不一致（第 18 节）。

### 10.3 预热

`SaleWarmer`，每 5 秒找 `ACTIVE`、`warmed_at` 是 NULL 的场次：

1. `users = fcfsOrders.usersWithOrders(dropId)`：这场有订单的所有人（中签、递补、以前场次的先到先得，不论状态）。门槛保证预热以后不会再有新的中签、递补订单（payment 17.2：`backfillFinished` 返回 true 以前等进行中的递补提交，`usersWithOrders` 读最新提交的数据），以前的场次都已结算，所以这份名单是全的。
2. 每个桶：`fcfs_warm.lua` 写 `win`（不写 `ready`）、`stock`；再分批（每批 1000 个用户）`fcfs_warm_dedupe.lua` 把落在这个桶的用户的去重位置 1；最后写 `ready = 1`。
3. 总池：写 `stock`。
4. 都做完了写 `warmed_at`。

`ready` 不是 1 时抢购脚本一律回「没预热」，不卖。所以预热中途挂了，从头再做一遍是安全的：还没卖过，覆盖写就行。`ready` 已经是 1 的桶跳过。

### 10.4 脚本

都在 `src/main/resources/lua/`，开头写清 KEYS、ARGV、返回值，照 `register.lua` 的写法。时间都用 `redis.call('TIME')`。

1. **`fcfs_purchase.lua`**（KEYS：本桶的 `win`、`stock`、`dedupe`、`resv`；ARGV：用户 id、款式 id、新单号）：
   1. `ready` 不是 1：回「没预热」；
   2. `cancelled` 是 1：回「已取消」；
   3. 现在 < `opensAtMs`：回「没开售」；现在 >= `closesAtMs`：回「已停售」；
   4. 去重位是 1：有预留就回「已预留」带上预留的内容；没有预留就回「这场已有订单」；
   5. 这个款式不在 `stock` 里：回「不卖这个款」；剩余 <= 0：回「桶空了」；
   6. 剩余减 1，去重位置 1，写预留 `单号|款式|R|现在`，回「新预留」带上受理时间。
2. **`fcfs_confirm.lua`**（`resv`；用户 id、单号）：预留的单号对得上、状态是 `R`，改成 `C`；已经是 `C`、`P` 也算成功；预留没了或单号不对，回失败。
3. **`fcfs_claim.lua`**（`resv`；用户 id、单号）：单号对得上，状态改成 `P`，回成功；预留没了，或者单号对不上（这个人的旧预留被补偿以后又抢了一次，现在的预留是新单号），回失败，消费者丢掉这条旧消息。
4. **`fcfs_compensate.lua`**（`stock`、`dedupe`、`resv`；用户 id、单号、最小时长毫秒）：单号对得上、状态是 `R`、受理超过最小时长：删预留，这个款式剩余加 1，去重位置 0（这个人可以再抢），回「补偿了」。否则分开回：「状态是 `C` 或 `P`」「还没到时长」「没有这条预留或单号对不上」。对账按返回值决定补偿记录留不留（第 15 节第 2 步）。
5. **`fcfs_return.lua`**（`stock`、`resv`；用户 id、单号）：单号对得上、状态是 `P`：删预留，剩余加 1，回成功。去重位不动：关过单的人这场不能再买（payment 第 26 节第 6 条）。否则回失败（已经退过）。
6. **`fcfs_take.lua`**（来源的 `stock`、`xfer`；调拨号、款式、想要的数量、来源是不是总池）：`xfer` 里有这个调拨号，直接回记下的数；否则总池取 `min(想要, 剩余)`，库存桶取 `min(想要, ceil(剩余 / 2))`，扣掉，记进 `xfer`，回取到的数。
7. **`fcfs_give.lua`**（目标的 `stock`、`xfer`；调拨号、款式、数量）：`xfer` 里有这个调拨号，什么都不做；否则剩余加上数量，记进 `xfer`。
8. **`fcfs_cancel.lua`**：写 `cancelled = 1`。
9. **`fcfs_snapshot.lua`**（本桶或总池的 `stock`、`resv`、`xfer`）：一次读出各款式的剩余、各款式各状态的预留条数、`xfer` 的全部记录。一个桶内是原子的，对账第 3 步用。
10. **`fcfs_reject.lua`**（`stock`、`dedupe`、`resv`；用户 id、单号、退不退一件）：单号对得上（状态不论）：删预留。
    - 退一件（`HAS_ORDER`）：剩余加 1，去重位不动。这件是真扣了的，这个人这场已经有订单；
    - 不退（`OVERSOLD`）：剩余不动，去重位置 0。这件是 Redis 多出来的，库里没有；这个人没有订单，以后有退回来的还能再抢。

    没有这条预留或单号对不上：回「已经处理过」。
11. **`fcfs_reclaim.lua`**（`resv`；用户 id、单号）：对账第 2 步第 1 条用。单号对得上、状态是 `R` 或 `C`：改成 `P`，回原来的状态；已经是 `P`：什么都不做，回「已经是 `P`」；没有这条预留或单号对不上：回「没有」。不和 `fcfs_claim.lua` 共用：消息重复投递时认领看到 `P` 要回成功；对账看到 `P` 要知道这是消费者刚认领的，不能当成 Redis 丢了认领。

## 11. 抢购

`POST /api/drops/{dropId}/fcfs/purchases`，body `{"skuId": 12}`，要登录。请求照登记的写法异步处理（`DeferredResult`），等 broker 确认时不占请求线程；发消息用本模块自己的线程池。

1. 从 `ActiveSales` 取这场的 `ACTIVE` 场次。`ActiveSales` 是进程里的缓存，只装当前外壳的发售的场次，每秒从库里整体刷新一次；抢购不为找场次查库，刚建的场次最多晚 1 秒能抢（建场次要求开售在 2 分钟以后，不影响）。没有：404 `NO_ACTIVE_SALE`。
2. `n = floorMod(userId, N)`；`orderNo = fcfsOrders.newOrderNo()`。
3. 执行 `fcfs_purchase.lua`。**Redis 出错或超时**：503 `SERVICE_BUSY`，带 `Retry-After: 1`。脚本可能执行了也可能没有；用户重试时，执行过的会走「已预留」那条路，接着发消息，不会多扣。
4. 按结果：
   - **新预留**：发下单消息（13 节），等确认，最多 `confirm-timeout`（默认 3 秒）。
     - 确认了：`fcfs_confirm.lua` 成功 → 200 `{"result": "PURCHASED", "orderNo": "…", "skuId": 12}`；失败或 Redis 出错 → 202 `{"result": "PROCESSING", …}`。
     - 没确认（超时、nack、连不上）→ 202 `PROCESSING`。
   - **已预留**，状态 `C` 或 `P`：200 `PURCHASED`，带已有的单号和款式，`"repeated": true`。这次请求的款式和预留的不一样时，以预留的为准。
   - **已预留**，状态 `R`（上次超时、上次应用挂了）：用预留里的单号和款式重发同一条消息，之后和「新预留」一样。
   - **这场已有订单**：409 `ALREADY_HAS_ORDER`，带 `fcfsOrders.orderOf(userId, dropId)` 的单号。中签的人、关过单的人、放弃了的人都在这里。
   - **桶空了**：先看售罄标记（第 12 节），有就直接 409 `SOLD_OUT`，不调拨。没有就调拨，然后重新执行脚本，最多 3 轮。所有来源都是 0：409 `SOLD_OUT`。等调拨锁的时候看到售罄标记：409 `SOLD_OUT`；等满了还是空、也没有标记：503 `SERVICE_BUSY`，`Retry-After: 1`。
   - **没开售**：409 `SALE_NOT_OPEN`，带 `opensAt`；**已停售**：409 `SALE_CLOSED`；**已取消**：409 `SALE_CANCELLED`；**不卖这个款**：409 `SKU_NOT_ON_SALE`；**没预热**：503 `SALE_NOT_READY`，`Retry-After: 1`。
5. 依赖超时一律回 503 加 `Retry-After`，不回 500。前端照提示重试（第 24 节）。

**确认点沿用登记的原则：** 没到确认点不说「抢到了」。202 的意思是「已经受理，订单可能马上出现，也可能最后没有」；前端去「我的订单」看（第 14 节）。

## 12. 跨桶调拨

`StockTransferService.refill(S, n, skuId)`，在抢购请求里调用：

1. 拿锁：`SET fcfs:{S:n}:xlock:<skuId> <随机值> NX PX 2000`。没拿到：每 20 毫秒先看一次售罄标记，有就回 `SOLD_OUT`；没有就重新执行一次抢购脚本（别人的调拨可能已经补上了）。最多 10 次，还是空、也没有标记，回 503 `SERVICE_BUSY`。
2. 拿到了：按 `TransferPlan` 的顺序找来源：先总池，再 `n+1`、`n+2`…（模 N，跳过自己）。对每个来源：
   1. 先读来源这个款式的剩余（`HGET`）。是 0 就跳过这个来源，不记库、不调拨。读到的数只用来跳过，取多少以第 4 步的 Lua 为准（读完到取之间可能被别人取走）；
   2. `seq = INCR fcfs:{S:n}:xseq`，`transferNo = S:skuId:n:seq`；
   3. 插 `fd_stock_transfer`（`STARTED`，`requested = transfer-batch`，默认 50），单独一个短事务提交；
   4. `fcfs_take.lua` 从来源取，得到 `taken`；
   5. `taken > 0`：`fcfs_give.lua` 加到本桶；
   6. 改 `DONE`、记 `taken`；
   7. `taken > 0` 就停，不再找下一个来源。
3. 放锁（值对得上才删）。
4. 所有来源都是 0（读到 0 跳过的，或者取到 0 的）：这个款式卖完了。写售罄标记 `SET fcfs:{S}:soldout:<skuId> 1 PX 1000`，抢购回 409 `SOLD_OUT`。

- **先记库再动 Redis**：Redis 里每次调拨在库里都有一行，挂在哪一步都找得到。
- **两步各自幂等**：取和加都按调拨号在各自的 `xfer` 里记一次，重做不会多取多加。挂在第 3、4 步之间，对账把它做完（第 15 节第 1 步）。
- **锁只是为了少做重复的调拨。** 锁过期了两个请求同时调拨，各自的调拨号不同，各取各的，库存只是挪了位置，式子照样成立。
- **从别的库存桶最多取一半**：避免两个都快空的桶来回调。
- **卖完以后不打数据库。** 卖完以后每个请求都落到「桶空了」。读到 0 的来源不记库，所以卖完以后不再插调拨行；售罄标记让 1 秒内的请求连锁都不拿，直接回卖完。没有标记的话，等锁的请求要空转 200 毫秒再回 503，前端看到的是「人太多」，不是「卖完了」。
- **少卖**：回 `SOLD_OUT` 的时候所有来源都是 0；之后补偿、退库存加回来的，后来的请求还能买到：落在那个桶的人重新执行脚本就买到，不看标记；别的桶的人最多晚 1 秒（标记过期）。停售时还剩的，结算以后算进下个场次（第 7 节）。

## 13. 下单消息和落库

- 交换机 `fairdrop.fcfs`（direct，持久化），路由键 `order`；队列 `fairdrop.fcfs-order`（持久化，死信交换机指向 `fairdrop.fcfs-order.dlq`）。bench 下队列名带 `.bench`，test 下带 `.test`，照登记的写法。test 队列加进 `TestStateReset` 的清空列表。
- 消息持久化，`message_id` 是单号。正文：`{orderNo, saleId, dropId, userId, skuId, stockBucket, acceptedAtMs}`。
- 发送照 `BrokerConfirmPublisher` 的写法在本模块写一份（correlated confirm、超时、关联数据），不 import registration 的类。

`FcfsOrderListener` 每条消息：

1. `fcfs_claim.lua`。Redis 出错：按下面的「暂时的错误」处理。失败（预留没了，或者单号对不上）时，按单号查库分辨：
   - `fd_fcfs_purchase` 里有：订单早就建了（比如订单关了、库存退了，消息又投递了一次）。确认消息，结束；
   - `fd_fcfs_compensation` 里有：被补偿了。多数是用户没被告诉成功的（202、连接断开）；Redis 切主只丢了确认的那种，用户收到过 200，这里分不出来（第 18 节），靠 `/fcfs/me` 的 `compensated` 让他看到。确认消息，计数 `fcfs.order.dropped`，结束；
   - `fd_fcfs_rejection` 里有：已经处理过（第 4 步）。确认消息，结束；
   - 都没有：**Redis 把这条预留丢了**。正常情况下，消息能发出去，预留就一定在；它不在、又没补偿过，只能是 Redis 丢了数据（切主，第 18 节）。插 `fd_fcfs_rejection`（`RESERVATION_LOST`），对账记 `MANUAL`（`REDIS_LOSS`），计数 `fcfs.order.rejected{reason}`，确认消息。不建订单：Redis 连这次扣减也丢了，这一件在 Redis 里还能卖，这时建订单要绕过 Redis 的一人一单和库存，再加一条要对的账。这个人可能已经被告诉抢到了，靠第 19 节的 `/fcfs/me` 告诉他没有成交，人工处理。
2. 一个事务（`FcfsOrderWriter.write`）：
   1. `fcfsOrders.create(orderNo, dropId, userId, skuId)`；
   2. `Created`：插 `fd_fcfs_purchase`；最后一条语句是库里的上限：
      ```sql
      UPDATE fd_fcfs_sale_sku SET sold = sold + 1
       WHERE sale_id = :saleId AND sku_id = :skuId AND sold < quantity
      ```
      影响 0 行：抛 `Oversold`，整个事务回滚，订单不建，走第 4 步。
   3. `AlreadyCreated`（消息重复投递）：`fd_fcfs_purchase` 和 `sold` 在建订单那次已经一起提交了，什么都不做；
   4. `UserHasOtherOrder`：门槛和去重位本来会挡住，只有 Redis 丢了这个人的去重位才走得到（第 18 节）。不建订单，走第 4 步。
3. 提交，确认消息。
4. **落不了库的**（`FcfsRejections`）：新开一个事务插 `fd_fcfs_rejection`（`OVERSOLD` 或 `HAS_ORDER`，主键已经有了就跳过），提交以后执行 `fcfs_reject.lua`（`HAS_ORDER` 退一件，`OVERSOLD` 不退），再确认消息。计数 `fcfs.order.rejected{reason}`，对账记 `MANUAL`（`REDIS_LOSS`）。Redis 出错照下面「暂时的错误」放回队列；再走到这里时库里那一行已经有了，只重做脚本。

**库里的上限为什么这样写：**

- **`sold` 只在 `Created` 时加。** 重复投递走 `AlreadyCreated`，不重复加。
- **加一放在事务的最后一条。** 每个款式一行，所有消费者都要改它，是热点行。放在最后，行锁只从这条语句拿到提交，最短。消费者是异步的，抢购的响应时间不受影响；落库慢不慢，看演练里的积压。
- **减一一定在库存退回 Redis 之前**（第 16 节）。这样 Redis 里能卖的，库里一定也有余量：Redis 不丢数据时，这个上限永远不会挡住一个回了 200 的人。只有 Redis 多出了库里没有的库存（第 18 节），上限才起作用。
- 正常运行时第 1 步的「Redis 丢了」和第 4 步都走不到，`fd_fcfs_rejection` 是空的，演练断言它是 0（第 22 节）。

- 暂时的错误（MySQL 死锁、锁等待超时、Redis 出错）：在 listener 里重试最多 3 次，间隔 200、400、800 毫秒，每次新事务。还失败的分两种：
  - **Redis 出错**：用 dep-timeouts 的 `DependencyFailures.classify` 认，认出是 Redis 的就算：命令超时、连不上，还有切主时的 `READONLY`（写到了降成从节点的旧主上，Lettuce 抛 `RedisReadOnlyException`）和 `LOADING`（新主还在加载数据，`RedisLoadingException`）。后两种由 dep-timeouts 第 3 节的表一起认（#32 补上），本模块不自己 catch Redis 的异常类。这种**不进死信**：在 listener 线程里等 `listener.redis-requeue-delay`（默认 1 秒），再放回队列（照登记用手动确认，`basicNack` 带 `requeue=true`），等 Redis 回来。计数 `fcfs.order.redis_requeued`；同一条消息只在第一次放回时记 warn，之后只计数，免得切主时刷屏。这条 warn 用 `DependencyFailures.describe` 拼，照 dep-timeouts 第 4.1 节的格式，带「依赖暂时不可用」的固定前缀，再加上单号：`drill.sh` 按前缀能一起数到。队列是普通的持久化队列，不设 `x-delivery-limit`，放回多少次都不会被送进死信。
    - 为什么：切主那段时间 Redis 连不上，消费者这时取到的正好是切主前刚确认的消息，也就是最可能「只丢了确认」的那几条（第 18 节）。进了死信，宽限期一过预留就被补偿，有人重放时消息被当成补偿过的丢掉，回了 200 的人就没有订单。放回队列，Redis 一回来就被认领，赶在宽限期内建订单；只丢了抢购的，也在这时记 `RESERVATION_LOST`，不用等人重放。
    - 先调 `DependencyFailures.classify`，认出来的照上面放回队列；认不出来的 `ERR` 开头的错误（Lua 脚本自己报错，说明有 bug）才不算 Redis 出错，照下一条进死信，不然会一直放回。顺序不能反：旧版本的 Redis 可能把只读包成 `ERR Error running script … READONLY You can't write …` 返回，先按 `ERR` 判就会把它送进死信（dep-timeouts 第 3 节；Redis 7.4 直接回 `READONLY` 开头的错误，现在碰不到）。
  - **MySQL 的错误，或者别的异常**：拒绝且不重新入队（`defaultRequeueRejected=false`），进死信，记 error。死信不自动重放，管理端场次页显示死信条数。
- 订单的 `expire_at` 从落库时算（payment 17.2）：消息积压时用户的付款时间不会被吃掉。
- 每条一个事务，不批量。一个场次的订单数就是库存数（演练是 1 万），够用；要更快再学登记改成批量。

## 14. 订单生成中（FCFS-4）

`FcfsPendingOrders` 实现 payment 的 `PendingOrderSource.pending(userId)`：

1. 取 `ActiveSales` 里所有 `ACTIVE` 场次（全系统一般只有几个）。
2. 每个场次，用户落在 `floorMod(userId, N)` 号桶，`HGET fcfs:{S:n}:resv <userId>`，用 pipeline 一次发完。
3. 有预留的（`R`、`C`、`P` 都算）返回一条 `PendingOrder`（payment application 的 record：单号、发售 id、款式 id、受理时间）。payment 的接口层把它转成 `PendingOrderView`，补上发售名、款式名，状态写 `CREATING`（payment 17.2）。
4. payment 把单号已经在 `fd_order` 里的去掉（`P` 刚落库的那一瞬间两边都有），再放进 `GET /api/orders/me` 的 `pending`。

所以抢到以后马上查「我的订单」，要么在 `pending` 里看到「订单生成中」，要么在订单列表里看到待付款的订单。被补偿掉的预留两边都没有，`/fcfs/me` 的 `compensated` 里有它，前端显示「这一单没有成交」。落不了库的（第 13 节第 4 步）两边也都没有，`GET /api/drops/{dropId}/fcfs/me` 里有一条 `rejected`，前端照它显示（第 19、24 节）。payment 的 `PendingOrderView` 只有 `CREATING` 一种状态，不为这件事改 payment。

Redis 出错时 `pending` 返回空列表并记 warn，不让「我的订单」整个失败。

## 15. 对账和补偿（FCFS-6）

`FcfsReconciler.run(saleId)`：每个 `ACTIVE` 场次每 10 秒（`reconcile-interval`）跑一次；管理端可以手动触发；结算前一定跑一次。

1. **做完卡住的调拨**：`STARTED` 超过 10 秒的，重新执行 `fcfs_take.lua`（已经取过就回记下的数）、`fcfs_give.lua`（已经加过就不加），改 `DONE`。
2. **补偿没变成订单的预留**：`HSCAN` 每个桶的 `resv`，状态 `R` 或 `C`、受理超过 `reserve-grace`（60 秒）的，先按单号查库：
   1. `fd_fcfs_purchase` 里有：订单已经建了。执行 `fcfs_reclaim.lua`（10.4 第 11 条），按它回的分开处理：
      - 回 `R` 或 `C`：是 Redis 丢了认领（`P` 退回了 `R` 或 `C`，第 18 节）。脚本已经改回 `P`；计数 `fcfs.reconcile.reclaimed`，记 `MANUAL`（`REDIS_LOSS`）。不补偿：补了就是超卖；
      - 回「已经是 `P`」或「没有」：读 `resv` 和查库之间，消费者刚好认领、落库了（或者紧接着关单、退了库存）。这是正常的竞争，什么都不做，不计数，不记 `MANUAL`。消费者积压时（kill 演练、线上积压超过宽限期）这种竞争很常见，按 `REDIS_LOSS` 记就是误报。
   2. `fd_fcfs_rejection` 里有：第 13 节第 4 步做到一半。按它的原因重做 `fcfs_reject.lua`。
   3. 都没有、状态是 `C`：用户被告诉了抢到，消费者会建订单。不碰，计数 `fcfs.reconcile.confirmed_skipped`。
   4. 都没有、状态是 `R`：补偿。先插 `fd_fcfs_compensation`（主键已经有了就接着做），**单独一个事务提交以后**，再执行 `fcfs_compensate.lua`。不和对账的其余部分包在一个事务里：脚本补偿了、这一行还没提交时，消费者认领失败查不到它，会误记 `RESERVATION_LOST`。按脚本回的：
      - 回「补偿了」：留着这一行；
      - 回「状态是 `C` 或 `P`」「还没到时长」：这一刻消费者先认领了，删掉这一行；
      - 回「没有这条预留」，或者 Redis 超时不知道结果：留着这一行。多半是上一轮已经补过、回复丢了。留着最多让一条本来要算「Redis 丢了」的消息被当成「补偿过」丢掉，不会建出多余的订单。

   **Redis 刚恢复的一个宽限期内，第 4 条不补偿。** 消费者或者对账碰到 Redis 出错（`DependencyFailures.classify` 认得出的）时，记下这一刻（内存里，单实例；放在一个两边共用的小类里，比如 `RedisOutageClock`）。离上一次出错不到 `reserve-grace` 的，第 4 条整条跳过，计数 `fcfs.reconcile.compensate_deferred`；第 1、2、3 条和第 2 步以外的步骤照做。应用重启不算出错。
   - 从第一次实际推迟记时。达到 2 × `reserve-grace` 后的首轮强制执行第 4 条，`fcfs.reconcile.compensate_defer_capped` 加一，该轮不加 `compensate_deferred`。执行后清掉起点；下一轮若仍在错误窗口，重新起算，只有实际跳过才加 `compensate_deferred`。
   - 为什么：消费者碰到 Redis 出错放回队列（第 13 节），只在「切主用的时间加上积压的时间」短于宽限期时管用。切主本身超过 60 秒的话，Redis 一回来，那些「只丢了确认」的 `R` 早就过了宽限期，对账和消费者同时开始，被对账先抢到的就补偿掉了（第 18 节「只丢了确认」那一行）。停一个宽限期，消费者就有一整个宽限期去认领。
   - 代价：真没告诉成功的 `R`，连续推迟最多两个宽限期，另加等到下一轮对账的间隔才补回，那段时间少卖几件；结算跟着晚（`settle-after` 本来就比宽限期长，结算器每 10 秒再看一次）。

   这些 `R` 的用户没被告诉成功，消息要么没发出去，要么没确认，要么应用在中间挂了。补偿以后这个人可以再抢，`/fcfs/me` 里看得到这一单没有成交（第 19 节）。例外是 Redis 切主只丢了确认的（第 18 节）：这个人收到过 200，系统分不出来，也照这样补偿。
   - 补偿的那条消息万一后来到了：消费者认领失败，在 `fd_fcfs_compensation` 里查到，丢掉，不建订单。
   - 60 秒远大于确认时限（3 秒）。消息确认了、应用没来得及改 `C` 就挂了的预留，消费者通常在 60 秒内认领；没赶上的被补偿，用户没被告诉成功，看到的是「这一单没有成交」，库存和订单仍然对得上。
3. **核对 Redis 里的式子，再和库比**，只在两个时刻做：预热完、开售以前的那一轮；结算前那一次（停售 `settle-after` 以后）。每个桶和总池用 `fcfs_snapshot.lua` 一次读出剩余、预留条数、`xfer` 记录：
   - Redis 自己的式子（10.2）：剩余、预留条数、`STARTED` 调拨里取出没加进去的，加起来和 `quantity` 比。差额不为 0 记 `MANUAL`（`STOCK_DIFF`）；
   - 和库比只在结算时做，放在第 17 节第 2 步的条件都满足以后，由 `SaleSettler` 调，不在对账的这一步里做。这时没有 `R`、`C`，没有 `STARTED` 的调拨。Redis 用 `fcfs_snapshot.lua` 读，库里的数在一个只读事务里读，每个款式两条式子要成立：
     - `P` 的条数 = 活着的订单数 + `NEW`、`COUNTED` 的退库存条数；
     - `sold` = 活着的订单数 + `NEW` 的退库存条数。

     活着的订单数是 `fd_fcfs_purchase` 连 `fd_order`，待付款、已付款。退库存要算进去：停售以后粉丝放弃订单、超时关单随时都有；刚关单的 `NEW` 还没减 `sold`、也没删 `P`，`COUNTED` 减了 `sold`、还没删 `P`。另外每张活着的订单在 Redis 里要有它的 `P`。
     - 对不上的，这一次先不结算，等下一次（10 秒后）再比；连着两次对不上，才记 `MANUAL`（`ORDER_DIFF`，`detail` 列出单号），照样结算。读 Redis 和读库不是同一时刻，中间刚好有一件退库存做完，会对不上一次。

   每个脚本的写入是整体复制的，Redis 切主以后新主上是「少了最后一段」的一份完整状态，所以只看 Redis 自己的式子，切主丢的东西查不出来，要和库比。差额都不自动改，交给人看。
   - 在卖的时候不核对：调拨在两个桶之间挪库存，逐个桶读，读到的不是同一时刻。先读了目标桶、调拨做完、再读来源桶，就少算一批，报出假的差额。开售以前没有调拨（脚本在判库存以前就回「没开售」）；停售 `settle-after` 以后也没有（调拨只由抢购触发，卡住的由第 1 步做完）。这两个时刻逐桶读就是准的。
4. **核对预留和订单**：`P` 状态、受理超过 5 分钟、库里没有对应 `fd_fcfs_purchase` 的，先查 `fd_fcfs_rejection`：有，就按它的原因重做 `fcfs_reject.lua`。这是第 13 节第 4 步做到一半、消息又进了死信的；消费者先认领才建订单，这时预留已经是 `P`，第 2 步看不到它。没有，才记 `MANUAL`（`PERSIST_MISSING`，多半是消息进了死信）。反方向（活着的订单没有 `P`）在结算时和库比的那一次查（第 3 步）。
5. **记录**：这一轮有补偿的款式记一行 `COMPENSATED`（`detail` 里列补偿的单号）；有问题的记 `MANUAL`；什么都没发生的不记，免得每 10 秒一行。结算时每个款式记一行最终结果（第 17 节）。
   - `MANUAL` 按（场次, 款式, 原因）只记一行，原因写在 `detail.reason`：`STOCK_DIFF`、`ORDER_DIFF`（第 3 步，`ORDER_DIFF` 在结算时）、`PERSIST_MISSING`（第 4 步）、`REDIS_LOSS`（第 2 步、第 13 节，`detail` 列出单号和丢的是什么）、`SETTLE_BLOCKED`（第 17 节）。已经有同一原因的就不再写，`REDIS_LOSS` 的单号追加进同一行的 `detail`；管理端场次页一直显示它，直到人处理。

每一轮开头还给取消了的场次（`cancelled_at` 不是 NULL、还是 `ACTIVE`）每个桶重新执行一次 `fcfs_cancel.lua`：取消时写 Redis 出错，最多晚一轮生效（第 7 节）。

简历里「对账任务按订单补偿名额」就是第 2 步：对着订单找出「扣了库存、一直没成为订单」的预留，把名额补回去。

## 16. 关单退库存

先到先得的订单和抽签的订单走同一套付款、超时关单、放弃（payment 第 8、11 节），关单以后不递补，库存退回。

1. `OrderClosedHandler` 用 `@TransactionalEventListener(phase = BEFORE_COMMIT)` 监听 payment 的 `OrderClosed`，只管 `source = FCFS`：
   - 查 `fd_fcfs_purchase` 取场次；
   - 插 `fd_fcfs_return`（`NEW`），主键已经有了就跳过。和关单在同一个事务里提交。
   - 查不到 `fd_fcfs_purchase`：记 error，不抛异常（不能让 payment 的关单失败）。
2. `ReturnWorker` 每秒用普通读取（不加 `FOR UPDATE`）取一批 `NEW` 和 `COUNTED`，按主键逐行处理，每行一个事务；改这一行状态的 `UPDATE` 带上原来的状态做条件，影响 0 行就是已经做过了，回滚、跳过。不按状态索引 `FOR UPDATE` 取一批：那样会锁住索引的间隙，关单插 `NEW` 要等它，而它在等 `sold` 那一行（消费者落库也在改），关单就被落库拖慢了。逐行：
   - 场次 `ACTIVE`、状态 `NEW`：一个事务里 `UPDATE fd_fcfs_sale_sku SET sold = sold - 1 WHERE sale_id = ? AND sku_id = ? AND sold > 0`，并把这一行改成 `COUNTED`；
   - 场次 `ACTIVE`、状态 `COUNTED`：执行 `fcfs_return.lua`，改 `DONE`（脚本回失败说明已经退过，也改 `DONE`）；
   - 场次 `SETTLED`：改 `SKIPPED`，`sold` 不动。数量已经由第 7 节的式子算回下个场次，不往旧场次退。
   - Redis 出错：留着 `COUNTED`，下一轮再试。
   - **先减 `sold`、再退回 Redis**：顺序反过来的话，退回 Redis 的那一件可能马上被人抢到，落库时 `sold` 还没减，被库里的上限挡住，一个回了 200 的人就没有订单了。
   - `sold` 不在第 1 步减：那一步在 payment 关单的事务里，热点行的锁等待会拖慢、甚至拖垮关单。
3. 场次 `ACTIVE` 时退回去的，停售前还能被别人买到。

## 17. 场次结算

`SaleSettler` 每 10 秒找 `ACTIVE`、`NOW >= 停售时间 + settle-after`（默认 2 分钟，比 `reserve-grace` 长）的场次。取消了的从 `cancelled_at` 算。

1. 跑一次对账（第 15 节）。
2. 这些条件都满足才结算：
   - 没有 `STARTED` 的调拨；
   - 各桶没有 `R`、`C` 状态的预留；
   - 每条 `P` 预留都有 `fd_fcfs_purchase`；
   - 这个场次没有 `NEW`、`COUNTED` 的退库存。

   不等下单队列和死信队列清空：这两个队列各场次共用，别的发售在卖时要等，一条死信就能让全系统的场次都结算不了。上面三条已经说明本场次的预留都落了库或者处理掉了，队列里剩下的消息认领会失败、被分辨掉（第 13 节第 1 步），不会再改本场次的数。死信条数照常在场次页显示。
3. 满足：先和库比（第 15 节第 3 步）。第一次对不上，这一次先不结算（记在 `SaleSettler` 的内存里，应用重启就从头数）；连着两次对不上，记 `ORDER_DIFF`，接着结算。然后每个款式记一行 `fd_reconcile_run`（`expected = quantity`，`actual = 剩余 + 预留条数`，`action = NONE`），状态改 `SETTLED`，写 `settled_at`。之后这场发售可以建下一个场次。
   - 第 15 节第 3 步记了 `STOCK_DIFF`、`ORDER_DIFF` 的，照样结算，`MANUAL` 那一行留着给人看。理由：下个场次能卖多少按第 7 节的式子从库里算，不读 Redis；落库又有库里的上限。所以 Redis 的数错了，不会让下个场次多卖或少卖。挡着不结算，只是让这场发售卖不了，数也不会因此变对。
4. 停售 30 分钟（`settle-timeout`）还没满足：记一行 `MANUAL`（只记一次），管理端场次页显示「结算卡住」和卡在哪一条，要人处理。

Redis 里的 key 不删，到 `EXPIREAT` 自己过期，留着给管理端和排查看。

## 18. 崩溃和故障时各是什么结果

| 什么时候出事 | 用户看到什么 | 怎么恢复 | 库存 |
|---|---|---|---|
| Lua 执行前 `kill -9` | 连接断开 | 什么都没发生，重试就是新的一次 | 没动 |
| Lua 扣了库存、消息还没发出去 | 连接断开 | 预留停在 `R`；用户重试会重发消息；不重试的，60 秒后补偿，这个人可以再抢 | 补回 |
| 消息发了、broker 确认了、还没改 `C` | 连接断开 | 消费者认领，建订单；万一 60 秒内没认领，补偿掉，消息到了也丢掉 | 订单或补回，二者之一 |
| 改了 `C`、还没回 200 | 连接断开 | 消费者一定会建订单；用户在「我的订单」看到 | 变成订单 |
| 回了 200 | 抢到了 | 消费者建订单 | 变成订单 |
| 消费者认领了（`P`）、事务没提交 | — | 消息没确认，重新投递，再认领一次（`P` 还是 `P`），建订单 | 变成订单 |
| 订单建了、消息没确认 | — | 重新投递，`AlreadyCreated`，`fd_fcfs_purchase` 跳过 | 不变 |
| 调拨记了库、取了、还没加 | 这次请求 503 或断开 | 对账第 1 步做完 | 不丢 |
| Redis 超时（任何一步） | 503 加 `Retry-After` | 重试幂等：已预留就接着发消息 | 不会多扣 |
| broker 连不上 | 202 | 预留停在 `R`，60 秒后补偿 | 补回 |
| MySQL 一直写不进去 | 已经回了 200 的人看到「订单生成中」一直不消失 | 消息进死信，对账记 `MANUAL`，人工重放 | 预留停在 `P`，不补偿 |
| 消费者认领、落库时 Redis 出错（超时、连不上、切主） | Redis 回来以前「我的订单」里看不到这一单（`pending` 也读 Redis） | 消息放回队列，隔 1 秒再投递，不进死信；Redis 回来以后照常认领、建订单（第 13 节） | 变成订单 |
| Redis 切主 | 见下表 | 见下表 | 不会超卖 |

**Redis 切主。** 不做登记那样的核对模式（第 27 节第 6 条）。异步复制会丢主节点最后一段还没复制过去的写入；每个脚本的写入是整体复制的，新主上是「少了最后一段」的一份完整状态。按丢的是什么，分开看：

| 丢了什么 | 不处理的话 | 怎么发现 | 怎么处理 |
|---|---|---|---|
| 一次抢购（扣减、去重位、预留一起丢；消息已经确认，用户可能收到了 200） | 消费者认领失败，把消息当成「被补偿了」丢掉。**回了 200 却没有订单**，没人知道 | 消费者认领失败时查补偿记录，单号不在里面（第 13 节第 1 步） | 记 `RESERVATION_LOST`，不建订单；`/fcfs/me` 告诉粉丝没有成交；`MANUAL` 给人处理。这一件在 Redis 里还在，会卖给别人，不少卖 |
| 只丢了确认（`C` 退回 `R`；抢购和消息都在，用户可能收到了 200） | 消费者在宽限期内认领就没事，照常建订单。没赶上的（比如消息积压超过宽限期）：对账把它当成没告诉成功的 `R` 补偿掉；消息到了，在补偿记录里查到，当成「补偿过的」丢掉。**回了 200 却没有订单** | **发现不了**：和 202、连接断开以后被补偿的 `R` 一模一样，系统不知道这个人收到过 200，所以也记不了 `MANUAL` | 尽量让消费者赶在宽限期内认领：消费者碰到 Redis 出错放回队列、不进死信（第 13 节），切主后 Redis 一回来就认领；Redis 刚恢复的一个宽限期内对账不补偿（第 15 节第 2 步），切主本身超过宽限期时消费者也有一整个宽限期。没赶上的，`/fcfs/me` 列出这个人被补偿的单号，写「这一单没有成交」（第 19 节）。库存补回了，不超卖也不少卖 |
| 认领（`P` 退回 `R` 或 `C`），订单已经在库里 | `R` 过 60 秒被补偿：剩余加一、去重位清零，**超卖**；`C` 永远不被补偿，结算卡住 | 对账补偿以前先查库（第 15 节第 2 步） | 改回 `P`，不补偿 |
| 去重位 | 同一个人这场能再抢到一件 | 落库撞 payment 的一人一单，`UserHasOtherOrder` | 记 `HAS_ORDER`，那一件退回 Redis；`/fcfs/me` 告诉他这次没有成交，他原来的订单不受影响 |
| 抢购和认领都丢了，但消费者已经把订单建进库里（丢的那一段里，消费者正好建完） | Redis 里多出一件，**超卖** | 落库时库里的上限挡住最后那一个（第 13 节） | 那个人回了 200 却没有订单：记 `OVERSOLD`，`/fcfs/me` 告诉他；结算前和库比，记 `ORDER_DIFF` |
| 补偿（预留回来了） | 同一条预留再补偿一次 | — | 补偿记录已经有，`fcfs_compensate.lua` 照常做，结果一样 |
| 退库存（库里 `DONE`；`fcfs_return.lua` 删 `P` 和剩余加一是一个脚本，一起丢：`P` 回来了，剩余没加） | 少卖一件。Redis 自己的式子照样成立，不会有 `STOCK_DIFF` | 结算时和库比：`P` 的条数比活订单数多一，记 `ORDER_DIFF` | 照样结算；下个场次的式子从库里算，这一件算回来 |
| 调拨的一步 | 少卖，或者 Redis 里多出一件 | 结算前 `STOCK_DIFF` | 多出来的那件由库里的上限挡住；少的下个场次算回来 |

所以切主以后：**不会超卖**（库里的上限）；**回了 200 却没有订单可能发生**，分两种：

- 丢了一次抢购、Redis 多出一件、丢了去重位：消费者落库时发现，记 `fd_fcfs_rejection` 和 `MANUAL`，`/fcfs/me` 的 `rejected` 告诉粉丝，交给人处理；
- 只丢了确认、消费者又没赶在宽限期内认领：系统分不出这个人收到过 200，记不了 `MANUAL`，只能靠 `/fcfs/me` 的 `compensated` 让粉丝看到这一单没有成交。消费者碰到 Redis 出错不进死信，就是为了让这种情况尽量少。

第 21 节第 17 条按表里每一行改 Redis 的数据造出来，逐行测。

## 19. 接口

通用约定照 `build/draw-api.md` 第 6 节。本模块的时间都带时区到毫秒，因为倒计时要精确到秒以下。

### 19.1 用户

| 方法和路径 | 请求 | 成功 | 错误 |
|---|---|---|---|
| `GET /api/drops/{dropId}/fcfs` | — | 200 `FcfsSaleView`（`sale` 可能没有） | 404 `DROP_NOT_FOUND` |
| `POST /api/drops/{dropId}/fcfs/purchases`（要登录） | `{skuId}` | 200 `PURCHASED`；202 `PROCESSING` | 见第 11 节 |
| `GET /api/drops/{dropId}/fcfs/me`（要登录） | — | 200 `MyFcfsView` | 404 `DROP_NOT_FOUND` |

「我的订单」用 payment 的 `GET /api/orders/me`，`pending` 里是本模块的预留。

```ts
interface FcfsSaleView {
  /** 这场当前的场次；没有 ACTIVE 场次时没有这个字段 */
  sale?: {
    saleId: number;
    opensAt: string;
    closesAt: string;
    /** UPCOMING 没开售，OPEN 在卖，CLOSED 已停售，CANCELLED 已取消 */
    phase: 'UPCOMING' | 'OPEN' | 'CLOSED' | 'CANCELLED';
    skus: {
      skuId: number;
      skuName: string;
      priceCents: number;
      /** 这个场次放出的数量 */
      quantity: number;
      /** 各桶和总池都卖完了。每秒算一次，有延迟 */
      soldOut: boolean;
    }[];
  };
  /** Redis 的时间，倒计时用它校准 */
  serverTime: string;
}

interface MyFcfsView {
  /** 确认了却没有成交的（第 13 节第 4 步、第 18 节），按时间倒序；正常时是空数组 */
  rejected: {
    orderNo: string;
    skuId: number;
    skuName: string;
    reason: 'OVERSOLD' | 'HAS_ORDER' | 'RESERVATION_LOST';
    acceptedAt: string;
  }[];
  /**
   * 被对账补偿掉的预留（第 15 节第 2 步，fd_fcfs_compensation）：名额退回了，没有订单。按时间倒序。
   * 这个人在这场发售有先到先得订单（fd_fcfs_purchase，不论订单状态）时是空数组：他后来抢到了，旧单号不再显示；
   * 补偿结果不明、其实被消费者认领建了订单的那一行（第 15 节第 2 步第 4 条），也因此不会显示。
   */
  compensated: {
    orderNo: string;
    skuId: number;
    skuName: string;
    acceptedAt: string;
  }[];
}

type PurchaseResponse =
  | { result: 'PURCHASED'; orderNo: string; skuId: number; repeated?: true }
  | { result: 'PROCESSING'; orderNo: string; skuId: number };
```

409 的错误体照 Problem Details，`code` 是第 11 节的那些；`ALREADY_HAS_ORDER` 带 `orderNo`，`SALE_NOT_OPEN` 带 `opensAt`。503 带 `Retry-After` 头。

### 19.2 管理端（ADMIN）

| 方法和路径 | 请求 | 成功 | 错误 |
|---|---|---|---|
| `GET /api/admin/drops/{id}/fcfs` | — | 200 `AdminDropFcfsView` | 404 `DROP_NOT_FOUND` |
| `POST /api/admin/drops/{id}/fcfs-sales` | `CreateSaleRequest` | 201 `AdminSaleView` | 第 7 节的那些 |
| `GET /api/admin/fcfs-sales/{saleId}` | — | 200 `AdminSaleView` | 404 `SALE_NOT_FOUND` |
| `POST /api/admin/fcfs-sales/{saleId}/cancel` | — | 200 `AdminSaleView`；重复取消也是 200 | 409 `SALE_SETTLED` |
| `POST /api/admin/fcfs-sales/{saleId}/reconcile` | — | 200 `ReconcileResult` | 409 `SALE_SETTLED` |

```ts
interface CreateSaleRequest {
  opensAt: string;
  closesAt: string;
  /** 默认 8 */
  stockBuckets?: number;
  /** 默认 20 */
  poolPercent?: number;
  /** 没填的款式是 0 */
  restocks: { skuId: number; quantity: number }[];
}

interface AdminDropFcfsView {
  backfillFinished: boolean;
  /** 递补截止（payment 的 fd_order_issue）；还没发订单时没有 */
  backfillDeadline?: string;
  /** 现在建场次，每个款式能卖多少（第 7 节的式子，补货按 0 算） */
  sellable: { skuId: number; skuName: string; released: number; restocked: number; liveOrders: number; sellable: number }[];
  /** 按 id 倒序 */
  sales: AdminSaleView[];
}

interface AdminSaleView {
  saleId: number;
  status: 'ACTIVE' | 'SETTLED';
  phase: 'UPCOMING' | 'OPEN' | 'CLOSED' | 'CANCELLED';
  opensAt: string;
  closesAt: string;
  stockBuckets: number;
  poolPercent: number;
  warmedAt?: string;
  settledAt?: string;
  skus: {
    skuId: number;
    restockQty: number;
    quantity: number;
    /** 每个桶和总池：初始、Redis 里的剩余（Redis 读不到时没有） */
    buckets: { stockBucket: string; initial: number; remaining?: number }[];
    reservations: { reserved: number; confirmed: number; persisting: number };
    liveOrders: number;
  }[];
  transfers: { done: number; started: number };
  deadLetters: number;
  /** 最近 20 条 */
  reconcileRuns: { action: 'NONE' | 'COMPENSATED' | 'MANUAL'; skuId: number; diff: number; createdAt: string }[];
  /** 结算卡住时写卡在哪一条 */
  settleBlockedBy?: string;
}

interface ReconcileResult {
  transfersFinished: number;
  compensated: number;
  manual: number;
}
```

## 20. 配置

`fairdrop.fcfs`（`FcfsProperties`，放 application）：

| 键 | 默认 | 说明 |
|---|---|---|
| `schedules.enabled` | true；test 是 false | 五个定时任务的总开关。测试直接调 `warmOnce`、`reconcileOnce`、`settleOnce`、`returnOnce` |
| `schedules.threads` | 5 | 本模块自己的线程池的线程数，一个任务一个线程，见表下 |
| `min-lead` | 2m；bench 是 5s | 建场次时开售至少在多久以后 |
| `default-stock-buckets` | 8 | |
| `default-pool-percent` | 20 | |
| `transfer-batch` | 50 | 一次调拨想取多少 |
| `confirm-timeout` | 3s | 等 broker 确认的上限，要小于 `spring.mvc.async.request-timeout` |
| `publisher.threads`、`publisher.queue-capacity` | 照登记的默认 | 发消息的线程池 |
| `reserve-grace` | 60s | `R` 状态的预留多久以后补偿 |
| `reconcile-interval` | 10s | |
| `settle-after` | 2m | 停售多久以后开始结算，要大于 `reserve-grace` |
| `settle-timeout` | 30m | |
| `rabbit.queue` | `fairdrop.fcfs-order`；bench 加 `.bench`，test 加 `.test` | |
| `listener.concurrency` | 4 | |
| `listener.redis-requeue-delay` | 1s | 消费者碰到 Redis 出错，等多久再把消息放回队列（第 13 节） |
| `listener.start-delay` | 0 | 应用起来以后，消费者晚多久开始收消息。只给 kill 演练用（第 22 节），让杀之前确认了的预留一定碰上一轮对账 |

**定时任务照 `_architecture.md` 第二节「定时任务和线程池」，写法和 payment 第 19 节一样。** 五个任务在 `FcfsSchedules` 里写 `@Scheduled`，不写 `scheduler = …`；`FcfsSchedules` 自己建一个私有的 `ThreadPoolExecutor`（线程名前缀 `fcfs-`，`@PreDestroy` 里关），`@Scheduled` 方法把这一轮交给它就返回，同一个任务上一轮没跑完就跳过；不建 `TaskScheduler`、`Executor` 类型的 bean。要隔离是因为预热要写十万个去重位、对账要扫所有预留，都可能跑几秒；场次缓存每秒刷新，抢购靠它，不能被这些拖住，也不能拖住 draw 的 `DrawSchedule`。

## 21. 测试

测试不访问外网。要换配置的测试类自己加 `@DirtiesContext`。

**单元测试（不起 Spring、不起 Redis）：**

- `Sellable`：释放、补货、活订单三项的组合；结果为负时报错（说明数据不对）。
- `StockBuckets`：`floorMod` 落桶；数量分配的边界（数量小于 N、`pool_percent` 是 0、整除和不整除）。
- `TransferPlan`：来源顺序；总池取 `min`，桶取一半向上取整。
- `PurchaseOutcome`：每个返回码对应的 HTTP 结果。

**集成测试（起 MySQL、Redis、RabbitMQ）：**

1. 建场次：
   - 递补没结束 409；有 `ACTIVE` 场次 409；全是 0 时 409；时间不对 400；配置快照是 v1 的发售 409 `DROP_HAS_NO_PRICE`；
   - 可卖数量 = 释放 + 补货 − 活订单；上一个场次结算以后，它没卖掉的、结算后关单的，都算进下一个；
   - 两个管理员同时建，只有一个成功。
2. 预热：中签的人、关过单的人的去重位是 1；预热中途抛异常，再跑一次结果一样；`ready` 不是 1 时抢购回 503 `SALE_NOT_READY`。
3. **并发抢购**：1000 人抢 100 件（2 个桶 + 总池，`CountDownLatch` 同时开始）：订单正好 100，没有一个人两张；Redis 里的式子成立。
4. 同一个人并发 50 次：只有一张订单；回 200 的都是同一个单号。
5. 两个款式：一个人抢了 A 再抢 B，回 `repeated`、单号和款式都是 A 的。
6. 中签的人、关过单的人抢：409 `ALREADY_HAS_ORDER`，带他的单号。
7. 调拨：
   - 本桶空了从总池调，继续卖；总池空了从别的桶调；
   - 所有用户都落在同一个桶（用户 id 都是 N 的倍数）：照样全部卖完，没有少卖；
   - 取了、还没加的时候抛异常：对账以后式子成立、库存全部还能卖出去；
   - 锁过期、两个请求同时调拨：式子成立；
   - 卖完：所有来源读到 0 时不插 `fd_stock_transfer`；写了售罄标记，1 秒内同一款式的「桶空了」直接回 `SOLD_OUT`、不拿锁；等锁的请求看到标记回 `SOLD_OUT`，不回 503；标记过期以后，别的桶退回来的库存能被买到。
8. **回了 200 一定有订单**：
   - 收到 200 以后停掉消费者，等 `reserve-grace` 过去（测试里把它调成 1 秒）再跑对账，再启动消费者：订单照样建出来，没被补偿；
   - broker 不确认（故障注入让确认超时）：回 202，预留停在 `R`；过了宽限期对账补偿，库存回来，这个人可以再抢；
   - 补偿以后那条消息才到：消费者认领失败，不建订单，式子成立；
   - 补偿以后这个人又抢到（新单号），旧消息这时才到：认领失败（单号对不上），只有新单号的一张订单，式子成立。
9. Redis 超时（故障注入）：回 503 带 `Retry-After`，不是 500；超时那次脚本其实执行了的，重试拿到同一个单号。
10. 落库：同一条消息投递 3 次只有一张订单，`sold` 只加一次；`UserHasOtherOrder` 记 `HAS_ORDER`、那一件退回 Redis、消息确认，不进死信；暂时的数据库错误重试以后成功。
    - Redis 出错：故障注入让认领脚本连续 5 秒轮流抛命令超时、连接异常和 `RedisReadOnlyException`，消息放回队列、不进死信；Redis 恢复以后建出订单，死信条数是 0。故障注入让脚本回 `ERR` 开头的错误（message 里不带 `READONLY`、`LOADING`，比如 `ERR user_script:1: …`）：进死信。故障注入让脚本抛 message 是 `ERR Error running script … READONLY You can't write against a read only replica.` 的 `RedisCommandExecutionException`：放回队列、不进死信（先 `classify` 再判 `ERR` 的顺序）。
    - Redis 刚恢复：故障注入让对账碰到一次 Redis 出错，接着的 `reserve-grace` 内（测试里调成 1 秒）再跑对账，过了宽限期的 `R` 不补偿，`compensate_deferred` 加一；过了这段时间再跑，补偿。消费者碰到的 Redis 出错也算：消费者放回一条消息以后的宽限期内，对账同样不补偿。上限：每隔不到一个宽限期就注入一次 Redis 出错，从第一次推迟算起达到两个宽限期的那轮断言 `R` 被补偿、`compensate_defer_capped` 加一、`compensate_deferred` 不变；下一轮仍有错误时重新推迟，`compensate_deferred` 再加一。
    - 第 13 节第 4 步做到一半：`fd_fcfs_rejection` 有行、`fcfs_reject.lua` 没执行、消息进了死信。对账第 4 步重做脚本，预留删掉，不记 `PERSIST_MISSING`，场次能结算。
11. 订单生成中：消费者停着的时候，`GET /api/orders/me` 的 `pending` 里有这一条；消费者跑完以后它在订单列表里，`pending` 里没有；Redis 出错时 `pending` 是空的，接口照样 200。
12. 关单退库存：先到先得的订单超时关单、放弃，库存回到原来的桶，只回一次（`OrderClosed` 来两次也一样）；关单的事务回滚时 `fd_fcfs_return` 也没有；场次结算以后关单的标 `SKIPPED`。
13. 结算：条件都满足时结算，每个款式一行记录；有 `R` 预留、有 `STARTED` 调拨、有 `NEW` 或 `COUNTED` 的退库存时不结算；下单队列里有别的场次的积压、死信队列不空时照样结算；结算以后能建下一个场次。
    - 式子的核对：在卖的时候一边调拨一边对账 100 次，不记 `MANUAL`；停售以后测试里改掉一个桶的剩余，结算前那一次记 `STOCK_DIFF`，再跑一轮不多记一行，场次照样结算，下个场次的可卖数量按库算、不受影响。
    - 和库比：结算的条件挡着 `NEW`、`COUNTED`，所以这一条直接调比对那一步，不经过条件检查。停售以后有一张订单刚关单（`NEW`）、一张退了一半（`COUNTED`）时比：两条式子成立，不记 `ORDER_DIFF`。另一个用例走完整的结算，测试里多写一条 `P`：第一次对不上，这次不结算；第二次记 `ORDER_DIFF`，并结算。
14. 取消：取消以后抢购 409 `SALE_CANCELLED`；已经预留的照常落库；取消时写 Redis 出错（故障注入），接口照样 200，下一轮对账写上标记，之后抢购 409 `SALE_CANCELLED`。
15. 定时任务（第 20 节）：
    - 测试 profile 里定时任务都不跑；`fcfs:` 前缀和 `.test` 队列由 `TestStateReset` 清；
    - 另有一个打开定时任务的测试类（`@DirtiesContext`）：本模块的任务跑在 `fcfs-` 开头的线程上，`DrawSchedule` 的任务仍在 `scheduling-` 开头的线程上；容器里的 `TaskScheduler` 只有 Spring Boot 的 `taskScheduler` 一个；
    - 上一轮没跑完，下一次触发跳过。
16. 架构测试 `FcfsArchitectureTest`：`_architecture.md` 第二节的两条。
17. **Redis 切主**：改 Redis 里的数据，把第 18 节「Redis 切主」表的每一行造出来，逐行断言：
    1. 丢了一次抢购：抢到 200 以后停住消费者，删掉预留、清掉去重位、剩余加回去，再放开消费者：不建订单，`fd_fcfs_rejection` 一行 `RESERVATION_LOST`，`MANUAL` 一行 `REDIS_LOSS`，`/fcfs/me` 里有它；这一件别人还能买到；
    2. 丢了认领：订单落库以后把 `P` 改回 `R`，过了宽限期跑对账：改回 `P`，没有补偿，`reclaimed` 加一；另一个用例改回 `C`：同样改回 `P`，结算不卡。正常的竞争不算：对账读到过了宽限期的 `C` 以后、查库以前（测试里在两步之间停住对账），让消费者认领并落库，再放开对账：`fcfs_reclaim.lua` 回「已经是 `P`」，`reclaimed` 不加，不记 `REDIS_LOSS`；
    3. 丢了去重位：同一个人落库以后清掉他的去重位，再抢：200，落库时记 `HAS_ORDER`，那一件回到 Redis，他只有原来那一张订单；
    4. Redis 多出一件：订单落库以后删掉它的 `P`、剩余加一，再让别人把库存抢光：库里活着的订单数正好是 `quantity`，最后落库的那个人记 `OVERSOLD`，`/fcfs/me` 里有它；结算前记 `ORDER_DIFF`；
    5. 丢了补偿：补偿以后把那条预留写回去，再跑对账：再补一次，`fd_fcfs_compensation` 只有一行，式子成立；
    6. 丢了退库存：退库存 `DONE` 以后把 `P` 写回去、剩余减一（脚本的两步一起丢）：Redis 自己的式子成立，不记 `STOCK_DIFF`；结算时记 `ORDER_DIFF`，照样结算，下个场次的可卖数量把这一件算回来；
    7. 只丢了确认：抢到 200（预留是 `C`）以后停住消费者，把 `C` 改回 `R`，过了宽限期跑对账，再放开消费者：补偿了，消息被丢掉（`fcfs.order.dropped` 加一），不建订单，不记 `fd_fcfs_rejection`、`MANUAL`；`/fcfs/me` 的 `compensated` 里有这个单号；这个人再抢到以后，`compensated` 是空数组。另一个用例改回 `R` 以后马上放开消费者（宽限期内）：照常建订单，没有补偿。
18. **库里的上限**：
    - `sold` 随落库加一、随退库存减一；重复投递不加；
    - 退库存在「减了 `sold`」和「退回 Redis」之间抛异常：这一行停在 `COUNTED`，下一轮退回；Redis 不会比库先多出一件；
    - payment 关单的事务里不改 `fd_fcfs_sale_sku`（关单只多插一行 `fd_fcfs_return`）；
    - 第 3 条的并发抢购结束后 `sold` 是 100；正常运行的测试里 `fd_fcfs_rejection` 都是空的。
19. **补偿记录**：先记、单独提交，再补（在两步之间让消费者处理这条消息：查得到补偿记录，丢掉，不记 `RESERVATION_LOST`）；补偿以后 `/fcfs/me` 的 `compensated` 里有这个单号；脚本回「状态是 `C` 或 `P`」时这一行删掉，回「没有这条预留」时留着；补偿以后才到的消息，在补偿记录里查到，丢掉，不记 `fd_fcfs_rejection`。

## 22. kill -9 演练

### 22.1 `bench/fcfs-kill-drill.sh`

只在 bench profile 上跑，用 `bench/lib.sh` 的 `bench_begin`、`bench_end`。

1. **造发售**：一个款式，名额 10，价格 599 元。用 bench 的压测用户登记 3 人，bench 提前截止，等 FixedBeacon 抽签公布、payment 发订单。3 人都中签、没有候补，所以发订单时游标就标上，递补结束（payment 第 9 节），另有 7 个名额释放。登记人数故意不为 0：draw-core 的代码对空名单没有特别处理，能不能走完抽签没有核实过，演练不依赖它。
2. **建场次**：补货 10000 件（加上释放的 7 件，`quantity = 10007`），8 个库存桶，总池 20%，10 秒后开售，开售 3 分钟后停售（bench 的 `min-lead` 是 5 秒）。
   - 应用用这几个值起（`bench/app.sh` 传环境变量）：`reserve-grace` 10 秒（仍大于 `confirm-timeout` 的 3 秒）、`reconcile-interval` 2 秒、`listener.start-delay` 15 秒（大于宽限期加一个对账间隔）。
   - 为什么：杀掉以后，积压的消息几秒就能清完，旧做法（宽限期加排空队列）在这里也不出错，两种做法的两个 0 分不开。消费者晚 15 秒起，杀之前确认了、还没认领的预留一定会碰上至少一轮对账：`C` 的必须跳过，`R` 的被补偿。这正是「补偿只碰 `R`」要证明的。
3. **主轮**：`LoadGen` 加 fcfs 模式，10 万个压测用户每人抢一次，并发 200；其中 30% 的用户 id 取成 8 的倍数，都落在 0 号桶，保证会调拨。每个请求记下用户、HTTP 状态、`result`、单号、开始和结束时间；每个 200 之后马上查一次 `GET /api/orders/me`，单号在订单列表或 `pending` 里才算「查得到」。这次查询和抢购一样，连接出错或 503 就按 `Retry-After` 重试，30 秒内查到就算查得到：杀掉的那几秒里连不上，不能算成查不到。
   - 连接出错或 503：90% 的用户用同一个用户重试，等 `Retry-After`（没有就 1 秒），按时间限：从第一次失败算起重试 30 秒。杀掉以后等 5 秒再拉起，加上 Spring 启动的时间，按次数限可能还没拉起来就用完了。另外 10% 的用户（用户 id 除以 10 余 3 的）连接断开以后不重试，留下只能靠补偿收回的 `R`。
   - 宽限期调短了（第 2 步），重试的人有的会走「已预留」那条路（第 11 节），有的会碰到自己的预留已经被补偿，用新单号重新抢；他的旧消息到了，认领时单号对不上，被丢掉。这两种都是演练要考的。`requests.csv` 记每一次尝试，`summary.json` 按用户算最终结果。
4. **杀应用**：按进度杀，不按时间。脚本每 200 毫秒用 `redis-cli` 读各桶和总池这个款式的剩余，加起来；卖出 40%（剩余 ≤ `quantity` 的 60%）时 `kill -9` 应用，5 秒后用 `bench/app.sh` 拉起来（消费者再晚 15 秒）。按时间杀的话机器快慢不同，可能杀在开售以前或者卖完以后，测不到卖到一半的状态。`LoadGen` 不停，期间的失败照常记下、照常重试。
5. **收尾**：主轮结束以后等场次结算（最多 10 分钟，超时判失败）。
6. **算数**（`bench/fcfs_audit.py`，直接查库和 Redis）：
   - **守恒差** = `quantity` − 各桶和总池的 Redis 剩余 − 这个场次活着的先到先得订单数（`fd_fcfs_purchase` 连 `fd_order`，状态待付款或已付款）。演练里没人付款，付款窗口 30 分钟，结算时订单都还是待付款。等于 0 才对；负数是超卖，正数是丢了库存；
   - **提示抢到却没订单** = 回过 200 的单号里，`fd_order` 里没有的个数；
   - 另外输出：200、202、409 `SOLD_OUT`、503 各多少；补偿条数；消费者丢掉的旧消息条数（`fcfs.order.dropped`）；对账跳过的过了宽限期的 `C` 条数（`confirmed_skipped`）和它们的单号；调拨次数；200 之后 30 秒内查不到的次数（应该是 0）；死信条数；下单队列积压的峰值（脚本每秒读一次队列长度）、最后一条消息落库的时间（`fd_fcfs_purchase.created_at` 的最大值，离停售多少秒），看落库被 `sold` 那一行串起来以后有多慢；`fd_fcfs_rejection` 按原因的条数、`reclaimed` 条数、`REDIS_LOSS` 的 `MANUAL` 条数。
7. **有效性**：下面都满足才算一次有效，输出 `valid: true/false`，并列出缺了哪条：
   - 杀之前和拉起以后都有 200；杀的那一刻有请求失败（连接断开）；连接断开以后重试拿到 200 的用户至少 1 个；调拨至少 1 次；卖完了（最后有 409 `SOLD_OUT`）；
   - 补偿条数大于 0；消费者丢掉的旧消息大于 0；
   - 对账跳过的过了宽限期的 `C` 大于 0，并且这些单号最后都有订单。这一条直接说明补偿碰到了该跳过的预留，没有动；
   - `fd_fcfs_rejection`、`reclaimed`、`REDIS_LOSS` 都是 0。`kill -9` 杀的是应用，Redis 不丢数据，这几样不为 0 就是 bug。
8. 跑 3 次，结果在 `bench/results/<窗口>/fcfs/run-<n>/`：`summary.json`、`requests.csv`、`audit.json`。

### 22.2 接进统一压测

- `bench/window.sh` 加 fcfs 块（3 次）。
- `bench/resume-metrics.yaml` 登记：守恒差、提示抢到却没订单，都取 all-zero；`valid` 取 all-true。
- 构建阶段只冒烟：1 万用户、补货 1000 件，跑一次，两个数都是 0 并且有效，输出贴进 PR。不出正式数字。

## 23. 验收

- `make test`、`make web-test` 全过，PR 里列出比基线多的用例。
- 第 21 节每一条都有测试。
- 并发抢购的测试里订单数正好等于数量，没有一个人两张；Redis 里的式子成立。
- 冒烟的 `fcfs-kill-drill.sh` 有效，守恒差和「提示抢到却没订单」都是 0。
- 第 21 节第 17 条（Redis 切主表的每一行）、第 18、19 条都有测试。
- 架构测试过；domain 不 import Spring Web、MyBatis Mapper、AMQP、Redis 客户端。
- 依赖超时的路径回 503 加 `Retry-After`，没有 500。
- 第 19 节的接口和实现一致，有出入的写进 PR「说明里的缺口」。
- 登记的已有测试全部照过。

## 24. 给前端的页面要点

前端由 Claude 照这一节和第 19 节做，Codex 不用做。

1. **发售详情**：有场次时加「先到先得」一块：开售倒计时（用 `serverTime` 校准）、每个款式的价格和「立即购买」、售罄标记。按钮在没开售、已停售、已取消、售罄时不可用。
2. **抢购结果**：
   - 200：「抢到了」，链到这张订单去付款；
   - 202：「正在确认」，每 2 秒查一次「我的订单」，最多 90 秒（比补偿的 60 秒长）；看到订单就改成「抢到了」，`pending` 里有就写「订单生成中」，两边都没有就照本节最后一条查 `/fcfs/me`，那里也没有才写「没有抢到」；90 秒到了还在 `pending` 里，写「还在确认，稍后在我的订单查看」；
   - 409 `SOLD_OUT`：「卖完了」；`ALREADY_HAS_ORDER`：「你在这场已经有订单」，链到那张订单；
   - 503：读 `Retry-After`，按钮倒计时以后自动再试一次，写「人太多，正在重试」；只自动重试一次，之后让用户自己点。
   - 200 或 202 以后，订单列表和 `pending` 里都找不到这个单号时，再查 `GET /api/drops/{dropId}/fcfs/me`：`rejected` 里有它，写「很抱歉，这一单没有成交」，按 `reason` 补一句：`OVERSOLD`「库存核对时发现已经卖完」；`HAS_ORDER`「你在这场已经有订单」，链到那张订单；`RESERVATION_LOST`「系统故障，请联系客服」。`compensated` 里有它：写「这一单没有成交，名额已经退回」，场次还在卖就加「可以再抢一次」。发售详情页的先到先得一块也显示这两种；但这场发售在「我的订单」里有订单、或者 `pending` 里有这场的预留时，不显示 `compensated`：他又抢到了，新单号还在生成中，旧单号的「没有成交」会让人以为新的也没成。
3. **我的订单**：`pending` 排在最前面，标「订单生成中」（payment 第 23 节已经写了）。
4. **管理端发售详情**加「先到先得」页：递补是否结束、每个款式现在能卖多少、场次列表；建场次的表单（开售停售时间、每个款式的补货数量、桶数和总池比例收在「高级」里）；场次详情：各桶的初始和剩余、预留各状态的条数、调拨、死信、对账记录、「立即对账」「取消场次」两个按钮。
5. 文案放 `skins/`。Playwright 走查：建场次 → 开售 → 抢到 → 去付款；卖完以后显示售罄。

## 25. 要改的文档

- `docs/requirements.md`：DROP-5、FCFS-1 到 FCFS-6 的状态；4.7 节按这份说明改（场次、库存桶、确认点、补偿、503）；第 8 节待定 6 写成定了（说明的 PR 里已经标了）。
- `docs/database.md`：4.6 节按第 9 节写全（说明的 PR 里改了五处：第 3 节 `fd_drop` 的 `mode` 一行；`fd_drop_quota.store_id` 的说明；4.6 节的引言和 `fd_stock_bucket`；5.3 节 ER 图加 `fd_fcfs_sale`、改 `fd_stock_bucket` 的列；第 6 节 DROP-5 一行。`fd_stock_transfer` 还是旧的列，实现时照第 9 节改，ER 图里它的那条线跟着改）；4.3 节 `fd_order` 的说明里 FCFS-3、FCFS-4 怎么落；5.3 节 ER 图加新表；第 6 节对照表。
- `docs/database.md` 4.6 节写全时，带上 `fd_fcfs_sale_sku.sold`、`fd_fcfs_return` 的 `COUNTED`、`fd_fcfs_compensation`、`fd_fcfs_rejection`。
- `docs/design.md`：确认点、预留的三个状态、补偿和落库为什么不会撞、分桶的理由和本机测不出收益、调拨的两步、可卖数量的式子、为什么要等递补结束；Redis 走快路、数据库说了算（库里的上限、减 `sold` 和退回 Redis 的先后），第 18 节 Redis 切主的表。
- `docs/architecture.md`：fcfs 模块，实现 payment 扩展点这条边。
- `docs/api.md`、`docs/testing.md`、`docs/benchmark.md`（演练）、`docs/frontend.md`、`CHANGELOG.md`。
- `README.md`「功能」：「先到先得」挪到「已实现」。
- `docs/handoff/changes/fcfs.md`：含「用到的模式」；第 16 章（先到先得与写热点）的要点；第 18 节的两张表，课程要用；第 27 节七条的理由。Redis 切主课程要照实讲：会丢最近的写入；库里的上限保证不超卖；回了 200 的人可能没有订单，多数能发现、会告诉他、要人工处理；只丢了确认的那一种系统分不出，只能让他在页面上看到这一单没有成交，消费者碰到 Redis 出错不进死信，就是为了让它少发生。
- 不改 `course/`。

## 26. 简历和面试

简历第 4 条（计划第二节）：「先到先得的失败路径：补货的名额，以及递补截止或候补用完后剩下的名额，开放先到先得。同一个 Lua 判开售、一人一单并扣名额，下单消息经 broker 确认才回抢到了，落库前按 Redis 预留显示生成中，对账任务按订单补偿名额；名额分桶，桶空时跨桶调拨。主轮中 kill -9 应用，守恒差【0】、提示抢到却没订单【0】人。」

| 数 | 口径 | 怎么测 |
|---|---|---|
| 守恒差【0】 | 22.1 第 6 步的式子 | 统一压测的 fcfs 块，3 次都要有效、都是 0 |
| 提示抢到却没订单【0】人 | 回过 200 的单号里没有订单的个数 | 同上 |

面试会追问的：

- 回了「抢到了」，怎么保证一定有订单？——回 200 之前把预留改成「已确认」；补偿只补「没确认」的；消费者和补偿都是比较后再改的 Lua，在同一个 key 上串行，谁先改成谁的。所以告诉了成功的不会被补偿，消息经 broker 确认是持久的，最后一定落库。前提是 Redis 不丢数据，丢了的情况见下一问。
- Redis 切主会怎样？——没做登记那样的核对模式，用数据库兜底。落库时 `sold < quantity` 才加一，所以库里不会超卖；关单退库存先减 `sold` 再退回 Redis，正常时这个上限挡不住任何一个回了 200 的人。切主丢了认领的，对账补偿以前先查库，改回去，不补偿。丢了一次抢购的，回了 200 的人可能没有订单：消费者认领失败时查补偿记录，单号不在里面，就知道是 Redis 丢了，记下来、页面上告诉他、交给人处理。只丢了「改成已确认」那一步的分不出来：预留回到「没确认」，和没告诉成功的一模一样，消费者没赶在宽限期内认领，就被补偿掉。所以消费者碰到 Redis 出错不进死信、放回队列，Redis 一回来就认领；没赶上的，页面上列出他被补偿的单号，告诉他没有成交。只看 Redis 自己的式子查不出这些：新主上是少了最后一段的一份完整状态，式子照样成立，所以结算前要和库比。
- 应用在扣了库存以后被杀会怎样？——预留停在「没确认」，用户没收到成功；60 秒后对账补回库存，这个人可以再抢。
- Redis 超时怎么办？——回 503 加 `Retry-After`。脚本可能执行了，重试会看到自己的预留，接着发同一条消息，不会多扣。
- 为什么分桶？本机看得出效果吗？——一个爆款的请求都扣一个 key，在 Cluster 下就压在一个节点上。分桶以后每个桶一个 hash tag，一个 Lua 只碰一个桶，在 Cluster 下分到不同节点。本机是一主一从，测不出吞吐收益，测的是调拨的正确性。
- 一个桶空了别的桶还有，会不会少卖？——先从总池调，再从别的桶调，最多取一半；所有来源都是 0 才回卖完。调拨先记库，两步各自按调拨号幂等，挂了由对账做完。
- 一人一单怎么判？多个款式呢？——用户固定落一个桶，去重位在这个桶里，一个人不管买哪个款都查同一位。中签的、关过单的人在预热时写进去。
- 为什么先到先得要等递补结束？——递补还在进行时，抢到的人订单还没落库，递补读库看不到，可能又给他发了递补订单；他的先到先得订单就建不出来了。等递补结束，这种交错就不存在；也合「候补优先」。
- 订单关了库存回哪？——场次还在，回原来的桶；场次已经结算，就不回旧场次，下个场次按式子算回来。
- 卖完以后还有大量请求，会不会打到数据库？——不会。调拨前先读来源的剩余，是 0 就不记调拨；卖完写一个 1 秒的售罄标记，之后的请求连锁都不拿，直接回卖完。

## 27. 主人定了的做法（2026-11-30）

下面七条原来是默认做法，主人 11-30 照建议定了。

1. **补货也要等递补结束才能开卖**（第 7 节）。理由：不这样做，就要让递补看到 Redis 里的预留，payment 就要依赖本模块；也合 D9 的「候补优先」。代价是补货最长等一个递补窗口（72 小时）。登记人数不超过名额的发售（每个款式都没有候补）不用等：payment 发订单时就把游标标上了，递补当场结束，可以马上建场次。
2. **payment 第 26 节第 7 条（候补已有订单就跳过）现在正常走不到了。** 有了门槛，候补的人不会先有先到先得的订单。payment 的说明里已经改成「留作防御」，主人知道了。
3. **待定 6 定成异步落库**：简历第 4 条写的就是「下单消息经 broker 确认才回抢到了」。说明的 PR 把 requirements 第 8 节第 6 条标成定了。
4. **一场发售同时最多一个场次**，没卖完的和后来释放、后来关单的，都按第 7 节的式子算进下个场次。不然要按场次记账。
5. **释放出来的名额等管理员建场次才卖**，不自动开场次。理由：开售时间要提前告诉粉丝，自动开的场次没人知道。管理端显示「现在能卖多少」，提醒建场次。
6. **Redis 切主不做核对模式，用数据库兜底**（第 18 节）。11-30 先定的是「这次不处理，对账能发现」。#28 审查指出原来的对账只看 Redis 自己的式子，切主丢的东西查不出来；协调人要求照实写，并评估数据库兜底。现在的做法：
   - 落库时按库里的上限条件加一，Redis 丢了数据也不超卖；
   - 对账补偿以前先查库，丢了认领的改回去；
   - 消费者能分辨「Redis 丢了这条预留」，记下来、告诉粉丝；
   - 消费者碰到 Redis 出错放回队列，不进死信；
   - 结算时和库比。

   #28 复核又指出「只丢了确认」这一种发现不了：系统分不出这个人收到过 200。照实写进第 18 节，`/fcfs/me` 列出被补偿的单号，让粉丝自己看到。

   代价：每张订单多一条热点行的条件更新（在异步的消费者里，不影响抢购的响应时间），多两张表、一个状态。照搬登记的核对模式仍然不做：要一两天，简历第 1 条已经讲了切主。课程里照第 18 节的表讲：切主以后不会超卖；回了 200 的人可能没有订单，多数能发现、会告诉他、要人工处理，只丢了确认的那一种发现不了，只能让他在页面上看到。
7. **场次没有公告校验**。ai-rule 只管发售的公告；场次的时间和数量由管理员在后台填，不经过模型比对。
