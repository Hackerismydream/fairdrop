# 模块 payment：中签支付与递补

| 模块 id | 依赖（合并前必须在 main 上） | 迁移文件 | 分支 |
|---|---|---|---|
| payment | draw-core、draw-layering、draw-api | `db/migrations/0004-payment.sql` | `feat/payment` |

- 撑简历第四版第 3 条（中签支付与递补）。第四版把旧的 ids、payment-core、backfill 三个模块并成这一个，旧说明作废，不要照着做。
- 计划里定了的、这份照着写的：
  - **D9**：放弃中签和超时关单一样走递补，候补优先；递补截止或候补用完以后剩下的名额，才转先到先得（fcfs）；
  - **D12**：`fd_drop_sku.price_cents` 和配置快照里的价格由本模块加；
  - **D14**：draw 不分层，本模块调 draw 用 draw 包里的 public 方法；
  - **DROP-5**：发售不分玩法，`fd_drop` 不加玩法字段。先到先得只卖补货批次的名额和本模块释放出来的名额。
- 对照的版本：draw-core 是 PR #11 的 `a131628`；draw-layering（#18）、draw-api（#20）的说明都已合进 main（`db8bcc2`），代码还没做。三个模块的代码都合进 main 以后，以 main 上的代码为准，对不上的写进 PR「说明里的缺口」。
- 流程照 `docs/handoff/build/_process.md`；分层和模块之间怎么调用照 `docs/handoff/build/_architecture.md`。本模块是新模块，分四层，带 ArchUnit 测试。

## 先读

- `docs/requirements.md`：4.4、4.5、5.3，PAY-1 到 PAY-5，BACK-1 到 BACK-3，DROP-5，第 8 节待定 3、9。
- `docs/database.md`：第 1 节约定，2.3、2.4，4.3、4.4（这份说明改了 4.4 的做法，见第 7 节）。
- `docs/handoff/build/_architecture.md`：第二到第五节。
- 代码：
  - draw 包：`fd_draw_result` 怎么写（`DrawRunner.step`）、`DropConfigSnapshot`、`DrawConfiguration`、draw-api 加的 `MyDrawQuery`；
  - drop 包：`DropForm`、`DropSku`、`AdminDropService`、draw-layering 加的 `PublishingDrop`；
  - `registration/broker/BrokerConfirmPublisher.java`、`RegistrationBrokerConfig.java`：publisher confirm 和死信队列的现有写法。本模块照这个写法自己写一份，不 import registration 的类；
  - `src/test/java/com/fairdrop/support/TestStateReset`、`IntegrationTestBase`；
  - `tools/draw-verify/verify_draw.py`（第 15 节要改它认的快照版本）。

## 1. 要解决的问题

抽签公布以后，中签的人要在付款窗口里付款，过期不付的名额递补给候补。这里有几种会同时发生、互相打架的事：

1. 到期那一刻，支付回调和超时关单同时到；
2. 关单以后钱才到账；
3. 同一个名额的递补事件被投递两次；
4. 支付渠道把同一个回调发好几次；
5. 进程在关单和发递补事件之间挂掉。

要做到：

- 订单状态只用带当前状态和到期条件的 UPDATE 推进，谁先改成功算谁的；
- 回调验签，按渠道流水号去重；
- 关单和递补事件写在同一个本地事务里（Outbox），进程挂了也不会关了单却没递补；
- 递补按（名额, 轮次）唯一索引幂等；
- 关单以后到账、到期以后到账、一张订单付了两次，都自动退款；
- 递补截止或候补用完，名额释放给先到先得（D9）；
- 中签的人可以主动放弃，名额马上递补（D9，PAY-5）。

## 2. 和旧说明比改了什么

| 旧说明 | 现在 | 为什么 |
|---|---|---|
| ids、payment-core、backfill 三个模块 | 一个模块 | 第四版计划；三者的表和流程连在一起，分开做中间状态不能跑 |
| 订单 id 带分片基因，`IdGenerator`、`OrderNoCodec` | 主键自增；单号随机生成（第 7 节） | 不做分库分表（`database.md` 第 3 节） |
| 名额记在单独的 `fd_slot_assignment` | 名额记在订单上（第 7 节） | 原来的理由是订单表要分片，第四版不分片了 |
| 发订单靠 draw 公布后的通知 | 本模块自己扫「已公布、还没发订单」的发售（第 9 节） | draw 的通知在单线程的调度器里、带 30 秒租约，几千张订单放在里面会拖住别的发售，也可能超过租约 |
| 候补用完或过了递补截止，名额作废 | 名额释放给先到先得 | D9、BACK-3 |
| 没有「放弃中签」 | 有，和超时关单走同一条递补 | D9；ai-cs 的工具也要用 |
| 关单用延迟消息（requirements 4.5） | 扫描到期订单 | 待定 9，主人 11-30 定了用扫描；理由见第 6 节 |
| 递补截止放在 `fd_drop.backfill_deadline` | 发订单时算好，存在本模块的表里 | `fd_drop` 是 drop 的表；截止时间只有本模块用 |
| 审计 7 项里有两项是唯一索引本来就保证的 | 7 项都是跨行的检查，每一项都说明哪种 bug 会让它不为 0（第 21 节） | 唯一索引保证的事，审计永远是 0，证明不了什么 |

## 3. 不做

- 真实支付渠道、分账、发票、部分退款。只有模拟渠道 `MOCK`。
- 延迟消息、RabbitMQ 延迟插件。
- 已付款以后的退款（比如付了款又不想要了）。放弃中签只对待付款的订单。
- 提货和核销（pickup 模块）；已付款没来提的订单（待定 4，留给 pickup）。
- 先到先得怎么卖（fcfs 模块）。本模块只给出释放的名额和建订单的接口（第 17 节）。
- 「我的登记」加订单状态。用户在「我的订单」看订单，抽签结果页给「去付款」的链接。
- 清理 `fd_outbox` 里已发送的旧行。保留多久，等跑过一段时间再定。

## 4. 范围和前提

- **前提：** draw-core、draw-layering、draw-api 都合进了 main。
  - draw-layering：`PublishingDrop`、`DropStateService`；
  - draw-api：`MyDrawQuery`、「我的登记」的扩展点。本模块要在这两处加 `LOST`（第 17 节）。
- **本模块做：**
  - 价格：`fd_drop_sku.price_cents`，配置快照加价格（第 15 节）；
  - 抽签公布以后给中签的人发订单（第 9 节）；
  - 模拟渠道：建支付、收银台、回调、主动查询、退款（第 10、14 节）；
  - 到期关单、放弃中签（第 11 节）；
  - Outbox 和转发、递补（第 12 节）；
  - 递补截止、候补用完、名额释放给先到先得（第 13 节）；
  - 「我的订单」、管理端订单页和递补页的接口（第 16 节）；
  - 给 draw、fcfs、ai-cs 的接口（第 17 节）；
  - 到期边界演练和审计脚本（第 21 节）。
- **draw 里要加的**（draw 不分层，在 `com.fairdrop.draw` 包里加 public 方法，PR 里写明）：
  - 读抽签结果的查询 `DrawOutcomes`（第 5 节）；
  - 「候补是否已经没希望」的扩展点 `WaitlistLookup`（第 17 节）；
  - 快照加价格（第 15 节）。
- **drop 里要改的：** `fd_drop_sku.price_cents` 的读写、`DropForm`、`DropView`、`PublishingDrop.Sku` 加价格（第 15 节）。

## 5. 包结构和对外接口

```
com.fairdrop.payment
├── interfaces/
│   ├── OrderController            用户：我的订单、订单详情、建支付、放弃（16.1）
│   ├── PaymentCallbackController  模拟渠道的回调，@PublicApi，验签（16.2）
│   ├── MockCashierController      模拟收银台；只在 dev、test、bench profile 注册（16.3）
│   ├── AdminPaymentController     管理端订单页、递补页、重发 outbox（16.4）
│   ├── BenchPaymentController     只在 bench profile：批量建支付、安排回调（16.5）
│   ├── PaymentSchedules           @Scheduled：发订单、关单、转发、退款、主动查询（第 19 节的开关）
│   ├── BackfillListener           @RabbitListener，收递补事件
│   └── dto/
├── application/
│   ├── OrderIssuingService        发订单（第 9 节）
│   ├── PaymentService             建支付、处理回调（第 10 节）
│   ├── OrderClosingService        到期关单 closeOne、放弃 forfeit（第 11 节）
│   ├── OutboxRelayService         转发（12.2）
│   ├── BackfillService            递补和释放（12.3、第 13 节）
│   ├── RefundService              退款（14.1）
│   ├── PaymentQueryService        主动查询（14.2）
│   ├── OrderQueryService          我的订单、管理端
│   ├── PaymentWaitlistLookup      实现 draw 的扩展点 WaitlistLookup（17.1）
│   ├── FcfsOrders、PendingOrderSource   给 fcfs（17.2；后一个是本模块定义、fcfs 实现的扩展点）
│   ├── OrderLookup、ForfeitService      给 ai-cs（17.3；ForfeitService 也是用户接口用的那一个）
│   └── PaymentProperties          @ConfigurationProperties("fairdrop.payment")
├── domain/
│   ├── Order、OrderStatus、OrderSource、CloseReason、Slot
│   ├── Payment、PaymentStatus、Refund、RefundReason、RefundRule
│   ├── OrderIssue、BackfillCursor、SlotRelease、ReleaseReason
│   ├── OutboxEvent、BackfillEvent
│   ├── OrderNumbers               单号生成（第 7 节）
│   ├── 事件：OrderClosed、SlotReleased
│   ├── 仓储接口：OrderRepository、PaymentRepository、RefundRepository、OutboxRepository、BackfillRepository
│   └── 端口：PaymentChannel（支付渠道）、EventBroker（发消息、等确认）
└── infrastructure/
    ├── *Mapper、*RepositoryImpl   条件更新的 SQL 都在这里
    ├── MockPaymentChannel、MockCallbackSender、MockSignature
    ├── RabbitEventBroker          publisher confirm
    └── BackfillQueueConfig        队列、死信、bench 和 test 的队列名
```

类名可以改，分层和职责不能改。

**draw 里加的查询** `DrawOutcomes`（public，平铺的 draw 包）。都是只读、不加锁，只看 `round_no = 1`。一个人只占一个名额：draw 的 `won` 就是 `bucket_rank <= quota`，不看 `seats`。

```java
public interface DrawOutcomes {   // 类或接口都行，放 com.fairdrop.draw
    /** 抽签已公布（fd_draw.status = 'PUBLISHED'）的发售 id，当前外壳。 */
    List<Long> publishedDropIds();

    /** 发布时固定的配置快照（校验过哈希）。 */
    DropConfigSnapshot pinnedSnapshot(long dropId);

    /**
     * 快照里的每个款式一个桶，没人登记的款式也有（size = 0）。
     * 桶的键由 draw 定（现在是 "sku:<id>"，REG-6 只按款式分桶），本模块不自己拼。
     */
    List<Bucket> buckets(long dropId);

    /** won = true 的行，按 bucket_key、bucket_rank 排。 */
    List<Winner> winners(long dropId);

    /** 这个桶第 rank 名的用户；没有这一名时 empty。 */
    OptionalLong userAt(long dropId, String bucketKey, int rank);

    /** quota 取快照；size 是这个桶的结果行数，也就是最大的名次。 */
    record Bucket(String bucketKey, long skuId, int quota, int size) {}

    record Winner(String bucketKey, int bucketRank, long userId) {}
}
```

`buckets` 照 `DrawPublication` 里按款式数人数的写法：先按快照列出所有款式，再填结果行数。

**用别的模块：**

| 模块 | 用什么 | 说明 |
|---|---|---|
| draw | `DrawOutcomes`（上面）；扩展点 `WaitlistLookup`（17.1） | 本模块在 draw 里加 |
| drop | `DropQueryService` 查发售是否可见、外壳 | 已有 |
| auth | `UserContext`、`@PublicApi` | 全局 |

**依赖方向：** payment → draw、drop。draw 不 import payment：LOST 走 draw 定义、payment 实现的扩展点。fcfs、ai-cs 以后依赖 payment。

## 6. 用到的模式

| 模式 | 用在哪 | 为什么 | 不用会怎样 |
|---|---|---|---|
| 迁移规则表 | `OrderStatus` 写明哪个状态能到哪个、要什么条件（没到期、不是已付款）；仓储按它做条件更新 | 订单的状态没有各自的行为，只有「能不能去哪」。规则写在枚举里，单元测试不起 Spring | 一态一类的状态模式全是空壳；或者规则散在 Controller 和 SQL 里，改一处漏一处 |
| 适配器 | domain 定 `PaymentChannel`，infrastructure 的 `MockPaymentChannel` 实现 | 支付、查询、退款的流程不关心是哪家渠道；以后接真实渠道只加一个实现 | 回调处理、退款任务里直接写模拟渠道的 HTTP 细节，换渠道要改业务代码 |
| Outbox（本地消息表） | 关单、放弃时同一个事务写 `fd_outbox`；`OutboxRelayService` 转发到 RabbitMQ | 关单和「要递补」必须一起成功、一起失败。事务里不能等 broker 确认（`_architecture.md` 第四节） | 关单提交以后再发消息，进程在中间挂了，这个名额就再也不递补；或者在事务里发消息，broker 慢的时候事务一直锁着订单 |
| 仓储（依赖倒置） | domain 定仓储接口，infrastructure 实现 | 条件更新的 SQL 在 infrastructure，domain 只说「从哪个状态到哪个状态」 | application 里直接写 Mapper 和 SQL |
| 扩展点 | draw 定义 `WaitlistLookup`，本模块实现（17.1） | 「候补没希望了」要看本模块的递补进度，draw 不能反过来依赖 payment | draw import payment，成环 |
| 领域事件 | `OrderClosed`、`SlotReleased`（17.2） | fcfs 要在关单、释放时做自己的事，本模块不知道它做什么 | 本模块的关单代码里调 fcfs，依赖方向反了 |

**考虑过但不用的：**

- **延迟消息关单**（TTL 加死信，或延迟插件）。付款窗口每场不同（1–1440 分钟），classic 队列按消息设 TTL 会被队头挡住：队头那条 30 分钟的没到期，后面 1 分钟的也出不来。延迟插件不在现在的镜像里。要关的单数就是中签人数，每秒扫一次索引很便宜，扫描本身也是兜底对账。
- **状态模式**：见上面的表。
- **分布式事务、Saga**：只有一个库，本地事务够用。
- **单独的名额表 `fd_slot_assignment`**：见第 7 节。

## 7. 表（`db/migrations/0004-payment.sql`）

`schema.sql` 写最终形态，迁移文件照 `database.md` 第 1 节的写法能重复执行。新表按依赖顺序加进 `src/test/resources/db/test-drop-tables.sql`。

**名额记在订单上，不另建 `fd_slot_assignment`。** 原来分开的理由是订单表以后按 `user_id` 分片，「(名额, 轮次) 唯一」跨分片做不了，只好单独一张不分片的表。第四版不做分库分表，这条理由没了。记在订单上：

- 一次递补只插一行，名额和订单一一对应，不用保证两张表一起插；
- 唯一约束照样在库里守着：(发售, 桶, 名额, 轮次)、(发售, 桶, 名次)、(发售, 用户)；
- 审计的几项检查都查一张表。

代价是先到先得的订单这几列是 NULL，用 CHECK 让 `source` 和这几列一致。

### `fd_order` 订单

| 列 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `id` | `BIGINT` | PK 自增 | |
| `order_no` | `VARCHAR(32)` | NOT NULL | 对外的单号，`FD` 加 16 个随机的小写 base32 字符（`SecureRandom`），推不出顺序和数量。撞唯一键就换一个重试，最多 3 次 |
| `drop_id`、`user_id`、`sku_id` | `BIGINT` | NOT NULL | |
| `source` | `VARCHAR(16)` | NOT NULL | `DRAW`、`BACKFILL`、`FCFS` |
| `bucket_key` | `VARCHAR(64)` ascii | NULL | 名额所在的桶，`sku:<id>` |
| `slot_no` | `INT` | NULL | 名额号，1 到这个桶的名额数 |
| `slot_round` | `INT` | NULL | 第几轮：中签是 0，每递补一次加 1 |
| `bucket_rank` | `INT` | NULL | 这个人在抽签结果里的桶内名次 |
| `amount_cents` | `INT` | NOT NULL | 取发布时固定的快照里的价格（第 15 节） |
| `status` | `VARCHAR(16)` | NOT NULL | `PENDING_PAYMENT`、`PAID`、`CLOSED`。pickup 以后加 `FULFILLED` 等 |
| `expire_at` | `DATETIME(3)` | NOT NULL | 付款截止 = 建单时 MySQL 的 `NOW(3)` + 快照里的 `paymentWindowMinutes` |
| `paid_at` | `DATETIME(3)` | NULL | 入账时 MySQL 的 `NOW(3)` |
| `paid_payment_id` | `BIGINT` | NULL | 入账的是哪一笔支付；审计第 1、2 项用 |
| `closed_at` | `DATETIME(3)` | NULL | |
| `close_reason` | `VARCHAR(16)` | NULL | `TIMEOUT`、`FORFEIT` |
| `created_at`、`updated_at` | `DATETIME(3)` | NOT NULL | |

唯一键和索引：

- `uk_order_no (order_no)`；
- `uk_order_drop_user (drop_id, user_id)`：一个人在一场发售里最多一张订单，不管从哪来。超时被关单的人不会再拿到这场的名额（第 26 节第 6 条）；
- `uk_order_slot_round (drop_id, bucket_key, slot_no, slot_round)`：同一个名额的同一轮只有一张订单，递补幂等靠它。先到先得的四列都是 NULL，MySQL 唯一键允许多个 NULL，不冲突；
- `uk_order_rank (drop_id, bucket_key, bucket_rank)`：一个名次只用一次；
- `idx_order_status_expire (status, expire_at)`：关单扫描；
- `idx_order_user (user_id, created_at)`：我的订单。

CHECK：

- `chk_order_source`：`source IN ('DRAW','BACKFILL','FCFS')`；
- `chk_order_slot`：`source = 'FCFS'` 时 `bucket_key`、`slot_no`、`slot_round`、`bucket_rank` 都是 NULL；否则都不是 NULL，`slot_no > 0`、`bucket_rank > 0`，并且 `DRAW` 的 `slot_round = 0`、`BACKFILL` 的 `slot_round > 0`；
- `chk_order_status`：`status IN ('PENDING_PAYMENT','PAID','CLOSED')`；
- `chk_order_state_columns`：
  - `PENDING_PAYMENT`：`paid_at`、`paid_payment_id`、`closed_at`、`close_reason` 都是 NULL；
  - `PAID`：`paid_at` 不是 NULL，`closed_at`、`close_reason` 是 NULL；
  - `CLOSED`：`closed_at`、`close_reason` 不是 NULL，`paid_at`、`paid_payment_id` 是 NULL；
- `chk_order_paid_before_expire`：`paid_at IS NULL OR paid_at < expire_at`；
- `chk_order_close_reason`：`close_reason IS NULL OR close_reason IN ('TIMEOUT','FORFEIT')`；
- `chk_order_amount`：`amount_cents >= 0`。

金额为 0 的订单建单时直接是 `PAID`（第 26 节第 3 条）：`paid_at = NOW(3)`，`paid_payment_id` 是 NULL，`expire_at` 照样是 `NOW(3) + 付款窗口`。`paid_at` 和 `expire_at` 不能设成同一个值，`chk_order_paid_before_expire` 要求前者更早。发订单、递补、先到先得建单都照这条。

### `fd_payment` 支付

| 列 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `id` | `BIGINT` | PK 自增 | |
| `payment_no` | `VARCHAR(32)` | NOT NULL | 发给渠道的商户单号，`PY` 加 16 个随机字符 |
| `order_id` | `BIGINT` | NOT NULL | 一张订单可以有多次支付尝试 |
| `channel` | `VARCHAR(16)` | NOT NULL | 现在只有 `MOCK` |
| `channel_txn_id` | `VARCHAR(64)` | NULL | 渠道流水号，成功回调带回来 |
| `amount_cents` | `INT` | NOT NULL | 建支付时等于订单金额 |
| `status` | `VARCHAR(16)` | NOT NULL | `CREATED`、`SUCCEEDED` |
| `succeeded_at` | `DATETIME(3)` | NULL | 渠道说的到账时间 |
| `notified_at` | `DATETIME(3)` | NULL | 第一次收到成功回调时 MySQL 的 `NOW(3)`。审计按它判「到期前到还是到期后到」 |
| `next_query_at` | `DATETIME(3)` | NULL | 下次主动查询的时间（14.2）；NULL 是不再查 |
| `created_at`、`updated_at` | `DATETIME(3)` | NOT NULL | |

- 唯一键：`uk_payment_no (payment_no)`、`uk_payment_channel_txn (channel, channel_txn_id)`。回调按渠道流水号去重靠后一个。
- 索引：`idx_payment_order (order_id)`、`idx_payment_query (status, next_query_at)`（主动查询）。
- CHECK：`status IN ('CREATED','SUCCEEDED')`；`(status = 'SUCCEEDED') = (channel_txn_id IS NOT NULL AND notified_at IS NOT NULL)`；`channel IN ('MOCK')`。

### `fd_refund` 退款

| 列 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `id` | `BIGINT` | PK 自增 | |
| `refund_no` | `VARCHAR(32)` | NOT NULL | `RF` 加 16 个随机字符 |
| `payment_id` | `BIGINT` | NOT NULL | 一笔支付最多退一次 |
| `order_id` | `BIGINT` | NOT NULL | |
| `reason` | `VARCHAR(32)` | NOT NULL | `PAID_AFTER_CLOSE`、`PAID_AFTER_EXPIRE`、`DUPLICATE_PAYMENT` |
| `amount_cents` | `INT` | NOT NULL | 等于支付金额 |
| `status` | `VARCHAR(16)` | NOT NULL | `PENDING`、`SUCCEEDED` |
| `attempts` | `INT` | NOT NULL，默认 0 | |
| `next_attempt_at` | `DATETIME(3)` | NOT NULL | |
| `created_at`、`updated_at` | `DATETIME(3)` | NOT NULL | |
| `finished_at` | `DATETIME(3)` | NULL | |

唯一键 `uk_refund_no`、`uk_refund_payment (payment_id)`；索引 `idx_refund_pending (status, next_attempt_at)`。CHECK：`reason`、`status` 的取值；`(status = 'SUCCEEDED') = (finished_at IS NOT NULL)`。

### `fd_outbox` 本地消息表

| 列 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `id` | `BIGINT` | PK 自增 | |
| `event_type` | `VARCHAR(32)` | NOT NULL | 本模块只有 `BACKFILL`；以后的模块加自己的类型，不加 CHECK |
| `event_key` | `VARCHAR(128)` | NOT NULL | 业务键。`BACKFILL` 是 `<dropId>:<bucketKey>:<slotNo>:<nextRound>` |
| `payload` | `JSON` | NOT NULL | |
| `status` | `VARCHAR(16)` | NOT NULL | `NEW`、`SENT` |
| `attempts` | `INT` | NOT NULL，默认 0 | |
| `next_attempt_at` | `DATETIME(3)` | NOT NULL | |
| `created_at` | `DATETIME(3)` | NOT NULL | |
| `sent_at` | `DATETIME(3)` | NULL | |

唯一键 `uk_outbox_event (event_type, event_key)`：同一个名额的同一轮只记一条，关单逻辑重跑也只有一条。索引 `idx_outbox_pending (status, next_attempt_at)`。`fd_outbox` 归本模块，只有本模块写。

### `fd_order_issue` 发订单记录

每场发售一行，表示这场的中签订单已经发完。

| 列 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `drop_id` | `BIGINT` | PK | |
| `winner_count` | `INT` | NOT NULL | 发了多少张中签订单 |
| `backfill_deadline` | `DATETIME(3)` | NOT NULL | 递补截止 = 发订单时 MySQL 的 `NOW(3)` + `fairdrop.payment.backfill-window`（第 13 节） |
| `issued_at` | `DATETIME(3)` | NOT NULL | |

### `fd_backfill_cursor` 候补游标

| 列 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `id` | `BIGINT` | PK 自增 | |
| `drop_id` | `BIGINT` | NOT NULL | |
| `bucket_key` | `VARCHAR(64)` ascii | NOT NULL | |
| `quota` | `INT` | NOT NULL | 这个桶的名额，取快照 |
| `last_rank` | `INT` | NOT NULL | 这个桶最大的名次（结果行数） |
| `next_rank` | `INT` | NOT NULL | 下一个要递补的名次，初始 `quota + 1` |
| `exhausted_at` | `DATETIME(3)` | NULL | 不再递补的时间 |
| `exhausted_reason` | `VARCHAR(32)` | NULL | `WAITLIST_EXHAUSTED`、`DEADLINE_PASSED` |
| `updated_at` | `DATETIME(3)` | NOT NULL | |

唯一键 `uk_backfill_cursor (drop_id, bucket_key)`。CHECK：`quota > 0`；`last_rank >= 0`；`next_rank > quota`；`(exhausted_at IS NULL) = (exhausted_reason IS NULL)`。

### `fd_slot_release` 释放给先到先得的名额

| 列 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `id` | `BIGINT` | PK 自增 | |
| `drop_id` | `BIGINT` | NOT NULL | |
| `bucket_key` | `VARCHAR(64)` ascii | NOT NULL | |
| `slot_no` | `INT` | NOT NULL | |
| `last_round` | `INT` | NULL | 释放前最后一轮（那一轮的订单已关）；NULL 是这个名额从没发过订单（登记的人比名额少，第 9 节） |
| `reason` | `VARCHAR(32)` | NOT NULL | `WAITLIST_EXHAUSTED`、`DEADLINE_PASSED` |
| `released_at` | `DATETIME(3)` | NOT NULL | |

唯一键 `uk_slot_release (drop_id, bucket_key, slot_no)`：一个名额只释放一次。

### 对已有表的改动

- `fd_drop_sku` 加 `price_cents INT NOT NULL DEFAULT 0`，CHECK `price_cents >= 0`。表归 drop，列由本模块的迁移加，读写在 drop 的代码里（第 15 节；这是 `_architecture.md` 第三节「加列的模块写」的例外，主人 11-30 定了，第三节写了这一条）。
- `fd_drop` 不改。DROP-5 定了不加玩法字段；递补截止在 `fd_order_issue`。

## 8. 状态机

**订单**（`OrderStatus` 的迁移规则表）：

| 从 | 到 | 条件 | 谁触发 |
|---|---|---|---|
| （新建） | `PENDING_PAYMENT` | 金额大于 0 | 发订单、递补、先到先得 |
| （新建） | `PAID` | 金额为 0 | 同上 |
| `PENDING_PAYMENT` | `PAID` | `expire_at > NOW(3)` | 成功回调、主动查询 |
| `PENDING_PAYMENT` | `CLOSED`（`TIMEOUT`） | `expire_at <= NOW(3)` | 关单扫描 |
| `PENDING_PAYMENT` | `CLOSED`（`FORFEIT`） | 是本人的订单 | 放弃中签 |

`PAID`、`CLOSED` 在本模块里是终态。SQL 都是条件更新，影响 0 行就是别人先改了：

```sql
-- 入账
UPDATE fd_order SET status='PAID', paid_at=NOW(3), paid_payment_id=?
 WHERE id=? AND status='PENDING_PAYMENT' AND expire_at > NOW(3);
-- 到期关单
UPDATE fd_order SET status='CLOSED', closed_at=NOW(3), close_reason='TIMEOUT'
 WHERE id=? AND status='PENDING_PAYMENT' AND expire_at <= NOW(3);
-- 放弃
UPDATE fd_order SET status='CLOSED', closed_at=NOW(3), close_reason='FORFEIT'
 WHERE id=? AND user_id=? AND status='PENDING_PAYMENT';
```

到期那一刻入账和关单同时到：两条语句都要锁这一行，串行执行。先执行的那条看到的是 `PENDING_PAYMENT`，按自己的到期条件决定改不改；后执行的那条看到的已经不是 `PENDING_PAYMENT`，影响 0 行。所以一张订单只会有一个终态。

**到期规则（写死，写进 `docs/design.md`）：** 判到期一律用 MySQL 的 `NOW(3)` 和 `expire_at` 比，不用应用的时钟。到期前一刻付款、回调晚到的人会被退款，这是代价；模拟收银台在 `expire_at` 以后拒绝「支付成功」，减少这种情况。

**支付：** `CREATED` → `SUCCEEDED`，条件 `status = 'CREATED'`。

**退款：** `PENDING` → `SUCCEEDED`，条件 `status = 'PENDING'`。

**Outbox：** `NEW` → `SENT`，条件 `status = 'NEW'`。

**候补游标：** `exhausted_at` 从 NULL 写成时间，写了不再改；`next_rank` 只增不减。

## 9. 发订单

`OrderIssuingService`，每 2 秒（`issue-interval`）跑一次：

1. `ids = drawOutcomes.publishedDropIds()`，去掉 `fd_order_issue` 里已经有的。按现在的规模（每个外壳几十到几百场发售），这两条查询都很便宜。以后发售多了，再改成按公布时间只看最近的。
2. 每场发售开一个事务：
   1. 再查一次 `fd_order_issue`，有了就跳过；
   2. `snapshot = drawOutcomes.pinnedSnapshot(dropId)`：每个款式的名额、价格、`paymentWindowMinutes` 都取它，不读 `fd_drop_sku` 的现值；
   3. `buckets(dropId)`，每个桶插一行 `fd_backfill_cursor`：`quota` 取快照，`last_rank` 取结果行数（`size`），`next_rank = quota + 1`；
   4. **没有候补的桶**（`size <= quota`）：游标在这个事务里就标上 `exhausted_at`，原因 `WAITLIST_EXHAUSTED`。没有人可以递补，以后这个桶关单，名额直接释放（12.3 第 4 步）。不标的话，这场的递补永远不算结束，先到先得一直开不了（17.2）。
      - 其中登记的人比名额少的（`size < quota`）：名额号 `size + 1` 到 `quota` 没有人可给，在这个事务里直接释放给先到先得（第 13 节），`last_round` 是 NULL。没人登记的款式 `size = 0`，整个桶都释放。不这样做，这些名额既没有订单、也不会关单，永远进不了先到先得；
   5. `winners(dropId)`，每个中签的人插一张订单：
      - `source = 'DRAW'`，`slot_no = bucket_rank`，`slot_round = 0`；
      - `amount_cents` 取快照里这个款式的价格；
      - `expire_at = NOW(3) + INTERVAL <window> MINUTE`；金额大于 0 的是 `PENDING_PAYMENT`，金额为 0 的直接 `PAID`、`paid_at = NOW(3)`（第 7 节）；
      - `sku_id` 取这个桶的 `skuId`；
      - 批量插入，每批 500 行；
   6. 插 `fd_order_issue`，`backfill_deadline = NOW(3) + backfill-window`。
3. 两个实例同时发同一场：后提交的撞 `fd_order_issue` 的主键或订单的唯一键，整个事务回滚，记一条 info，下一轮看到已经发过，跳过。
4. 一场发失败（比如快照校验不过）：记 error，下一轮重试；不影响别的发售。

**为什么不挂在 draw 公布后的通知上。** draw 的 `DrawRunner.advance` 在提交公布以后调 `DropChangeNotifier.drawn`，再写 `notified_at`；整个过程在单线程的调度器上，带 30 秒租约。几千张订单放进通知里：

- 会拖住别的发售的冻结、出结果、公布；
- 超过 30 秒租约，另一次扫描会再进来；
- 通知抛异常就不写 `notified_at`、下一轮重试，这是 draw 没写进契约的副作用，draw-layering 也在改这个循环。

本模块自己扫、自己幂等，和 draw 的循环没有耦合。代价是公布以后最多晚 2 秒发订单。

**给 fcfs 的门槛：** 一场发售的递补结束（`FcfsOrders.backfillFinished`，17.2）之前，fcfs 不能开卖这场。这样发中签订单时，中签的人不会已经有这场的订单；递补时，候补的人也不会已经有先到先得的订单。`uk_order_drop_user` 不会在这两处撞。理由见 17.2。

## 10. 付款

### 10.1 建支付

`POST /api/orders/{orderNo}/payments`（本人）：

1. 一条语句插支付，带上订单的条件：
   ```sql
   INSERT INTO fd_payment (payment_no, order_id, channel, amount_cents, status, next_query_at, created_at, updated_at)
   SELECT ?, o.id, 'MOCK', o.amount_cents, 'CREATED', NOW(3) + INTERVAL 30 SECOND, NOW(3), NOW(3) FROM fd_order o
    WHERE o.order_no = ? AND o.user_id = ? AND o.status = 'PENDING_PAYMENT' AND o.expire_at > NOW(3)
   ```
   影响 0 行：订单不存在或不是本人的回 404 `ORDER_NOT_FOUND`，否则回 409 `ORDER_NOT_PAYABLE`。
2. 事务外调 `PaymentChannel.create(paymentNo, amountCents, expireAt)`。模拟渠道记下 `expireAt`。
3. 回 201：`paymentNo`、`amountCents`、`expireAt`、`cashierPath`（模拟收银台的前端路径）。

同一张订单可以建多次支付（用户关了页面重新付）。两笔都成功的，第二笔退款（10.3）。

### 10.2 模拟渠道

`MockPaymentChannel` 实现 `PaymentChannel`：

- 状态存在内存里（`ConcurrentHashMap`），只用于 dev、test、bench；重启就没了，重启后主动查询问不到的按「渠道不知道」处理，不改状态。
- 「支付成功」：`MockCashierController` 的 `POST /api/mock-channel/payments/{paymentNo}/succeed`（16.3）。
  - 给这笔支付生成一个渠道流水号 `MOCK` 加 20 个随机字符；同一笔支付重复调，用同一个流水号；
  - 过了 `expireAt` 拒绝，回 409 `MOCK_EXPIRED`；带 `force=true` 时照样成功（bench 造晚到的回调用）；
  - 按参数安排回调：`delayMs`（默认 0）、`repeat`（默认 1，同一个回调发几次）、`arriveAtMs`（MySQL 时间的 Unix 毫秒，bench 用；给了就按它，忽略 `delayMs`）。
- 回调由 `MockCallbackSender` 用 JDK `HttpClient` 发到本应用的 `POST /api/payments/callbacks/mock`，走真实的 HTTP 和验签。地址是 `fairdrop.payment.mock.callback-base-url`，没配时用 `http://127.0.0.1:<本应用端口>`（启动后从 `WebServerInitializedEvent` 取端口）。
- 回调体：`{"paymentNo": "…", "channelTxnId": "…", "amountCents": 59900, "paidAt": "2026-12-08T12:30:00.123+08:00"}`。
- 签名头 `X-Mock-Signature`：小写十六进制的 HMAC-SHA256（密钥，原始请求体字节）。密钥 `fairdrop.payment.mock.secret`：仓库的配置文件里不写（演示用的也不写）；没配时启动时用 `SecureRandom` 生成 32 字节，只放在内存里，不打日志。回调是本进程发给本进程的（发到本应用的端口），随机密钥就够用。`callback-base-url` 指向别的实例时，两边必须用环境变量 `FAIRDROP_PAYMENT_MOCK_SECRET` 配同一个密钥。
- `query(paymentNo)`：返回渠道知道的状态（`SUCCEEDED` 带流水号和到账时间，或者 `PENDING`、`UNKNOWN`）。
- `refund(refundNo, paymentNo, channelTxnId, amountCents)`：内存里记一笔，返回成功。可以配置前 N 次失败（测试退款重试用）。

### 10.3 处理成功回调

`PaymentCallbackController`（`@PublicApi`）：

1. 读原始请求体，用常数时间比较验签；不对回 401 `INVALID_SIGNATURE`，不改任何状态。
2. 解析；格式不对回 400 `INVALID_REQUEST`。
3. `PaymentService.onSucceeded(paymentNo, channelTxnId, amountCents, paidAt)`，一个事务：
   1. 支付：
      ```sql
      UPDATE fd_payment SET status='SUCCEEDED', channel_txn_id=?, succeeded_at=?, notified_at=NOW(3)
       WHERE payment_no=? AND status='CREATED' AND amount_cents=?
      ```
      影响 0 行时查这笔支付：
      - 没有这笔：回 404 `PAYMENT_NOT_FOUND`；
      - 金额对不上：回 400 `AMOUNT_MISMATCH`，记 error，不改状态（模拟渠道不会这样，真实渠道要人工处理）；
      - 已经 `SUCCEEDED`、流水号相同：重复回调，直接回 200；
      - 已经 `SUCCEEDED`、流水号不同：记 error，回 200，不入账也不退款，要人工处理（模拟渠道不会这样）。
   2. 订单：第 8 节的「入账」条件更新，`paid_payment_id` 是这笔支付。
   3. 影响 0 行，按订单现在的状态记一笔退款（`PENDING`，`next_attempt_at = NOW(3)`）：
      - `CLOSED`：`PAID_AFTER_CLOSE`；
      - `PAID`（被另一笔付过）：`DUPLICATE_PAYMENT`；
      - `PENDING_PAYMENT`（到期了还没被扫到）：`PAID_AFTER_EXPIRE`。订单留给关单扫描去关。

      判断用哪个原因是 domain 的 `RefundRule`，单元测试覆盖三种。
4. 回 200 `{"result": "SUCCESS"}`。渠道收到 200 才停止重发。

同一个回调来 10 次，只有第一次改了支付，后面都走「重复回调」。两个回调并发：两条支付的 UPDATE 都要锁这一行，后一条看到 `SUCCEEDED`，影响 0 行。

## 11. 到期关单和放弃中签

**到期关单**（待定 9：扫描，不用延迟消息，理由见第 6 节）。`OrderClosingService`：

- 每秒（`close-interval`，bench 可以调到 100 毫秒）取一批：
  ```sql
  SELECT id FROM fd_order WHERE status='PENDING_PAYMENT' AND expire_at <= NOW(3) ORDER BY expire_at LIMIT 500
  ```
  走 `idx_order_status_expire`。
- 每个 id 调 `closeOne(id)`，各自一个事务：
  1. 第 8 节的「到期关单」条件更新；
  2. 影响 1 行，并且订单有名额（`source` 不是 `FCFS`）：同一个事务写一条 `fd_outbox`，`BACKFILL`，`event_key = <dropId>:<bucketKey>:<slotNo>:<slotRound+1>`，payload 是 `BackfillEvent(dropId, bucketKey, slotNo, nextRound)`；
  3. 影响 1 行：发领域事件 `OrderClosed(orderId, dropId, userId, skuId, source, reason)`（17.2）；
  4. 影响 0 行：别人先改了（入账或放弃），什么都不做。
- `closeOne` 是 public 的，测试直接调，不等定时任务。
- 多个实例同时扫：都是条件更新，同一张订单只有一个关得成。

**放弃中签**（PAY-5，D9）。`ForfeitService.forfeit(userId, orderNo)`，一个事务：

1. 第 8 节的「放弃」条件更新；
2. 影响 1 行：和关单一样写 `fd_outbox` 的 `BACKFILL`、发 `OrderClosed`，原因是 `FORFEIT`；
3. 影响 0 行，查订单：
   - 不存在或不是本人的：404 `ORDER_NOT_FOUND`；
   - 已经 `CLOSED`：幂等，回 200 和当前订单（不管是放弃还是超时关的）；
   - `PAID`：409 `ORDER_ALREADY_PAID`。已付款的不能放弃（第 3 节）。

放弃以后还在路上的支付，到账时走「关单以后到账」的退款。放弃不看到期：到期了还没被扫到的订单，本人放弃也算放弃。

## 12. Outbox 和递补

### 12.1 消息和队列

- 交换机 `fairdrop.payment`（direct，持久化），路由键 `backfill`。
- 队列 `fairdrop.backfill`（持久化），死信交换机指向 `fairdrop.backfill.dlq`。
- bench 下队列名带 `.bench`，test 下带 `.test`，照 registration 的写法（`RegistrationBrokerConfig`）。test 队列加进 `TestStateReset` 的清空列表。
- 消息持久化，`message_id` 是 `fd_outbox.id`，正文是 payload 的 JSON。

### 12.2 转发

`OutboxRelayService`，每 200 毫秒（`relay-interval`）：

1. 取一批：`SELECT … FROM fd_outbox WHERE status='NEW' AND next_attempt_at <= NOW(3) ORDER BY id LIMIT 100`，不在事务里。
2. 逐条用 `EventBroker` 发，等 broker 确认（最多 5 秒）。等确认不在事务里（`_architecture.md` 第四节）。
3. 确认了：`UPDATE fd_outbox SET status='SENT', sent_at=NOW(3) WHERE id=? AND status='NEW'`。
4. 没确认、超时、连不上：`attempts + 1`，`next_attempt_at = NOW(3) + min(2^attempts 秒, 60 秒)`，记 warn。
5. 发了、确认了、没来得及改 `SENT` 进程就挂了：下次再发一遍。多个实例同时转发也可能发两遍。所以消费端必须幂等（12.3）。

### 12.3 递补

`BackfillListener` 收到消息，调 `BackfillService.handle(event)`，一个事务：

1. `SELECT … FROM fd_backfill_cursor WHERE drop_id=? AND bucket_key=? FOR UPDATE`，锁住这个桶的游标。同一个桶的递补在这里串行。
2. 判断是不是处理过：
   - 这个名额已经有 `slot_round = nextRound` 的订单，或者已经在 `fd_slot_release` 里：处理过了，提交，ack；
   - 上一轮（`nextRound − 1`）的订单不是 `CLOSED`：不该出现，抛异常，消息进死信，记 error。这是审计第 4 项要防的 bug。
3. 过了递补截止（`NOW(3) >= fd_order_issue.backfill_deadline`）：释放这个名额（第 13 节），原因 `DEADLINE_PASSED`；游标没标的，标上 `exhausted_at`。提交。
4. 游标已经标了 `exhausted_at`：释放，原因照游标上的。提交。
5. 取下一位，循环：
   1. `rank = next_rank`。`rank > last_rank`：候补用完了。释放，原因 `WAITLIST_EXHAUSTED`，标游标。提交，结束。
   2. `next_rank = rank + 1`（写回游标）。
   3. `userId = drawOutcomes.userAt(dropId, bucketKey, rank)`。
   4. 这个人在这场已经有订单（`uk_order_drop_user` 会撞）：跳过，回到 5.1。有了 fcfs 的门槛（17.2），候补的人不会已经有先到先得的订单；一人一场只有一条登记，也不会在别的桶中签。所以正常走不到，留着是防御。万一走到了，跳过他是对的：一个人一场最多一张订单（第 26 节第 6 条）。
   5. 插订单：`source = 'BACKFILL'`，`slot_round = nextRound`，`bucket_rank = rank`，金额、付款窗口照快照，`expire_at = NOW(3) + window`；金额为 0 的直接 `PAID`（第 7 节）。提交，结束。
6. 万一插订单撞了 `uk_order_slot_round`（两个消息同时过了第 2 步，不会发生，因为游标锁着）：回滚，ack。

- 递补的订单一样受到期规则约束，过期关单以后再递补下一轮。
- 消费者抛出的异常：
  - 死锁、锁等待超时这类暂时的错误（Spring 的 `TransientDataAccessException`，含 `CannotAcquireLockException`）：`BackfillListener` 里重试 `BackfillService.handle`，最多 3 次，每次是新事务，间隔 200、400、800 毫秒。不加新依赖，写个循环就行；
  - 重试完还失败的，或者别的异常：拒绝且不重新入队（容器设 `defaultRequeueRejected=false`），进死信队列，记 error。
  - 死信不自动重放；管理端可以按 outbox id 重发（16.4）。死信里有消息，审计第 7 项就不是 0，演练的结束条件也满足不了，所以管理端递补页要显示死信队列的条数。
- 递补不读 `fd_drop_sku` 的现值，也不读 `fd_draw_result` 的表：用 draw 给的 `DrawOutcomes`。

## 13. 递补截止、候补用完、释放给先到先得

- **递补截止**（待定 3）：发订单时定，`backfill_deadline = NOW(3) + fairdrop.payment.backfill-window`，默认 72 小时，存在 `fd_order_issue`。只在「要不要建下一轮订单」时看它；截止前建的递补订单照常有完整的付款窗口，过期关单以后再看截止。截止时间在「我的订单」和管理端递补页显示。为什么从发订单算、不从 `draw_at` 算，见第 26 节第 2 条。
- **释放**：发订单时释放没人可给的名额（第 9 节），其余的在 12.3 的同一个事务里：
  1. 插 `fd_slot_release`（`last_round = nextRound − 1`）；
  2. 发领域事件 `SlotReleased(dropId, bucketKey, slotNo, reason)`。
- 一个名额释放以后，这个名额不再有本模块的订单。fcfs 把它当成可以卖的数量（17.2）。
- **哪些名额永远不会释放：** 已付款的。递补截止的时候还在待付款的，等它到期关单以后再释放；被付了就不释放。
- **LOST**：名次 `>= next_rank` 的候补，在下面两种情况下永远轮不到了，算 `LOST`（17.1）：
  - 过了递补截止（`NOW(3) >= backfill_deadline`）。不等游标被标上：截止以后可能一张单都不再关，游标就一直不标，这些人也确实没机会了；
  - 游标标了 `exhausted_at`。标的是 `WAITLIST_EXHAUSTED` 时 `next_rank = last_rank + 1`，没有人满足名次条件，所以实际上 LOST 都来自递补截止。
- 截止以前，就算这个款式的名额都已经付了款，名次 `>= next_rank` 的候补也照样显示候补，截止一到才变成 LOST。要提前判断「名额都付完了」得数这个桶的订单，`lost` 那条 SQL 会重很多，这次不做。
- 名次小于 `next_rank` 的候补，要么拿到过递补订单，要么因为已经有这场的订单被跳过，都不算 LOST。`/draw/me` 对他们照样是 `WAITLIST`（抽签结果没变）；前端用 `GET /api/orders/me?dropId=` 查他在这场的订单，有就显示订单状态（第 23 节）。

## 14. 退款和主动查询

### 14.1 退款

`RefundService`，每秒：

1. 取 `status='PENDING' AND next_attempt_at <= NOW(3)` 的一批，不在事务里。
2. 逐条调 `PaymentChannel.refund`，不在事务里。
3. 成功：`UPDATE fd_refund SET status='SUCCEEDED', finished_at=NOW(3) WHERE id=? AND status='PENDING'`。
4. 失败：`attempts + 1`，`next_attempt_at = NOW(3) + min(2^attempts 秒, 300 秒)`，记 warn。不设上限，一直重试；`attempts` 超过 10 记 error，管理端订单页能看到。

渠道的退款接口要按 `refundNo` 幂等：同一个退款号重复调，只退一次。模拟渠道按这个做。

### 14.2 主动查询

回调丢了的兜底。`PaymentQueryService`，每 10 秒：

- 建支付时 `next_query_at = NOW(3) + 30 秒`（10.1）。
- 取 `status='CREATED' AND next_query_at <= NOW(3)` 的支付，按 `next_query_at` 排，每次最多 200 条，不在事务里。
- 逐条问渠道。渠道说成功的，走 10.3 第 3 步的同一段代码（`onSucceeded`），金额、流水号、到账时间都用渠道返回的。订单早就关了也照样走，结果是退款。
- 渠道说没付、不知道的：`next_query_at = NOW(3) + 60 秒`。建支付已经超过 24 小时的，`next_query_at` 置 NULL，不再查（真实渠道的支付单一般 24 小时内失效）；管理端订单页能看到这些支付还是 `CREATED`。
- 按 `next_query_at` 轮转，没付的支付再多，新建的也不会一直排不上。

## 15. 价格和配置快照

D12：价格由本模块加，ai-rule 在快照里有价格时就比。

**列的归属。** `fd_drop_sku.price_cents` 由本模块的迁移加；读写在 drop 的代码里：草稿的款式是 drop 的表单整组替换的（DROP-4），价格是款式的一部分，放在别处就要两个模块一起写一行。这是 `_architecture.md` 第三节「加列的模块写」的例外，主人 11-30 定了（第 26 节第 5 条），第三节写了这一条。

**drop 要改的：**

- `DropSku` 加 `priceCents`；`DropForm` 的款式加可选的 `priceCents`（不传是 0，第 07 章的请求照样能用），校验 `0 ≤ priceCents ≤ 10_000_000`；`DropView` 的款式加 `priceCents`。
- `PublishingDrop.Sku` 加 `int priceCents`，`PublishingDrop.of` 从 `DropSku` 取。`_architecture.md` 第七节的 record 跟着改。
- 发布以后款式不能改，价格也就不能改（现状：只有草稿能改款式）。

**快照（draw 要改的）：**

- `DropConfigSnapshot.Sku` 加 `Integer priceCents`，序列化时 null 不出现（`@JsonInclude(NON_NULL)`）。
- 新固定的快照：`schemaVersion = 2`，每个款式都有 `priceCents`。
- 已经固定的 v1 快照照样能读：`parse` 认 1 和 2；v1 的 `priceCents` 是 null，`canonicalJson()` 序列化出来和原文一个字节都不差（`Stored.snapshot()` 要求这一点）。
- 金样：
  - draw-layering 守着的 v1 金样（`43e7dae…`）改成「解析这段 v1 原文，再序列化，字节和哈希都不变」；
  - 新加一份 v2 金样：同一份输入加上价格，`PublishingDrop.of` 再 `DropConfigSnapshot.of`，记下 JSON 原文和哈希。
- bench 提前截止的重建（`load` 的第 ② 种）按当前的款式重新算，所以重建出来是 v2。配置哈希本来就会变，不影响什么。
- `verify_draw.py`：`schemaVersion` 认 1 和 2；`test_verify.py` 加一个 v2 的用例。
- draw-api 的 `DrawConfig` 类型：`skus` 的每一项加可选的 `priceCents`。draw-web 照这个显示价格（没有就不显示）。
- ai-rule：快照里有 `priceCents` 就比，没有就是 `NOT_CONFIGURED`（`ai-rule.md` 第 4 节已经这么写）。谁后合，谁把比对接上。

**订单金额和付款窗口都取发布时固定的快照**，不读 `fd_drop_sku`、`fd_drop` 的现值。v1 快照（本模块合并前发布的发售）没有价格，按 0 处理：订单直接 `PAID`。

## 16. 接口

通用约定照 `build/draw-api.md` 第 6 节：Problem Details 带 `code`，`non_null`，时间不带时区的按 Asia/Shanghai 理解。本模块的时间都带时区到毫秒（`2026-12-08T12:30:00.123+08:00`），因为倒计时要精确到秒以下。

### 16.1 用户（要登录）

| 方法和路径 | 请求 | 成功 | 错误 |
|---|---|---|---|
| `GET /api/orders/me?dropId=&page=&size=` | — | 200 `MyOrdersView`：`page` 按 `created_at` 倒序，每页最多 50；`pending` 是还在生成的先到先得订单（17.2），不分页。`dropId` 可选，两部分都只看这一场（抽签结果页用） | — |
| `GET /api/orders/{orderNo}` | — | 200 `OrderView` | 404 `ORDER_NOT_FOUND`（不存在、不是本人的） |
| `POST /api/orders/{orderNo}/payments` | — | 201 `PaymentView` | 404 `ORDER_NOT_FOUND`；409 `ORDER_NOT_PAYABLE` |
| `POST /api/orders/{orderNo}/forfeit` | — | 200 `OrderView` | 404 `ORDER_NOT_FOUND`；409 `ORDER_ALREADY_PAID` |

```ts
type OrderStatus = 'PENDING_PAYMENT' | 'PAID' | 'CLOSED';
type OrderSource = 'DRAW' | 'BACKFILL' | 'FCFS';

interface OrderView {
  orderNo: string;
  dropId: number;
  dropTitle: string;
  skuId: number;
  skuName: string;
  source: OrderSource;
  /** 名额订单才有：第几轮（0 是中签） */
  slotRound?: number;
  amountCents: number;
  status: OrderStatus;
  expireAt: string;
  paidAt?: string;
  closedAt?: string;
  closeReason?: 'TIMEOUT' | 'FORFEIT';
  /** 这场的递补截止，名额订单才有 */
  backfillDeadline?: string;
  /** 服务端现在的时间（MySQL NOW(3)），倒计时用它校准 */
  serverTime: string;
}

interface MyOrdersView {
  /** 已经抢到、订单还在生成的先到先得订单；没有时是空数组 */
  pending: PendingOrderView[];
  page: Page<OrderView>;
}

interface PendingOrderView {
  orderNo: string;
  dropId: number;
  dropTitle: string;
  skuId: number;
  skuName: string;
  status: 'CREATING';
  /** 抢到的时间（Redis 时钟） */
  acceptedAt: string;
}

interface PaymentView {
  paymentNo: string;
  amountCents: number;
  expireAt: string;
  /** 模拟收银台的前端路径，比如 /mock-cashier/PY… */
  cashierPath: string;
}
```

`skuName` 取快照里的款式名。

### 16.2 回调（公开，验签）

`POST /api/payments/callbacks/mock`，见 10.3。错误：401 `INVALID_SIGNATURE`、400 `INVALID_REQUEST`、400 `AMOUNT_MISMATCH`、404 `PAYMENT_NOT_FOUND`。

### 16.3 模拟收银台（只在 dev、test、bench）

| 方法和路径 | 参数 | 成功 | 错误 |
|---|---|---|---|
| `POST /api/mock-channel/payments/{paymentNo}/succeed` | `delayMs`、`repeat`（1–10）、`arriveAtMs`、`force` | 202 `{"channelTxnId": "…"}` | 404 `PAYMENT_NOT_FOUND`（渠道不知道这笔）；409 `MOCK_EXPIRED` |

要登录，只能操作本人订单的支付；bench profile 下管理员可以操作任何一笔（16.5 用）。前端的模拟收银台页面标明「模拟渠道，不会真的扣钱」。

### 16.4 管理端（ADMIN）

| 方法和路径 | 成功 |
|---|---|
| `GET /api/admin/drops/{id}/orders?status=&page=&size=` | 200 `{counts: Record<OrderStatus, number>, refunds: {pending, succeeded, stuck}, page: Page<AdminOrderView>}`；`stuck` 是 `attempts > 10` 的退款数 |
| `GET /api/admin/drops/{id}/backfill` | 200 `{issuedAt, backfillDeadline, deadLetters, buckets: BucketBackfill[]}`；`deadLetters` 是递补死信队列里的消息数，整个队列的，不分发售 |
| `POST /api/admin/outbox/{id}/replay` | 204。把这一行的消息再发一次（不改状态），bench 和运维用 |

```ts
interface AdminOrderView extends OrderView {
  userId: number;
  bucketRank?: number;
  slotNo?: number;
  /** 这张订单的支付和退款，按时间排 */
  payments: { paymentNo: string; status: 'CREATED' | 'SUCCEEDED'; notifiedAt?: string }[];
  refunds: { refundNo: string; reason: string; status: 'PENDING' | 'SUCCEEDED'; attempts: number }[];
}

interface BucketBackfill {
  bucketKey: string;
  skuName: string;
  quota: number;
  lastRank: number;
  nextRank: number;
  exhaustedAt?: string;
  exhaustedReason?: 'WAITLIST_EXHAUSTED' | 'DEADLINE_PASSED';
  /** 已释放给先到先得的名额数 */
  released: number;
  /** 每个名额现在是第几轮、什么状态 */
  slots: { slotNo: number; round: number; status: OrderStatus | 'RELEASED' }[];
}
```

发售不存在或不是当前外壳：404 `DROP_NOT_FOUND`。还没发订单的：`/orders` 回空的计数和空页，`/backfill` 回 404 `ORDERS_NOT_ISSUED`。

### 16.5 bench（只在 bench profile，ADMIN）

给第 21 节的演练用：

| 方法和路径 | 做什么 |
|---|---|
| `POST /api/admin/bench/payments?dropId=` | 给这场每张 `PENDING_PAYMENT` 的订单建一笔支付（服务端直接建，不走用户 token），返回 `[{orderNo, paymentNo, expireAtMs}]`，`expireAtMs` 是 MySQL 时间的 Unix 毫秒 |
| `GET /api/admin/bench/clock` | 返回 MySQL 的 `NOW(3)`（Unix 毫秒），脚本按它安排一切 |

bench 造发售的接口（`BenchController.create`）加可选参数：款式名额、价格、`paymentWindowMinutes`（现在写死 30 分钟）。

## 17. 给别的模块的接口

### 17.1 draw：`LOST`

draw 定义扩展点，本模块实现：

```java
package com.fairdrop.draw;

/** 候补是不是已经永远轮不到了。draw 定义、payment 实现：payment 依赖 draw，反过来会成环。 */
public interface WaitlistLookup {
    /** 一条 SQL 查完。返回其中已经 LOST 的那些。 */
    Set<WaitlistKey> lost(Collection<WaitlistKey> keys);

    record WaitlistKey(long dropId, String bucketKey, int bucketRank) {}
}
```

- draw-api 的 `MyDrawQuery`：结果已公布、本人是候补的，调一次 `lost`；在返回里的，`outcome` 从 `WAITLIST` 改成 `LOST`，`bucketRank` 照给，不给 `waitlistPosition`。
- 「我的登记」（draw 实现 registration 的扩展点）：这一页里有候补的，用这一页的候补一起调一次 `lost`。这一页有候补时多一条 SQL：draw-api 第 9.3 节和第 17 节「SQL 4 条」的断言改成「没有候补时 4 条，有候补时 5 条」。两边序列化后相等的断言不变。
- 没有实现（registration、draw 自己的单元测试）：都不是 LOST，不多发 SQL。
- 本模块的实现 `PaymentWaitlistLookup`：一条 SQL，游标 JOIN `fd_order_issue`，`bucketRank >= next_rank` 并且（`exhausted_at` 不是 NULL，或者 `NOW(3) >= backfill_deadline`）的算 LOST（第 13 节）。还没发订单的发售没有游标，都不是 LOST。

### 17.2 fcfs

fcfs 的说明（`build/fcfs.md`）照这些写。都在 application 里，fcfs 不碰本模块的表。

**开卖的门槛。** 一场发售还可能产生新的中签订单或递补订单时，fcfs 不能开卖这场。否则会有这样的顺序：粉丝在 Redis 里抢到了，订单还没落库；递补读库，看他没有订单，给他发了递补订单；他的先到先得订单落库时撞上 `uk_order_drop_user`，他被告诉抢到了，却没有这张订单。门槛按整场算，不按款式：一人一场一张订单是整场的约束。代价是补货也要等递补结束才能开卖，最长等一个递补窗口（72 小时）；这也合 D9 的「候补优先」。

```java
public interface FcfsOrders {   // com.fairdrop.payment.application
    /** 发过订单，并且过了递补截止，或者每个桶的游标都标了。之后本模块不会再给这场建中签、递补订单。 */
    boolean backfillFinished(long dropId);

    /** 每个款式已经释放给先到先得的名额数（第 13 节）。键是 skuId，桶的键由本模块换算。 */
    Map<Long, Integer> releasedBySku(long dropId);

    /** 每个款式活着的（待付款、已付款）先到先得订单数，键是 skuId。 */
    Map<Long, Integer> liveFcfsOrdersBySku(long dropId);

    /** 这场有订单的所有用户，不论来源、不论状态。fcfs 开卖前把他们写进一人一单的去重位。 */
    List<Long> usersWithOrders(long dropId);

    /** 新单号，格式同第 7 节。fcfs 在 Redis 里预留时就要给出单号。 */
    String newOrderNo();

    /**
     * 建一张先到先得的订单。金额、付款窗口照快照，expire_at 从落库时的 NOW(3) 算；金额为 0 的直接 PAID（第 7 节）。
     * 必须在调用方的事务里（Propagation.MANDATORY）：fcfs 在同一个事务里记它自己的一行。
     */
    CreateResult create(String orderNo, long dropId, long userId, long skuId);

    /** 本人在这场的订单。OrderSummary 是 application 的查询结果，见下。 */
    Optional<OrderSummary> orderOf(long userId, long dropId);

    sealed interface CreateResult {
        record Created(long orderId) implements CreateResult {}
        /** 同一个单号已经落过库：消息重复投递。 */
        record AlreadyCreated(long orderId) implements CreateResult {}
        /** 这个人在这场已经有另一张订单。fcfs 的门槛和去重位会挡住，正常走不到。 */
        record UserHasOtherOrder(String existingOrderNo) implements CreateResult {}
    }
}
```

- **放哪一层**：`OrderSummary`、`PendingOrder` 是 application 的查询结果（record），给 fcfs、ai-cs 和本模块的接口层共用；16.1 的 `OrderView`、`PendingOrderView` 是 interfaces 的响应 DTO，由接口层从它们转出来，发售名、款式名也在这一步补上。application 不放响应 DTO（#25 审查的结论）。
- `create` 先按 (drop_id, user_id) 查：有订单，单号相同是 `AlreadyCreated`，不同是 `UserHasOtherOrder`；没有就插。两个消费者同时处理同一条消息、插入撞了唯一键，就再查一次，按上面判。重复键的异常在方法里接住，不让它穿过事务代理，免得把调用方的事务标成只能回滚。
- 领域事件 `OrderClosed`：先到先得的订单关单时，fcfs 要把库存还回去，用 `BEFORE_COMMIT` 在关单的事务里记它自己的一行。
- 领域事件 `SlotReleased`：在释放的事务里发。fcfs 不靠它（开卖时按 `releasedBySku` 算），留给以后要即时提醒的功能。
- 扩展点 `PendingOrderSource`：本模块定义，fcfs 实现。`List<PendingOrder> pending(long userId)`（`PendingOrder` 是 application 的 record：单号、发售 id、款式 id、受理时间）返回 Redis 里已经预留、还没落库的先到先得订单。`GET /api/orders/me` 带上它（16.1），这就是 FCFS-4 的「订单生成中」。没有实现时返回空。
- 审计第 5 项（第 21 节）只管名额订单和释放的名额；先到先得卖掉的，fcfs 自己对账。

### 17.3 ai-cs

ai-cs 的工具只能操作本人的订单（D11），本模块给：

- `OrderLookup.myOrders(userId)`、`OrderLookup.myOrder(userId, orderNo)`：返回 `OrderSummary`，字段和 16.1 的 `OrderView` 一样；
- `ForfeitService.forfeit(userId, orderNo)`：和 16.1 的放弃是同一个方法，按状态幂等：重复调，订单已经是 `CLOSED` 就回当前订单。简历第 7 条说的「写操作带幂等键」在 ai-cs 那一层记（同一个键只调一次），本方法不收幂等键；
- 查候补位次用 draw-api 的 `MyDrawQuery`，不在本模块。

没中签的人自动在候补里，没有「申请进候补」这个动作。简历第 7 条和 CS-2 原来的「进候补」改成了「查候补位次」（第 26 节第 4 条）。

## 18. 失败路径

| 情况 | 结果 |
|---|---|
| 回调和关单同时到 | 条件更新只有一个成功；回调那边影响 0 行就记退款（10.3） |
| 同一个回调来多次 | 支付的条件更新只有第一次成功，后面按流水号认出是重复，回 200 |
| 一张订单两笔支付都成功 | 第二笔 `DUPLICATE_PAYMENT` 退款 |
| 关单以后、到期以后到账 | `PAID_AFTER_CLOSE`、`PAID_AFTER_EXPIRE` 退款 |
| 验签失败 | 401，不改状态 |
| 回调丢了 | 主动查询补上（14.2） |
| 退款失败 | 退避重试，不设上限，超过 10 次管理端可见 |
| 关单提交以后、转发以前进程挂了 | outbox 行还是 `NEW`，重启后转发 |
| 转发确认以后、改 `SENT` 以前挂了 | 再发一遍，消费端按第 12.3 节第 2 步认出处理过 |
| broker 连不上 | outbox 堆在 `NEW`，退避重试；关单照常进行，不受影响 |
| 递补消费者抛异常 | 进死信，记 error；管理端按 outbox id 重发 |
| 两个实例同时发同一场的订单 | 后提交的撞唯一键，回滚 |
| 候补的下一位已经有这场的订单 | 跳过，看下一位 |
| 登记的人比名额少、某个款式没人登记 | 发订单时把没人可给的名额直接释放给先到先得 |
| MySQL 挂了 | 接口 500；定时任务记 error，恢复后继续。所有状态都在 MySQL，没有要补的内存状态（模拟渠道除外） |

## 19. 配置

`fairdrop.payment`（`PaymentProperties`，放 application）：

| 键 | 默认 | 说明 |
|---|---|---|
| `schedules.enabled` | true；test 是 false | 发订单、关单、转发、退款、主动查询五个定时任务的总开关。测试直接调 `issueOnce`、`closeOne`、`relayOnce` 这类方法，不靠定时任务 |
| `schedules.pool-size` | 5 | 本模块自己的调度线程数，见表下 |
| `issue-interval` | 2s | |
| `close-interval` | 1s | bench 用环境变量调到 100ms |
| `close-batch` | 500 | |
| `relay-interval` | 200ms | |
| `refund-interval` | 1s | |
| `query-interval` | 10s | |
| `backfill-window` | 72h | 递补截止 = 发订单时间 + 这个；bench 用环境变量 `FAIRDROP_PAYMENT_BACKFILL_WINDOW` 调到 3 分钟 |
| `mock.secret` | 空：启动时随机生成（10.2） | 回调签名密钥；不写进任何 yml，要配只用环境变量 `FAIRDROP_PAYMENT_MOCK_SECRET` |
| `mock.callback-base-url` | 空（用本应用端口） | |
| `rabbit.queue` | `fairdrop.backfill`；bench 加 `.bench`，test 加 `.test` | |
| `listener.enabled` | true；test 是 true | 递补消费者。test 也开，集成测试要走真实的队列；用 `TestStateReset` 清队列 |

**本模块的定时任务用自己的调度线程池。** Spring 默认的调度器只有一个线程，draw 的 `DrawSchedule` 也在上面。五个任务挤在这一个线程上，转发等 broker 确认（一条最多 5 秒）会拖住关单，也会拖住抽签。所以本模块建一个 `ThreadPoolTaskScheduler`（bean 名 `paymentScheduler`，线程名前缀 `payment-`），五个任务都写 `@Scheduled(scheduler = "paymentScheduler")`（Spring Boot 3.5 支持）。不改全局的 `spring.task.scheduling`。

## 20. 测试

测试不访问外网。集成测试照 `IntegrationTestBase` 的约定：要换配置的测试类自己加 `@DirtiesContext`。

**单元测试（不起 Spring）：**

- `OrderStatus` 的迁移规则：表里每一行能走，表外的都不能。
- `RefundRule`：三种退款原因。
- `OrderNumbers`：格式、长度、字符集。
- `MockSignature`：签名和常数时间比较。
- `DropConfigSnapshot`：v1 金样解析再序列化字节不变；v2 金样；v1、v2 都能 `parse`。

**集成测试：**

1. **回调和关单竞态**，不依赖定时任务：
   - `expire_at = NOW(3) − 1ms` 的订单，`CountDownLatch` 让 `closeOne(id)` 和 `onSucceeded` 同时开始，重复 200 次。每次订单只有一个终态，回调那笔一定退款，`paid_at` 都早于 `expire_at`；
   - `expire_at = NOW(3) + 50ms` 再做 200 次：到期前到的入账，关单影响 0 行。
2. 同一个回调 10 次只入账一次；两笔支付都成功，第二笔退款；关单以后回调退款；到期没关的订单回调，`PAID_AFTER_EXPIRE` 退款，之后被关单。
3. 验签失败 401，不改任何状态；金额不对 400。
4. 过了 `expire_at` 建支付 409；不是本人的订单 404。
5. 金额 0 的订单直接 `PAID`。
6. 发订单：
   - 调两次只发一次；两个线程同时发同一场，只有一个成功；
   - 订单的金额、付款窗口取快照：发布以后（测试里）直接改 `fd_drop_sku.price_cents`，订单金额不变；
   - 游标的 `quota`、`last_rank`、`next_rank` 对；
   - 名额 5、登记 3 人的款式：发 3 张订单，名额 4、5 直接释放（`last_round` 是 NULL），游标标上 `WAITLIST_EXHAUSTED`；没人登记的款式整个桶释放；名额 5、登记 5 人的款式：游标也标上，不释放名额。
7. 关单的事务里 outbox 行和订单状态一起提交、一起回滚（在写 outbox 之后抛异常，两者都不在）。
8. 转发：broker 确认以后、改 `SENT` 以前抛异常，下次再发，消费端只建一张订单。
9. 递补：
   - 同一个事件投递 3 次，只有一张订单；
   - 关两次单，递补的名次按顺序；
   - 候补的下一位已经有这场的订单，跳过他；
   - 候补用完：释放，原因 `WAITLIST_EXHAUSTED`，游标标上；
   - 过了递补截止：释放，原因 `DEADLINE_PASSED`；之后同一个桶的别的名额关单，也直接释放；
   - 上一轮订单不是 `CLOSED` 的事件：进死信，不建订单；
   - 两个消费者并发处理同一个桶的两个事件，名次不重复、按顺序。
10. 放弃：待付款的放弃以后马上递补；重复放弃回 200；已付款的 409；放弃以后到账的退款。
11. 退款：渠道前 2 次失败，第 3 次成功；`attempts`、`next_attempt_at` 对。
12. 主动查询：回调丢了（不发回调，只在模拟渠道里记成功），30 秒后（测试里把 `next_query_at` 改早，调 `queryOnce`）入账；超过 24 小时的支付 `next_query_at` 置 NULL，不再查。
13. LOST：
    - 过了递补截止、之后一张单都没关（游标没标）：名次 `>= next_rank` 的候补在 `/draw/me` 和「我的登记」里都是 `LOST`，两边序列化相等。测试里直接把 `fd_order_issue.backfill_deadline` 改到过去；
    - 截止以前：同样的人是 `WAITLIST`；
    - 候补用完（`WAITLIST_EXHAUSTED`）：没有人是 `LOST`，拿到过递补订单的照样是 `WAITLIST`；
    - 「我的登记」有候补的页 SQL 5 条，没有的 4 条。
14. 价格：草稿不带价格照样能建（第 07 章的请求）；带价格的发布以后快照是 v2，`verify_draw.py` 通过；本模块合并前发布的 v1 发售照样能抽签、复算。
15. 测试 profile 里五个定时任务都不跑（断言 bean 的开关），递补队列是 `.test` 的，`TestStateReset` 会清。另有一个打开定时任务的测试类（`@DirtiesContext`）：断言本模块的任务跑在 `payment-` 开头的线程上，不在 Spring 默认的调度线程上。
16. 架构测试 `PaymentArchitectureTest`：`_architecture.md` 第二节的两条（domain 不依赖别的层和不允许的框架；别的模块不 import `payment.infrastructure`）。
17. 给 fcfs 的接口（17.2）：
    - `backfillFinished`：没发订单是 false；有候补、没过截止是 false；过了截止，或者每个桶都没有候补（`size <= quota`）、或者候补都用完了，是 true；
    - `create` 的三种结果：新建；同一个单号再调一次是 `AlreadyCreated`；这个人已经有别的订单是 `UserHasOtherOrder`，调用方的事务照样能提交；不在事务里调直接抛异常；
    - `GET /api/orders/me` 有 `PendingOrderSource` 的实现时带上 `pending`，没有时是空数组。

## 21. 到期边界演练和审计

### 21.1 `bench/payment-race.sh`

只在 bench profile 上跑，用 `bench/lib.sh` 的 `bench_begin`、`bench_end`。

1. 取 MySQL 的时间（`GET /api/admin/bench/clock`），之后所有时间都按它算。
2. 造一场发售：一个款式，名额 2000，价格 599 元，付款窗口 1 分钟；`FAIRDROP_PAYMENT_BACKFILL_WINDOW=PT3M`。用 bench 已有的压测用户登记 3000 人，bench 提前截止，等 FixedBeacon 抽签公布、`fd_order_issue` 出现这一场。
3. `POST /api/admin/bench/payments` 给 2000 张订单各建一笔支付。
4. 每笔支付安排回调：`arriveAtMs` 在 `expireAtMs − 200` 到 `expireAtMs + 200` 之间均匀分布，`repeat=3`，`force=true`。
5. 关单扫描间隔 100 毫秒。递补消息：等 outbox 出现 `BACKFILL` 行以后，每行用 `POST /api/admin/outbox/{id}/replay` 再发 2 次（加上转发的那次，一共 3 次）。
6. 模拟渠道不给递补订单付款：它们到期关单，继续递补，直到候补用完或过了递补截止。
7. **结束条件**（写进脚本，10 分钟没满足判失败）：
   - `fd_outbox` 没有 `NEW`；
   - 没有 `PENDING_PAYMENT` 的名额订单；
   - 退款都是 `SUCCEEDED`；
   - 递补队列和死信队列都为空。
8. 跑 `bench/audit_payment.py`，输出 `audit.json`；`timeline.json` 记每笔回调的到达时间（`notified_at`）和订单的 `expire_at`。
9. 跑 3 次，结果在 `bench/results/<窗口>/payment/run-<n>/`。

### 21.2 `bench/audit_payment.py`

直接查库（审计脚本可以查任何表）。7 项，每项是违例的行数，都应该是 0。每项都写了哪种 bug 会让它不为 0：唯一索引和 CHECK 本来就保证的事，不放进来。

| # | 检查 | 哪种 bug 会让它不为 0 |
|---|---|---|
| 1 | **晚到的钱入了账**：订单是被一笔支付付的（`paid_payment_id`），而这笔支付的 `notified_at >= expire_at` | 入账的 UPDATE 漏了 `expire_at > NOW(3)`，或者用了应用的时钟 |
| 2 | **钱没着落**：`SUCCEEDED` 的支付，既不是哪张订单的 `paid_payment_id`，也没有退款记录 | 回调某个分支忘了记退款；主动查询走了另一段代码 |
| 3 | **退款没退完或退错**：退款不是 `SUCCEEDED`，或者退款金额不等于支付金额 | 退款任务漏了重试；金额取错 |
| 4 | **一个名额同时有两张活订单**：同一个（发售, 桶, 名额）有两张以上 `PENDING_PAYMENT` 或 `PAID` | 上一轮没关就递补了（比如对已付款的订单发了递补事件） |
| 5 | **名额超了**：每个桶，活的名额订单数 + 已释放的名额数 > 名额 | 发订单发了两遍；名额还有活订单就释放了 |
| 6 | **递补乱序**：每个桶的 `BACKFILL` 订单按 id 排，名次不是严格递增，或者有名次 `<= quota` 的 | 游标没锁，两个消费者交错 |
| 7 | **关了单却没递补**：`CLOSED` 的名额订单，这个名额既没有下一轮的订单，也不在 `fd_slot_release` 里 | 关单和 outbox 不在一个事务里；消费者丢了事件 |

**有效性**：按 MySQL 时间统计，第一次成功回调在到期前到的（`notified_at < expire_at`）和到期后到的都要大于 0，这一次才算数。输出 `valid: true/false`。

第 7 项就是简历里「关单和递补事件在同一个本地事务里」要证明的那件事。

### 21.3 接进统一压测

- `bench/window.sh` 加 payment 块（3 次）。
- `bench/resume-metrics.yaml` 登记：7 项取 all-zero，`valid` 取 all-true。
- bench-scaffold 还没合进 main 的话，在 PR 里写明，合进来后补。
- 构建阶段只冒烟：名额 200、登记 300，跑一次，7 项都是 0 并且有效，输出贴进 PR。不出正式数字。

## 22. 验收

- `make test`、`make web-test` 全过；`python3 -m unittest` 跑 `tools/draw-verify/test_verify.py` 过。PR 里列出比基线多的用例。
- 第 20 节每一条都有测试。
- 回调和关单竞态的测试 200 次里，没有既 `PAID` 又关单的订单，`paid_at` 都早于 `expire_at`。
- 冒烟的 `payment-race.sh` 结束条件满足，`audit_payment.py` 7 项都是 0 并且 `valid=true`。
- 第 07 章的建草稿请求不带价格照样能用。
- v1 快照的发售照样能抽签、复算；v2 的复算通过。
- 架构测试过；payment 的 domain 不 import Spring Web、MyBatis Mapper、AMQP。
- 第 16 节的接口和实现一致，有出入的写进 PR「说明里的缺口」。
- 前端（Claude 做）用到的接口都能调通：我的订单、付款页、模拟收银台、管理端订单页和递补页。

## 23. 给前端的页面要点

前端由 Claude 照这一节和第 16 节做，Codex 不用做。

1. **我的订单** `/me/orders`：列表，状态标签；`pending` 里的排在最前面，标「订单生成中」，几秒刷新一次；待付款的显示倒计时（用 `serverTime` 校准），到期以后按钮不可用。
2. **订单详情和付款**：
   - 金额、款式、付款截止；
   - 「去付款」调建支付，跳到模拟收银台；
   - 「放弃这个名额」要二次确认，文案写明「放弃以后名额马上给下一位候补，不能撤回」；
   - 递补来的订单写「你从候补递补上来，第 N 轮」。
3. **模拟收银台** `/mock-cashier/:paymentNo`（只在 dev 下有入口）：页面上标明「模拟渠道，不会真的扣钱」；「模拟支付成功」按钮。
4. **抽签结果**（draw-web）：用 `GET /api/orders/me?dropId=` 查本人在这场的订单。中签的、递补上的显示订单状态和「去付款」；`LOST` 显示「候补没有轮到，名额已转先到先得」；其余候补照 draw-api 的文案。
5. **管理端发售详情**：
   - 订单页：按状态计数、列表、退款卡住的数量；
   - 递补页：每个桶的名额、游标、截止时间、释放数，每个名额现在第几轮。
6. 文案放 `skins/`，不放假数据。Playwright 走查：中签 → 付款成功；中签 → 放弃 → 候补的人收到订单。

## 24. 要改的文档

- `docs/requirements.md`：PAY-1 到 PAY-5、BACK-1 到 BACK-3 的状态；4.5 节：关单改成扫描（写明理由）、放弃中签那条路、递补截止怎么定；第 8 节待定 3、9 已经在说明的 PR 里标成定了（第 26 节），实现时把 4.5 节的状态图和流程图跟着改。
- `docs/database.md`：
  - 4.3、4.4 照第 7 节改：订单表加名额四列和约束；去掉 `fd_slot_assignment`，写上「名额记在订单上」的理由（第 7 节那一段）；`fd_backfill_cursor` 照第 7 节；新表 `fd_order_issue`、`fd_slot_release`；
  - 第 3 节：`fd_drop.backfill_deadline` 那一行删掉（截止时间在 `fd_order_issue`）；`fd_drop_sku.price_cents` 写成已实现；
  - 5.2 的 ER 图去掉 `fd_slot_assignment`，加上新表；第 6 节的对照表加 PAY-5。
- `docs/design.md`：到期规则、关单为什么扫描、Outbox、递补、释放给先到先得、价格进快照。
- `docs/architecture.md`：payment 模块，draw 的两个新接口，payment 实现 draw 扩展点这条边。
- `docs/api.md`、`docs/testing.md`、`docs/benchmark.md`（演练和审计）、`docs/frontend.md`、`CHANGELOG.md`。
- `README.md`「功能」：「中签支付与递补」挪到「已实现」。
- `docs/handoff/changes/payment.md`：含「用到的模式」；第 15 章（中签支付与递补）的要点；第 26 节七条各自的理由，课程要讲，尤其是关单为什么用扫描、不用延迟消息（面试常问）。
- 不改 `course/`。

## 25. 简历和面试

简历第 3 条（计划第二节）：「中签支付与递补：订单状态只用带当前状态和到期条件的 UPDATE 推进，回调按渠道流水号去重，关单和递补事件在同一个本地事务里写进消息表，递补按（名额, 轮次）唯一索引幂等，关单后到账自动退款。【3】次到期边界演练，7 项对账检查违例都是【0】。」

| 数 | 口径 | 怎么测 |
|---|---|---|
| 【3】 | `payment-race.sh` 的有效次数 | 统一压测的 payment 块，3 次都要 `valid=true` |
| 7 项 | `audit_payment.py` 的 7 项 | 同上 |
| 【0】 | 7 项每项的违例数，3 次都是 0 | 同上 |

面试会追问的：

- 到期后 50 毫秒到的钱算不算？——不算。规则写死：以 MySQL 的 `NOW(3)` 和 `expire_at` 比，入账的 UPDATE 带 `expire_at > NOW(3)`，不满足一律退款。代价是到期前一刻付款、回调晚到的人会被退款；收银台在到期以后不再让付，减少这种情况。
- 回调和关单同时到，怎么保证只有一个生效？——两边都是带当前状态的条件更新，都要锁这一行，串行执行；后执行的那条看到状态已经变了，影响 0 行。到期条件决定先执行的那条能不能改。
- 为什么关单用扫描，不用延迟消息？——付款窗口每场不同，classic 队列按消息设 TTL 会被队头挡住；延迟插件不在镜像里；要关的单数就是中签人数，扫描本身也是兜底对账。
- 本地消息表发了消息、没来得及改状态会怎样？——再发一遍。消费端先看这个名额这一轮有没有订单、有没有释放，处理过就直接确认；最后还有（名额, 轮次）的唯一索引兜底。
- 为什么名额记在订单上，不单独一张表？——原来要分片，唯一约束跨分片做不了才分开。现在不分片，一张表一次插入，约束都在库里。
- 候补用完或过了递补截止怎么办？——名额释放给先到先得，没轮到的候补显示「没有轮到」。
- 审计的 7 项为什么不查「同一个流水号两笔成功」？——那是唯一索引保证的，审计永远是 0，证明不了什么。7 项都是跨行的，每一项都对应一种真实会犯的 bug。
- 回调丢了怎么办？退款失败怎么办？——主动查询兜底；退款退避重试，渠道按退款号幂等。

## 26. 主人定了的做法（2026-11-30）

下面七条原来是默认做法，主人 11-30 照建议定了。

1. **关单用扫描，不用延迟消息**（待定 9）。理由见第 6 节：每场付款窗口不同，classic 队列按消息设 TTL 会被队头挡住；延迟插件不在镜像里。课程要讲清这一点。
2. **递补截止 = 发订单时间 + 72 小时**（待定 3），可配置。从发订单算，不从 `draw_at` 算：抽签可能因为等随机数晚于 `draw_at`，从 `draw_at` 算的话，晚公布的那段时间等于白白少了递补时间。发订单的时间和公示文件里的 `publishedAt` 只差几秒，粉丝能自己算。想让截止时间在发布前就公开、写进公告，就要把它加进配置快照，这次不做。
3. **金额为 0 的订单直接算已付款**，不建支付。另一种是照样走一遍「确认领取」，多一个接口和一个状态。
4. **「进候补」改成「查候补位次」**：没中签的人自动在候补里，本模块没有「申请进候补」这个动作。ai-cs 的这个工具做成「查候补位次」；计划第二节简历第 7 条和 requirements 的 CS-2 已经跟着改。要真做「进候补」（比如候补要本人确认才算数），要另加需求。
5. **`fd_drop_sku.price_cents` 由 drop 的表单写**（第 15 节），是「加列的模块写」的例外。另一种是价格单独一个接口、由本模块写，草稿要两步才建完，第 07 章的流程也要改。
6. **超时被关单、放弃了的人，这场不能再买**：`uk_order_drop_user` 保证一个人一场最多一张订单，先到先得也不能再买。想让他们能在先到先得里再买，要把唯一键改成只管活订单，审计和先到先得都要跟着改。
7. **候补的下一位已经有这场的订单就跳过他**（12.3）。有了 fcfs 的门槛（17.2）以后正常走不到，留作防御。另一种是让他再拿一张，要先放宽第 6 条的唯一键。
