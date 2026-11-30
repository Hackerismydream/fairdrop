# 库表设计

这份文档写 MySQL 里的表：已实现的表为什么这样设计，以及计划中各模块要加的表。需求编号（比如 `REG-1`）见 [requirements.md](requirements.md)。

**状态标注**：

- 第 2 节的 5 张表和第 4.8 节的 2 张网关表**已实现**，唯一的表结构文件是 [`src/main/resources/db/schema.sql`](../src/main/resources/db/schema.sql)，本文和它不一致时以它为准；
- 第 3 节对现有表的变更和第 4 节其余的表均为**计划中**，`schema.sql` 里没有。字段、索引是现在的设计意图，实现到对应章节时可能会改。

---

## 1. 约定

现有的约定（**已实现**，写在 `schema.sql` 的开头注释里）：

| 约定 | 内容 | 原因 |
|---|---|---|
| 表名前缀 | 一律 `fd_` | `user` 是 MySQL 关键字，`drop` 是保留字，加前缀免得每条 SQL 都写反引号 |
| 时间 | `DATETIME(3)`，业务时区 Asia/Shanghai（+08:00） | 应用里所有「现在」来自同一个 `Clock` bean；MySQL 容器的 `default-time-zone` 也是 `+08:00`，`CURRENT_TIMESTAMP(3)` 和应用写入的时间同一口径 |
| 外键 | 不建 | 按架构约定，每张表只归一个模块读写，建了外键，库就把两个模块绑在一起了；关联完整性由应用保证。这个项目不做分库分表 |
| 主键 | 自增 `BIGINT`（MyBatis-Plus 的 `IdType.AUTO`） | 最简单，不换分布式 ID。用户 id 是稠密的自增编号，登记去重直接拿它当 BitMap 偏移量。对外、不能被猜的编号（订单号、核销码）另外生成，不拿主键充当 |
| 枚举 | `VARCHAR` + `CHECK` | 加取值只改 CHECK，不用改列类型；不合法的值写不进去 |
| 兜底约束 | 能用 `CHECK` 表达的不变式都写 `CHECK` | 应用有 bug 时，库会拒绝写入，脏数据进不了库 |
| 字符集 | `utf8mb4`，排序规则 `utf8mb4_0900_ai_ci` | 见 `docker-compose.yml` |
| 表结构怎么生效 | 开发库：MySQL 容器只在空数据卷上执行一次；测试库：每个测试上下文启动时先删表再按 `schema.sql` 重建；压测库：`bench` profile 每次启动执行一遍（全是 `CREATE TABLE IF NOT EXISTS`）。已有的开发库、压测库靠迁移跟上，见下文 | 测的就是仓库里这一份表结构 |

**迁移**（已实现）。`schema.sql` 始终是最终形态，但它只在空库上起作用：开发库的数据卷不是空的，MySQL 容器不会再执行它；压测库每次启动执行，可是 `CREATE TABLE IF NOT EXISTS` 不会给已有的表加列、加索引。所以对已有表的改动另写成迁移：

- 文件是 `db/migrations/NNNN-<模块 id>.sql`，四位编号，`make db-migrate`（`db/migrate.sh`）对 `fairdrop`、`fairdrop_bench` 两个库按文件名顺序全部执行一遍，库不存在就跳过。测试库 `fairdrop_test` 每次按 `schema.sql` 重建，不用迁移。`bench/prepare.sh` 单独重建压测库，启动 bench 应用时由当前 jar 建表。
- 每个文件都要能重复执行。MySQL 8.4 没有 `ADD COLUMN IF NOT EXISTS`、`ADD INDEX IF NOT EXISTS`，所以 `0000-helpers.sql` 建了几个存储过程，先查 `information_schema` 再改：`fd_mig_add_column`、`fd_mig_add_index`（普通索引或唯一索引）、`fd_mig_drop_index`、`fd_mig_add_check`、`fd_mig_drop_check`，表不存在时什么都不做；`fd_mig_set_column_comment` 改列注释，按字节比，和给的不一样才执行 `MODIFY COLUMN`（列定义要照 `schema.sql` 写全）。建表照旧用 `CREATE TABLE IF NOT EXISTS`。
- 同一个改动在 `schema.sql` 里也要写：新卷上容器初始化已经建好最终形态，迁移全部是空操作。用 `ALTER TABLE` 加的索引、列排在表的最后，`schema.sql` 里也写在最后，`SHOW CREATE TABLE` 才对得上。
- `bench/check-migrations.sh` 检查这一点：在同一个 MySQL 里建三个临时库（`fd_migcheck_` 开头），一个按当前 `schema.sql` 新建，一个按当前 `schema.sql` 新建再跑两遍迁移（模拟新卷），每个旧版本一个：按 git 里加迁移文件之前那一版的 `schema.sql` 建表，跑两遍迁移（模拟旧卷）。逐表比 `SHOW CREATE TABLE`（去掉 `AUTO_INCREMENT=` 计数），全部一致才退出 0，最后删掉临时库。也可以把要比的旧版本当参数传进去。
- 现有的迁移：`0001-walkfix.sql`，给 `fd_registration` 加 `idx_registration_user (user_id, created_at)`，并把 `accepted_at` 的列注释改成按确认模式分开写。

计划中的表沿用同样的约定，另外两条：

- 金额用「分」存成 `INT`，列名带 `_cents`；
- 哈希一律存小写十六进制的 `CHAR(64)`（SHA-256 或 HMAC-SHA256）。

---

## 2. 现有的表（已实现）

### 2.1 `fd_user` 用户

| 字段 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `id` | `BIGINT` | PK，自增 | |
| `phone` | `CHAR(11)` | NOT NULL，唯一 | 登录账号 |
| `nickname` | `VARCHAR(32)` | NOT NULL | 注册时随机生成「用户_xxxxxx」 |
| `role` | `VARCHAR(16)` | NOT NULL，默认 `'USER'`，CHECK `IN ('USER','ADMIN')` | |
| `real_name_hash` | `CHAR(64)` | NULL，唯一 | 实名信息的 HMAC-SHA256；NULL 表示未实名 |
| `real_name_verified_at` | `DATETIME(3)` | NULL | 完成实名的时间 |
| `created_at` | `DATETIME(3)` | NOT NULL，默认当前时间 | |
| `updated_at` | `DATETIME(3)` | NOT NULL，更新时自动刷新 | |

索引：`uk_user_phone (phone)`、`uk_user_real_name_hash (real_name_hash)`。

为什么这样设计：

- **手机号唯一**：登录时「按手机号找，找不到就注册」。同一个新手机号并发登录时两边都可能走到 INSERT，输的一方撞唯一索引，回头再查一次（`UserService.findOrCreateByPhone`）。
- **实名只存 HMAC**：哈希的是「`cn-resident-id:` + 规范化后的证件号」，密钥 `fairdrop.real-name.pepper` 只在服务端配置里，不进库。身份证号取值空间小，不带密钥的 SHA-256 被拖库后可以逐个枚举还原。前缀是域分隔，以后哈希别的证件类型时不会撞在一起。姓名只做格式检查，不落库。
- **一证一号**：`real_name_hash` 唯一。MySQL 的唯一索引允许多个 NULL，所以未实名的人互不冲突。这是「一人一签」的身份基础。
- **一号只能实名一次**：绑定是条件更新 `... WHERE id = ? AND real_name_hash IS NULL`，并发绑定只有一次成功，已实名的不会被覆盖。
- **角色在库里，生效在 token 里**：登录时把角色写进 Redis 的 token Hash，改了角色要重新登录才生效。
- **token 不在这张表**：token 是 Redis 里的 Hash，30 分钟不活动过期，登出时删除。

### 2.2 `fd_store` 门店

| 字段 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `id` | `BIGINT` | PK，自增 | |
| `name` | `VARCHAR(64)` | NOT NULL，唯一 | |
| `x` | `DOUBLE` | NOT NULL，CHECK `BETWEEN -180 AND 180` | 经度 |
| `y` | `DOUBLE` | NOT NULL，CHECK `BETWEEN -85.05112878 AND 85.05112878` | 纬度 |
| `address` | `VARCHAR(255)` | NOT NULL | |
| `open_time` | `TIME` | NOT NULL | 每日营业开始 |
| `close_time` | `TIME` | NOT NULL，CHECK `open_time < close_time` | 每日营业结束 |
| `enabled` | `BOOLEAN` | NOT NULL，默认 `TRUE` | 是否启用；停用的门店不出现在用户端门店列表 |
| `created_at`、`updated_at` | `DATETIME(3)` | | 同上 |

索引：`uk_store_name (name)`。

为什么这样设计：

- **经纬度的范围和 Redis GEO 一致**：GEO 接受的纬度是 ±85.05112878。以后把门店写进 GEO（PICK-1，计划中）时不会被拒。
- **不支持跨零点营业**：`open_time < close_time` 的 CHECK 就是这个意思。要支持通宵店，得把营业时间拆成多段。
- **只停用、不删除**：以后的提货预约、核销记录按 `store_id` 引用门店，表之间又没有外键，删了门店，这些记录就查不到门店名和地址了。停用还能恢复，删除不能。代价是停用的门店仍然占着名字。
- **名字唯一靠唯一索引**：新建、改名撞了 `uk_store_name` 就回 409。没有先查「有没有同名的」再插入，因为这样挡不住并发：两个请求可能都查不到，接着都插入。
- **查询**：用户端列表是 `WHERE enabled = TRUE ORDER BY id`；管理端分页是 `name LIKE '%关键字%'`（`%` 和 `_` 先转义）加 `ORDER BY id LIMIT … OFFSET …`，另一条 `COUNT` 算总数。前后都带 `%` 的 LIKE 用不上 `uk_store_name`，两条都是全表扫描；门店只有几家到几百家，这样够用。「附近门店」以后用 Redis GEO 做（PICK-1）。

### 2.3 `fd_drop` 发售

| 字段 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `id` | `BIGINT` | PK，自增 | |
| `title` | `VARCHAR(128)` | NOT NULL | |
| `skin` | `VARCHAR(32)` | NOT NULL | 外壳 id，比如 `trendy-toy` |
| `opens_at` | `DATETIME(3)` | NOT NULL，CHECK `opens_at < closes_at` | 开放登记时间 |
| `closes_at` | `DATETIME(3)` | NOT NULL，CHECK `closes_at <= draw_at` | 登记截止时间，不含：`now == closes_at` 已截止 |
| `draw_at` | `DATETIME(3)` | NOT NULL | 抽签时间。**字段已有、逻辑没有**（DRAW，计划中） |
| `payment_window_minutes` | `INT` | NOT NULL，CHECK `BETWEEN 1 AND 1440` | 中签后的付款窗口。**字段已有、逻辑没有**（PAY-1，计划中） |
| `status` | `VARCHAR(16)` | NOT NULL，默认 `'DRAFT'`，CHECK `IN ('DRAFT','PUBLISHED','DRAWN','CANCELLED')` | 生命周期状态 |
| `created_at`、`updated_at` | `DATETIME(3)` | | |

索引：`idx_drop_status_opens (status, opens_at)`。

为什么这样设计：

- **状态只记生命周期**：「未开始 / 登记中 / 已截止」不落库，由服务端时间和 `opens_at`、`closes_at` 现算（`Drop.phaseAt`）。不需要定时任务去翻状态，也就不会出现「定时任务晚跑几秒，截止后还能登记」。
- **截止时间不含**：数据库、`register.lua`、开抽前检查都按 `now >= closes_at` 算截止。
- **数据库是窗口的事实来源**：登记时真正判窗口的是 Redis 里预热的副本（见 2.6 节），用 Redis 的 `TIME`。发布的事务提交之后预热一次；预热失败不影响发布，第一次有人登记时再从库里补。Redis 里的窗口不会跟着库自动变，所以**只有草稿能改**：发布之后整场不能改，要改只能取消了重建。
- **状态只用条件更新推进**：改草稿是 `UPDATE … WHERE id = ? AND status = 'DRAFT'`，发布是 `SET status = 'PUBLISHED' WHERE id = ? AND status = 'DRAFT'`，取消是 `WHERE id = ? AND status IN ('DRAFT','PUBLISHED')`。看影响行数判断这一次改没改成；两个请求同时来，行锁让它们排队，只有一个返回 1。发布在同一个事务里先条件更新、再按库里的数据检查时间、款式和名额，检查不过就回滚。
- **`DRAWN` 现在没有代码会写**：它是给抽签留的。发售列表把 `PUBLISHED` 和 `DRAWN` 都当作用户可见。
- **索引**：`(status, opens_at)` 对应用户端列表「已发布的发售按开放时间倒序」。用户端列表还按 `skin` 过滤；管理端分页按 `status` 过滤、按 `id` 倒序；登记窗口预热和核对模式的退出检查按 `status` + `closes_at` 过滤。这几个查询都只能用上索引的 `status` 这一列。现在发售只有几场到几十场，不影响；发售多了以后可以改成 `(skin, status, opens_at)`（见第 3 节）。

### 2.4 `fd_drop_sku` 发售款式

| 字段 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `id` | `BIGINT` | PK，自增 | |
| `drop_id` | `BIGINT` | NOT NULL | |
| `name` | `VARCHAR(64)` | NOT NULL | 款式名 |
| `total_quota` | `INT` | NOT NULL，CHECK `> 0` | 总名额 |
| `created_at`、`updated_at` | `DATETIME(3)` | | |

索引：`uk_drop_sku_name (drop_id, name)`。

为什么这样设计：

- 登记时检查「款式属于这场发售」：`WHERE id = ? AND drop_id = ?`，走主键；
- 同一场发售里款式名不重复，撞了唯一索引回 400；唯一索引的最左前缀 `drop_id` 也服务「查一场发售的全部款式」、`drop_id IN (…)`（列表页一次查出这一页发售的全部款式，不逐场查）和改草稿时的 `DELETE … WHERE drop_id = ?`；
- **改草稿时款式整组替换**（先删后插，和改发售在一个事务里）：草稿还没有人登记，没有记录引用款式 id，换掉没关系。发布之后款式不能再改。[design.md 的「管理接口的设计」](design.md#管理接口的设计)记了一个代价：两个管理员同时改两场 id 相邻的草稿时，删除在索引上加的间隙锁可能互相等待，MySQL 判成死锁、回滚其中一个，现在回 500，没有测；
- 一场发售最多 20 个款式，这是接口校验，表上没有约束；
- `total_quota` 是现在唯一的名额配置，抽签时就是每个桶的 K。抽签只按款式分桶，不按门店分（REG-6 不做）；
- **没有价格**：订单要用，计划中加 `price_cents`（第 3 节）。

### 2.5 `fd_registration` 登记

| 字段 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `id` | `BIGINT` | PK，自增 | |
| `drop_id` | `BIGINT` | NOT NULL | |
| `user_id` | `BIGINT` | NOT NULL | |
| `sku_id` | `BIGINT` | NOT NULL | 首次受理时的款式 |
| `accepted_at` | `DATETIME(3)` | NOT NULL | 受理时间：`BROKER_CONFIRM`、`REDIS_STREAM` 是 `register.lua` 里 Redis `TIME` 的结果，随消息带过来；`SYNC_DB` 是应用的 `Clock` 判登记阶段的那个时刻 |
| `created_at` | `DATETIME(3)` | NOT NULL，默认当前时间 | 落库时间 |

索引：`uk_registration_drop_user (drop_id, user_id)`、`idx_registration_drop_sku (drop_id, sku_id)`、`idx_registration_user (user_id, created_at)`（迁移 `0001-walkfix.sql` 加的）。

为什么这样设计：

- **`(drop_id, user_id)` 唯一是最终兜底**：Redis 的去重位会因为切主丢失，同一个人的消息也会因为重发、重投进队列不止一次，到了库里都由这个唯一索引吸收。它是 REG-1「一人一签」在库里的落点。
- **两个时间**：登记走「受理 → MQ → 批量落库」，`accepted_at` 和 `created_at` 不一样。判断「是不是截止前登记的」只看 `accepted_at`。重发带的是首次受理的时间，所以重发落库的行，`accepted_at` 仍然是第一次的。
- **行写进去就不再变**：没有 `updated_at`。批量写入用的是

  ```sql
  INSERT INTO fd_registration (drop_id, user_id, sku_id, accepted_at) VALUES (...), (...)
  ON DUPLICATE KEY UPDATE user_id = user_id
  ```

  重复的行什么都不改。核对模式就靠这一点：「库里的一行就是这个人的最终款式」（REG-5）。
- **为什么不用 `INSERT IGNORE`**：它会把「列不能为空」「数据截断」这类真错误也降成警告，悄悄写进默认值。`ON DUPLICATE KEY UPDATE` 只吞重复键。
- **为什么写 `user_id = user_id`**：常见的写法是 `id = id`，它给自增列赋值。同一批里有同一个人的两条时，第二条撞上的是这条语句刚插入、刚分配了自增 id 的行，这时给自增列赋值，MySQL 报「Auto-increment value in UPDATE conflicts with internally generated values」，整批失败。
- **为什么不用 MyBatis-Plus 的 `saveBatch`**：它是逐条 INSERT，一条重复整批失败。
- **唯一索引的最左前缀 `drop_id`** 同时服务三个按发售的查询：`existsByDrop`（预热时判断库里有没有这场的登记）、`countByDrop`（开抽前检查的库里行数）、`findAllByDrop`（退出核对模式时按库重建，不分页，10 万行没有问题，更大的规模没测）。
- **`(drop_id, sku_id)`**：给按款式统计和以后的按桶抽签用。
- **`(user_id, created_at)`**：给「我的登记」列表 `GET /api/users/me/registrations` 用。这个接口固定三条 SQL：先查当前外壳下 `PUBLISHED`、`DRAWN`、`CANCELLED` 的发售（几十行），再查这一页的登记，最后按这一页的 `drop_id` 查款式。第二条是

  ```sql
  SELECT drop_id, sku_id, accepted_at, created_at FROM fd_registration
  WHERE user_id = ? AND drop_id IN (...当前外壳的发售...)
  ORDER BY created_at DESC, id DESC LIMIT <每页条数 + 1> OFFSET ?
  ```

  多取一条判断还有没有下一页，不发 `COUNT`（MyBatis-Plus 的分页插件会先发一条 `COUNT`，这里没用它）。`drop_id` 不在索引里，按索引倒着扫这个人的行、边扫边过滤，数够就停，不用排序；`id` 排在 `created_at` 后面是为了同一毫秒落库的几行顺序固定，二级索引的叶子里本来就带着主键，排序照样走索引。

  实测（2026-11-29，MySQL 8.4.13）：临时库按 `schema.sql` 建表，插 8 万行（40 场发售 × 2000 个用户，每个用户每场一行），`ANALYZE TABLE` 以后对用户 77、IN 列表 30 个 id、每页 20 条执行：

  ```
  EXPLAIN
             id: 1
    select_type: SIMPLE
          table: fd_registration
     partitions: NULL
           type: ref
  possible_keys: uk_registration_drop_user,idx_registration_drop_sku,idx_registration_user
            key: idx_registration_user
        key_len: 8
            ref: const
           rows: 40
       filtered: 75.09
          Extra: Using where; Backward index scan

  EXPLAIN ANALYZE
  -> Limit: 21 row(s)  (cost=13 rows=21) (actual time=0.293..0.346 rows=21 loops=1)
      -> Filter: (fd_registration.drop_id in (1,2,3,...,30))  (cost=13 rows=30) (actual time=0.113..0.165 rows=21 loops=1)
          -> Index lookup on fd_registration using idx_registration_user (user_id=77) (reverse)  (cost=13 rows=40) (actual time=0.0448..0.095 rows=21 loops=1)
  ```

  用上了 `idx_registration_user`，倒着扫（`Backward index scan`），没有 `Using filesort`，扫到 21 行就停了。IN 列表里的 30 个 id 原样列在 Filter 里，这里缩写成 `1,2,3,...,30`。翻到很后面的页时 `OFFSET` 要先扫过前面的行；一个人的登记是几十行的量级，没有改成按游标翻页。

### 2.6 不在 MySQL 里的登记数据

登记链路还有一半状态在 Redis 里。这里只列它们和表的关系，key 的完整说明见 design.md 的 [Redis key 和 RabbitMQ 拓扑](design.md#redis-key-和-rabbitmq-拓扑)。

| Redis key | 对应的表 | 关系 |
|---|---|---|
| `reg:{dropId}:window` | `fd_drop.opens_at`、`closes_at` | 预热出来的副本，库是事实来源；另记 `runId`、`verifySince`（核对模式） |
| `reg:{dropId}:bitmap` | `fd_registration` 的 `(drop_id, user_id)` | 挡重复的第一道；偏移量是用户 id。BITCOUNT 只做监控对比，登记人数看库里的行数 |
| `reg:{dropId}:first` | `fd_registration.sku_id`、`accepted_at` | 首次受理的款式和时间，重发、回显用；退出核对模式时按库覆盖 |
| `reg:{dropId}:resend:<userId>` | 无 | 重发冷却 |
| `reg:stream` | `fd_registration` | 只有对照组 REDIS_STREAM 用 |

---

## 3. 对现有表的变更（计划中）

| 表 | 变更 | 为哪个需求 | 连带要改的 |
|---|---|---|---|
| `fd_user` | `role` 的 CHECK 加上 `'STORE_CLERK'` | AUTH-5 | `UserRole` 枚举；拦截器加店员接口的路由规则 |
| `fd_drop` | 不加玩法字段（原来计划加 `mode`） | DROP-5 | 2026-11-30 定：发售不分玩法，一律先登记、再抽签，`draw_at` 照旧必填。先到先得是挂在发售下面的场次（4.6 节 `fd_fcfs_sale`，见 `handoff/build/fcfs.md`） |
| `fd_drop` | 加 `pickup_starts_on DATE`、`pickup_ends_on DATE` | PICK-2 | 提货期；时段只能落在这个范围内 |
| `fd_drop` | 加 `backfill_deadline DATETIME(3) NULL` | BACK-3 | 过了这个时间不再递补。规则待定 |
| `fd_drop` | 索引 `idx_drop_status_opens` 改成 `(skin, status, opens_at)` | DROP-1 | 发售多了以后才需要 |
| `fd_drop_sku` | 加 `price_cents INT NOT NULL`，CHECK `>= 0` | PAY-1 | 订单金额取自它；发布之后不能改（进配置哈希，ANN-2） |

登记表不加门店：REG-6 不做（2026-11-30），抽签只按款式分桶。pickup 真做的话，中签以后预约提货时再选门店。

**不做分库分表**（2026-11-30，第四版计划砍掉了 shard-route、shard-migrate）：登记表、订单表都是单表。主键不换分布式 ID，所以 `fd_user` 也不加给 BitMap 用的稠密编号，用户 id 本身就是。

---

## 4. 计划中的表

每张表写字段、索引和唯一约束，以及它服务哪条需求。

### 4.1 发售配置

#### `fd_drop_store` 参与发售的门店（PICK-1）

| 字段 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `id` | `BIGINT` | PK | |
| `drop_id` | `BIGINT` | NOT NULL | |
| `store_id` | `BIGINT` | NOT NULL | |
| `created_at` | `DATETIME(3)` | NOT NULL | |

索引：`uk_drop_store (drop_id, store_id)`、`idx_drop_store_store (store_id)`。

- 「附近门店」用 Redis GEO 查。GEO 里放全部门店还是只放参与这场发售的门店，到实现时定；这张表是「哪些门店参与」的事实来源，GEO 是它的副本；
- 预约提货时选的门店必须在这张表里（REG-6 不做，登记时不选门店）。

#### `fd_drop_quota` 分桶名额（DRAW-4、FCFS-5）

| 字段 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `id` | `BIGINT` | PK | |
| `drop_id` | `BIGINT` | NOT NULL | |
| `bucket_key` | `VARCHAR(64)` | NOT NULL | `QuotaBucketing.bucketOf` 的返回值，比如 `sku:1` |
| `sku_id` | `BIGINT` | NOT NULL | |
| `store_id` | `BIGINT` | NULL | 不要这一列：抽签只按款式分桶（REG-6 不做），先到先得的库存桶按用户分、不用这张表（`handoff/build/fcfs.md` 第 8 节） |
| `quota` | `INT` | NOT NULL，CHECK `> 0` | 这个桶的名额，也就是抽签时的 K |
| `created_at`、`updated_at` | `DATETIME(3)` | | |

索引：`uk_drop_quota_bucket (drop_id, bucket_key)`、`idx_drop_quota_sku (drop_id, sku_id)`。

- 每个桶独立抽签、独立递补；
- 同一个款式各桶的名额之和不能超过 `fd_drop_sku.total_quota`。这是跨行的约束，CHECK 写不了，由应用在保存配置时检查；
- 名额进配置哈希，承诺公布之后不能改。

### 4.2 抽签

#### `fd_draw` 一场发售的抽签（DRAW-2、DRAW-3、DRAW-5、ANN-2）

| 字段 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `id` | `BIGINT` | PK | |
| `drop_id` | `BIGINT` | NOT NULL，唯一 | 一场发售只抽一次 |
| `status` | `VARCHAR(16)` | NOT NULL，CHECK `IN ('FROZEN','COMMITTED','SEEDED','DRAWN','PUBLISHED')` | 见 requirements.md 4.4 节的状态图 |
| `algorithm_version` | `VARCHAR(16)` | NOT NULL | 打分和排序规则的版本，复算脚本按它选算法 |
| `entry_count` | `INT` | NOT NULL | 冻结名单的人数 |
| `excluded_count` | `INT` | NOT NULL | 剔除的人数 |
| `list_hash` | `CHAR(64)` | NOT NULL | 冻结名单按规范格式序列化后的 SHA-256 |
| `exclusion_hash` | `CHAR(64)` | NOT NULL | 剔除名单的 SHA-256 |
| `config_hash` | `CHAR(64)` | NOT NULL | 发布公告时的配置哈希（`fd_drop_announcement.config_hash`） |
| `beacon` | `VARCHAR(32)` | NOT NULL | 公开随机数的来源，比如 drand 的某条链 |
| `beacon_round` | `BIGINT` | NOT NULL | 承诺里指定的轮次，它的产生时间晚于承诺公布时间 |
| `beacon_value` | `VARCHAR(128)` | NULL | 取到的那一轮随机数，SEEDED 之后才有 |
| `seed` | `CHAR(64)` | NULL | 由 `beacon_value` 推出的种子 |
| `frozen_at`、`committed_at`、`seeded_at`、`drawn_at`、`published_at` | `DATETIME(3)` | NULL | 每一步的时间 |
| `created_at`、`updated_at` | `DATETIME(3)` | | |

索引：`uk_draw_drop (drop_id)`。CHECK：`status IN ('FROZEN','COMMITTED') OR seed IS NOT NULL`。

- **承诺字段只写一次**：`list_hash`、`exclusion_hash`、`config_hash`、`beacon_round` 在 FROZEN 时写入，之后的每次更新都带 `WHERE status = <当前状态>`，不会改到它们；
- **规范格式**：名单序列化成「每人一行、按用户 id 升序、字段顺序固定」，具体格式和复算脚本一起公布，写进 `algorithm_version`；
- 一场发售一行，所以开抽也是幂等的：第二次开抽撞 `uk_draw_drop`。

#### `fd_draw_exclusion` 风控剔除名单（DRAW-1）

| 字段 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `id` | `BIGINT` | PK | |
| `drop_id` | `BIGINT` | NOT NULL | |
| `user_id` | `BIGINT` | NOT NULL | |
| `reason_code` | `VARCHAR(32)` | NOT NULL | 比如 `MULTI_ACCOUNT`、`RATE_ABUSE` |
| `note` | `VARCHAR(255)` | NULL | 不写个人信息 |
| `decided_by` | `BIGINT` | NOT NULL | 管理员 id |
| `created_at` | `DATETIME(3)` | NOT NULL | |

索引：`uk_draw_exclusion (drop_id, user_id)`。

- 只能在 `fd_draw` 还没有这场的行时增删；冻结名单时一起读出、一起进哈希。增删和冻结用同一把锁（锁 `fd_drop` 这一行），避免冻结的同时有人改名单；
- 冻结之后的申诉不能改这一次的结果，怎么补偿待定。

#### `fd_draw_result` 抽签结果（DRAW-4、DRAW-5、DRAW-6、BACK-1）

| 字段 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `id` | `BIGINT` | PK | |
| `drop_id` | `BIGINT` | NOT NULL | |
| `bucket_key` | `VARCHAR(64)` | NOT NULL | |
| `user_id` | `BIGINT` | NOT NULL | |
| `score` | `CHAR(64)` | NOT NULL | `HMAC-SHA256(seed, drop_id ‖ user_id)` 的小写十六进制 |
| `bucket_rank` | `INT` | NOT NULL，CHECK `> 0` | 桶内名次，从 1 开始，分数小的在前；分数相同按用户 id |
| `won` | `BOOLEAN` | NOT NULL | 名次 ≤ 这个桶的名额 |
| `created_at` | `DATETIME(3)` | NOT NULL | |

索引：`uk_draw_result_user (drop_id, user_id)`、`uk_draw_result_rank (drop_id, bucket_key, bucket_rank)`。

- **每个参与的人一行**，中签的和没中签的都有：没中签的人按名次就是候补顺序，递补按 `bucket_rank` 往下取；
- `uk_draw_result_user` 服务「查我的结果」，也保证一个人在一场里只出现一次；
- `uk_draw_result_rank` 服务递补取下一位，也保证同一个桶里名次不重复；
- 定长的小写十六进制按字符串排序和按数值排序结果一样，所以 `score` 存成 `CHAR(64)` 也能直接排序、直接和复算结果逐字比对；
- 行只插入不更新。

### 4.3 订单和支付

#### `fd_order` 订单（PAY-1、PAY-3、FCFS-3、FCFS-4）

抽签中签、递补、先到先得的订单都在这一张表里。

| 字段 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `id` | `BIGINT` | PK | |
| `order_no` | `VARCHAR(32)` | NOT NULL，唯一 | 对外展示的单号。主键是自增、能被猜出数量和顺序，所以单号另外生成，外人推不出顺序和数量，不拿主键充当 |
| `drop_id` | `BIGINT` | NOT NULL | |
| `user_id` | `BIGINT` | NOT NULL | |
| `sku_id` | `BIGINT` | NOT NULL | |
| `store_id` | `BIGINT` | NULL | 提货门店 |
| `source` | `VARCHAR(16)` | NOT NULL，CHECK `IN ('DRAW','BACKFILL','FCFS')` | 订单从哪来 |
| `assignment_id` | `BIGINT` | NULL，唯一 | 抽签和递补的订单指向它占的名额（`fd_slot_assignment`）；先到先得为 NULL |
| `amount_cents` | `INT` | NOT NULL，CHECK `>= 0` | 下单时从 `fd_drop_sku.price_cents` 取 |
| `status` | `VARCHAR(16)` | NOT NULL，CHECK `IN ('PENDING_PAYMENT','PAID','CLOSED','FULFILLED','UNCLAIMED')` | 见 requirements.md 4.5 节的状态图 |
| `expire_at` | `DATETIME(3)` | NOT NULL | 付款截止 = 下单时间 + `payment_window_minutes` |
| `paid_at` | `DATETIME(3)` | NULL | |
| `closed_at` | `DATETIME(3)` | NULL | |
| `close_reason` | `VARCHAR(16)` | NULL | `TIMEOUT` 等 |
| `created_at`、`updated_at` | `DATETIME(3)` | | |

索引：

- `uk_order_no (order_no)`；
- `uk_order_drop_user (drop_id, user_id)`：一个人在一场发售里最多一张订单。先到先得的「一人一单」（FCFS-3）落在这里；抽签这边，它保证超时被关单的人不会再拿到这场的名额；
- `uk_order_assignment (assignment_id)`：一个名额的一轮只对应一张订单。MySQL 唯一索引允许多个 NULL，先到先得的订单不冲突；
- `idx_order_status_expire (status, expire_at)`：对账任务扫「待付款但已过期、还没关单」的订单（PAY-3 的兜底）；
- `idx_order_user (user_id, created_at)`：我的订单。

CHECK：`(source = 'FCFS' AND assignment_id IS NULL) OR (source <> 'FCFS' AND assignment_id IS NOT NULL)`。

状态只用条件更新推进，不先查后改：

```sql
-- 支付成功
UPDATE fd_order SET status = 'PAID', paid_at = ? WHERE id = ? AND status = 'PENDING_PAYMENT';
-- 到期关单
UPDATE fd_order SET status = 'CLOSED', closed_at = NOW(3), close_reason = 'TIMEOUT'
 WHERE id = ? AND status = 'PENDING_PAYMENT' AND expire_at <= NOW(3);
```

两条语句只有一条能把行改掉，影响行数是 0 的那一方按「对方先到」处理。

#### `fd_payment` 支付（PAY-2）

| 字段 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `id` | `BIGINT` | PK | |
| `payment_no` | `VARCHAR(32)` | NOT NULL，唯一 | 发给支付渠道的商户单号 |
| `order_id` | `BIGINT` | NOT NULL | 一张订单可以有多次支付尝试 |
| `channel` | `VARCHAR(16)` | NOT NULL | 计划中只有 `MOCK`（不接真实渠道） |
| `channel_txn_id` | `VARCHAR(64)` | NULL | 渠道流水号，回调时带回 |
| `amount_cents` | `INT` | NOT NULL | |
| `status` | `VARCHAR(16)` | NOT NULL，CHECK `IN ('CREATED','SUCCEEDED','FAILED')` | |
| `succeeded_at` | `DATETIME(3)` | NULL | 渠道说的到账时间 |
| `notified_at` | `DATETIME(3)` | NULL | 第一次收到成功回调的时间 |
| `created_at`、`updated_at` | `DATETIME(3)` | | |

索引：`uk_payment_no (payment_no)`、`uk_payment_channel_txn (channel, channel_txn_id)`、`idx_payment_order (order_id)`。

- 回调先做 `UPDATE fd_payment SET status = 'SUCCEEDED' ... WHERE payment_no = ? AND status = 'CREATED'`，影响 0 行就是重复回调，直接回成功；
- 同一个事务里再推订单状态。订单已经关了，或者同一张订单已经被另一次支付付过，就在同一个事务里记一笔退款；
- 付款页在 `expire_at` 之后不再创建新的支付。

#### `fd_refund` 退款（PAY-4）

| 字段 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `id` | `BIGINT` | PK | |
| `refund_no` | `VARCHAR(32)` | NOT NULL，唯一 | |
| `payment_id` | `BIGINT` | NOT NULL，唯一 | 一笔支付最多退一次 |
| `order_id` | `BIGINT` | NOT NULL | |
| `reason` | `VARCHAR(32)` | NOT NULL，CHECK `IN ('PAID_AFTER_CLOSE','DUPLICATE_PAYMENT')` | |
| `amount_cents` | `INT` | NOT NULL | |
| `status` | `VARCHAR(16)` | NOT NULL，CHECK `IN ('PENDING','SUCCEEDED','FAILED')` | |
| `created_at`、`updated_at`、`finished_at` | `DATETIME(3)` | | |

索引：`uk_refund_no (refund_no)`、`uk_refund_payment (payment_id)`、`idx_refund_status (status, created_at)`（重试任务扫没退成功的）。

#### `fd_outbox` 本地消息表（PAY-3、BACK-1、FCFS-6）

业务状态和「要发的消息」写在同一个本地事务里，再由一个转发任务发到 RabbitMQ。

| 字段 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `id` | `BIGINT` | PK | |
| `event_type` | `VARCHAR(32)` | NOT NULL | 比如 `PAY_TIMEOUT`、`BACKFILL` |
| `event_key` | `VARCHAR(128)` | NOT NULL | 业务键，比如 `BACKFILL` 的「发售:桶:名额:轮次」 |
| `payload` | `JSON` | NOT NULL | |
| `status` | `VARCHAR(16)` | NOT NULL，CHECK `IN ('NEW','SENT')` | |
| `attempts` | `INT` | NOT NULL，默认 0 | |
| `next_attempt_at` | `DATETIME(3)` | NOT NULL | |
| `created_at`、`sent_at` | `DATETIME(3)` | | |

索引：`uk_outbox_event (event_type, event_key)`、`idx_outbox_pending (status, next_attempt_at)`。

- 转发任务按 `idx_outbox_pending` 取 NEW 的行，发持久化消息、等 broker 确认，确认了才改成 SENT。发了没来得及改状态会再发一次，所以消费端要幂等；
- `uk_outbox_event` 保证同一件事只记一条：同一个名额同一轮的递补事件，关单逻辑重跑也只有一条；
- SENT 的行保留一段时间后清理，保留多久待定。

### 4.4 递补

一个「名额」是 `(drop_id, bucket_key, slot_no)`，`slot_no` 从 1 到这个桶的名额。抽签后第 0 轮的名额给中签的人；每关一次单，同一个名额的下一轮给候补顺序里的下一位。

#### `fd_slot_assignment` 名额分配（BACK-1、BACK-2）

| 字段 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `id` | `BIGINT` | PK | |
| `drop_id` | `BIGINT` | NOT NULL | |
| `bucket_key` | `VARCHAR(64)` | NOT NULL | |
| `slot_no` | `INT` | NOT NULL，CHECK `> 0` | |
| `slot_round` | `INT` | NOT NULL，CHECK `>= 0` | 0 是中签，之后每递补一次加 1 |
| `user_id` | `BIGINT` | NOT NULL | |
| `bucket_rank` | `INT` | NOT NULL | 这个人在 `fd_draw_result` 里的名次 |
| `created_at` | `DATETIME(3)` | NOT NULL | |

索引：

- `uk_slot_round (drop_id, bucket_key, slot_no, slot_round)`：同一个名额的同一轮只分配一次。这就是「递补按（名额, 轮次）做幂等」：重复的递补事件撞这个索引，按已处理算；
- `uk_slot_user (drop_id, user_id)`：一个人在一场里最多占一个名额；
- `uk_slot_rank (drop_id, bucket_key, bucket_rank)`：候补名次不会被用两次。

为什么不直接在订单上记名额：原来的理由是订单表以后按 `user_id` 分片，唯一约束会跨分片。第四版不做分库分表，这条理由不成立了；名额单独一张表还是记在订单上，由 payment 的说明定。这张表只插入不更新，状态看它对应的订单。

#### `fd_backfill_cursor` 候补游标（BACK-1、BACK-3）

| 字段 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `id` | `BIGINT` | PK | |
| `drop_id` | `BIGINT` | NOT NULL | |
| `bucket_key` | `VARCHAR(64)` | NOT NULL | |
| `next_rank` | `INT` | NOT NULL | 下一个要递补的桶内名次，初始值是名额 + 1 |
| `exhausted_at` | `DATETIME(3)` | NULL | 候补用完或过了递补截止的时间 |
| `updated_at` | `DATETIME(3)` | NOT NULL | |

索引：`uk_backfill_cursor (drop_id, bucket_key)`。

一次递补在一个事务里做完：

1. `SELECT next_rank ... FOR UPDATE` 锁住这个桶的游标；
2. 候补用完或过了 `fd_drop.backfill_deadline`：记 `exhausted_at`，名额作废，结束；
3. 按 `(drop_id, bucket_key, next_rank)` 取 `fd_draw_result` 里的下一位；
4. 插入 `fd_slot_assignment`（轮次 + 1）。撞 `uk_slot_round` 说明这个事件处理过了，回滚；
5. 插入订单（`source = 'BACKFILL'`），插入 `fd_outbox` 的到期关单事件；
6. 游标加 1，提交。

同一个桶的递补被游标的行锁串行化。递补的频率远低于登记，这个代价可以接受。

### 4.5 提货和核销

#### `fd_store_staff` 门店店员（AUTH-5、PICK-5）

| 字段 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `id` | `BIGINT` | PK | |
| `user_id` | `BIGINT` | NOT NULL，唯一 | 角色是 `STORE_CLERK` 的用户 |
| `store_id` | `BIGINT` | NOT NULL | |
| `created_by` | `BIGINT` | NOT NULL | 管理员 id |
| `created_at` | `DATETIME(3)` | NOT NULL | |

索引：`uk_store_staff_user (user_id)`、`idx_store_staff_store (store_id)`。

一个店员只属于一家门店，先这样简化；一人多店待定。和角色一样，绑定关系在登录时写进 token，改了要重新登录。

#### `fd_pickup_slot` 提货时段（PICK-2、PICK-3、PICK-6）

| 字段 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `id` | `BIGINT` | PK | |
| `drop_id` | `BIGINT` | NOT NULL | |
| `store_id` | `BIGINT` | NOT NULL | |
| `slot_date` | `DATE` | NOT NULL | |
| `start_time` | `TIME` | NOT NULL，CHECK `start_time < end_time` | |
| `end_time` | `TIME` | NOT NULL | |
| `capacity` | `INT` | NOT NULL，CHECK `> 0` | 这个时段能接待几个人 |
| `booked` | `INT` | NOT NULL，默认 0，CHECK `booked BETWEEN 0 AND capacity` | 已预约人数 |
| `created_at`、`updated_at` | `DATETIME(3)` | | |

索引：`uk_pickup_slot (drop_id, store_id, slot_date, start_time)`。

- 「门店 × 日期 × 时段」的名额就是一行。预约是 `UPDATE ... SET booked = booked + 1 WHERE id = ? AND booked < capacity`；`booked <= capacity` 的 CHECK 再兜一层，应用写错了条件也超不了；
- 时段要落在门店营业时间和发售提货期内，这是跨表的约束，应用检查；
- 改约有两种做法，到实现时定：一是在一个数据库事务里「原时段减 1、新时段加 1、预约改指向」，按时段 id 的顺序加锁，避免两个人对换时死锁；二是时段名额放在 Redis，用 Lua 原子改约，再落库。提货的流量远小于登记，前一种更简单；如果用后一种，Redis 计数要和这张表对账。

#### `fd_pickup_booking` 提货预约（PICK-2、PICK-3、PICK-4、PICK-6）

| 字段 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `id` | `BIGINT` | PK | |
| `order_id` | `BIGINT` | NOT NULL，唯一 | 一张订单一个预约 |
| `user_id` | `BIGINT` | NOT NULL | |
| `drop_id` | `BIGINT` | NOT NULL | |
| `store_id` | `BIGINT` | NOT NULL | |
| `slot_id` | `BIGINT` | NOT NULL | 当前预约的时段，改约时改它 |
| `status` | `VARCHAR(16)` | NOT NULL，CHECK `IN ('BOOKED','REDEEMED','NO_SHOW')` | 见 requirements.md 4.6 节 |
| `code_version` | `INT` | NOT NULL，默认 1 | 核销码的版本，换码时加 1 |
| `code_hash` | `CHAR(64)` | NOT NULL，唯一 | 当前核销码的 HMAC-SHA256 |
| `reschedule_count` | `INT` | NOT NULL，默认 0 | |
| `created_at`、`updated_at`、`redeemed_at` | `DATETIME(3)` | | |

索引：`uk_pickup_booking_order (order_id)`、`uk_pickup_booking_code (code_hash)`、`idx_pickup_booking_slot (slot_id, status)`（时段结束后找爽约的）、`idx_pickup_booking_user (user_id)`。

核销码（PICK-4）：

- 码由服务端用一个密钥从「预约 id + 码版本」派生出来，取足够长（比如 100 位以上）再编码成便于输入的字符。用户每次打开页面，服务端重新算一遍给他看，库里不存码本身；
- 库里存 `HMAC(另一个密钥, 码)`，核销时按它查；
- 猜码要猜中一个 100 位以上的随机值，不可能枚举；
- 自增 id、「号段 + 雪花」这类 ID 只保证不重复：它们按顺序或按时间递增、能被推算，不能当核销码；
- 码要不要定时刷新（动态码），待定。

#### `fd_redemption` 核销记录（PICK-5）

| 字段 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `id` | `BIGINT` | PK | |
| `booking_id` | `BIGINT` | NOT NULL，唯一 | |
| `order_id` | `BIGINT` | NOT NULL，唯一 | |
| `store_id` | `BIGINT` | NOT NULL | |
| `clerk_user_id` | `BIGINT` | NOT NULL | |
| `redeemed_at` | `DATETIME(3)` | NOT NULL | |

索引：`uk_redemption_booking (booking_id)`、`uk_redemption_order (order_id)`、`idx_redemption_store (store_id, redeemed_at)`（门店对账）。

核销在一个事务里：`UPDATE fd_pickup_booking SET status = 'REDEEMED' WHERE code_hash = ? AND store_id = <店员的门店> AND status = 'BOOKED'`，影响 0 行就统一回「核销失败」，不区分码不存在、码不对、别家门店、已经核销过，免得给猜码的人线索；成功了再插核销记录、把订单推到 FULFILLED。

### 4.6 先到先得库存

先到先得按场次卖（`fd_fcfs_sale`，DROP-5）。库存的实时计数在 Redis 里，每个库存桶一组 key；库里存场次、各桶的初始数量、调拨和对账。订单用 4.3 节的 `fd_order`（`source = 'FCFS'`）。这一节其余的表（场次、场次的款式、订单属于哪个场次、关单退库存）照 `handoff/build/fcfs.md` 第 9 节，由 fcfs 的实现补进来。

#### `fd_stock_bucket` 库存桶（FCFS-2、FCFS-5、FCFS-6）

| 字段 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `id` | `BIGINT` | PK | |
| `sale_id` | `BIGINT` | NOT NULL | 场次 |
| `sku_id` | `BIGINT` | NOT NULL | |
| `stock_bucket` | `VARCHAR(8)` | NOT NULL | 库存桶号 `'0'` 到 `'31'`，总池是 `'pool'`；和 Redis key 里的那一段一样，比如 `fcfs:{12:3}:stock` |
| `initial_stock` | `INT` | NOT NULL，CHECK `>= 0` | 开售前分到这个桶的数量 |

索引：`uk_stock_bucket (sale_id, sku_id, stock_bucket)`。

- 库存桶不按门店分（REG-6 不做）。每个场次分 N 个库存桶加一个总池，用户固定落在 `userId mod N` 号桶；每个款式的数量按比例放一部分进总池，其余平均分给各桶。「库存桶」和抽签、递补说的名额桶（`sku:<id>`）是两回事，列名也不用 `bucket_key`；
- 开售前按这张表把每个桶的库存写进 Redis；
- 每个库存桶的窗口、一人一单的去重位、预留和各款式库存用同一个 hash tag，一个 Lua 只碰一个桶，判开售、一人一单、扣库存在一个脚本里做完。不同的桶 hash tag 不同，在 Redis Cluster 下分散到不同 slot，这是写热点分桶的目的；本机是一主一从，测不出吞吐收益；
- 代价是「从总池或别的桶调拨到这个桶」跨了 slot，一个 Lua 做不完，要拆成两步，靠下面的调拨记录和每一步的幂等标记保证不丢，靠对账兜底。

#### `fd_stock_transfer` 调拨记录（FCFS-5）

| 字段 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `id` | `BIGINT` | PK | |
| `transfer_no` | `VARCHAR(64)` | NOT NULL，唯一 | 幂等键 |
| `drop_id` | `BIGINT` | NOT NULL | |
| `from_bucket` | `VARCHAR(64)` | NOT NULL | |
| `to_bucket` | `VARCHAR(64)` | NOT NULL | |
| `quantity` | `INT` | NOT NULL，CHECK `> 0` | |
| `status` | `VARCHAR(16)` | NOT NULL，CHECK `IN ('STARTED','DONE')` | 先记 STARTED，Redis 两步都做完再改 DONE；停在 STARTED 的由对账处理 |
| `created_at`、`updated_at` | `DATETIME(3)` | | |

索引：`uk_stock_transfer_no (transfer_no)`、`idx_stock_transfer_drop (drop_id, created_at)`。

#### `fd_reconcile_run` 对账记录（FCFS-6、提货时段和支付共用）

| 字段 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `id` | `BIGINT` | PK | |
| `kind` | `VARCHAR(32)` | NOT NULL | `FCFS_STOCK`、`PICKUP_SLOT`、`PAYMENT`、`PAY_TIMEOUT` 等 |
| `scope_key` | `VARCHAR(128)` | NOT NULL | 比如「发售:桶」 |
| `expected` | `BIGINT` | NOT NULL | 按事实来源算出的数 |
| `actual` | `BIGINT` | NOT NULL | 被核对一方的数 |
| `diff` | `BIGINT` | NOT NULL | |
| `action` | `VARCHAR(32)` | NOT NULL | `NONE`、`COMPENSATED`、`MANUAL` |
| `detail` | `JSON` | NULL | |
| `created_at` | `DATETIME(3)` | NOT NULL | |

索引：`idx_reconcile (kind, scope_key, created_at)`。

先到先得的对账：每个桶「初始库存 + 调入 − 调出 − Redis 里剩下的」应该等于这个桶的有效订单数加上「已扣、订单还在路上」的数。差出来的按事实来源（订单）补偿 Redis，并记一行。

### 4.7 社区帖子和审核

#### `fd_post` 帖子和评论（POST-1）

| 字段 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `id` | `BIGINT` | PK | |
| `user_id` | `BIGINT` | NOT NULL | |
| `drop_id` | `BIGINT` | NULL | 关联的发售，比如晒单 |
| `parent_id` | `BIGINT` | NULL | 评论指向帖子；帖子为 NULL |
| `kind` | `VARCHAR(16)` | NOT NULL，CHECK `IN ('POST','COMMENT')` | |
| `content` | `VARCHAR(2000)` | NOT NULL | |
| `content_hash` | `CHAR(64)` | NOT NULL | 和 AI 调用记录对齐；识别短时间内的重复刷屏 |
| `review_policy` | `VARCHAR(16)` | NOT NULL，CHECK `IN ('PRE','POST')` | 先审后发、先发后审 |
| `status` | `VARCHAR(16)` | NOT NULL，CHECK `IN ('PENDING_REVIEW','VISIBLE','HIDDEN','REJECTED')` | 见 requirements.md 4.8 节 |
| `created_at`、`updated_at` | `DATETIME(3)` | | |

索引：`idx_post_drop (drop_id, status, created_at)`（一场发售下的晒单流）、`idx_post_parent (parent_id, created_at)`（评论）、`idx_post_user (user_id, created_at)`、`idx_post_status (status, created_at)`（待审）。

CHECK：`(kind = 'COMMENT' AND parent_id IS NOT NULL) OR (kind = 'POST' AND parent_id IS NULL)`。

图片（二维码引流常见）要先有上传接口，计划中、待定。

#### `fd_moderation_record` 审核记录（POST-2、POST-3）

每个审核阶段的每一次结论一行，只插入不更新。

| 字段 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `id` | `BIGINT` | PK | |
| `post_id` | `BIGINT` | NOT NULL | |
| `stage` | `VARCHAR(16)` | NOT NULL，CHECK `IN ('RULE','LLM','KEYWORD','HUMAN')` | `KEYWORD` 是模型超时或不可用时的降级 |
| `attempt` | `INT` | NOT NULL | 同一阶段第几次 |
| `verdict` | `VARCHAR(16)` | NOT NULL，CHECK `IN ('PASS','BLOCK','SUSPECT','ERROR')` | |
| `labels` | `VARCHAR(255)` | NULL | 比如「代抽,引流」 |
| `rule_version` | `VARCHAR(32)` | NULL | 规则表或提示词的版本 |
| `ai_call_id` | `BIGINT` | NULL | LLM 阶段对应的 `fd_ai_call` |
| `reviewer_id` | `BIGINT` | NULL | 人工阶段的管理员 |
| `created_at` | `DATETIME(3)` | NOT NULL | |

索引：`uk_moderation (post_id, stage, attempt)`（消息重投时同一次审核不写两遍）、`idx_moderation_stage (stage, verdict, created_at)`（按阶段统计）。

「规则加 LLM 比只用规则多召回多少」这类评测，用的是人工结论（`stage = 'HUMAN'`）和合成评测集，评测集放文件里，不进库。

#### `fd_review_task` 人工审核队列（POST-2、POST-3）

| 字段 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `id` | `BIGINT` | PK | |
| `post_id` | `BIGINT` | NOT NULL，唯一 | 一个帖子同时只有一个人工任务 |
| `reason` | `VARCHAR(32)` | NOT NULL | `LLM_SUSPECT`、`KEYWORD_HIT`、`APPEAL` |
| `status` | `VARCHAR(16)` | NOT NULL，CHECK `IN ('OPEN','DONE')` | |
| `assignee_id` | `BIGINT` | NULL | |
| `created_at`、`done_at` | `DATETIME(3)` | | |

索引：`uk_review_task_post (post_id)`、`idx_review_task_open (status, created_at)`。

### 4.8 AI 调用记录与预算（已实现）

迁移 0006 新建调用账本和每日预算表。金额单位为微元，1 元等于 1,000,000 微元。[迁移 SQL](../db/migrations/0006-ai-gateway.sql)

#### `fd_ai_call` 调用账本

| 字段 | 类型 | 约束 | 用途 |
|---|---|---|---|
| id | BIGINT | 主键，自增，非空 | 调用编号 |
| call_key | VARCHAR(128) | 非空，唯一索引 uk_ai_call_key，排序规则 utf8mb4_0900_bin | 区分大小写的幂等键 |
| feature | VARCHAR(32) | 非空，chk_ai_call_feature | 调用所属功能 |
| ref_type | VARCHAR(32) | 非空 | 业务引用类型 |
| ref_key | VARCHAR(64) | 非空 | 业务引用键 |
| eval_run_id | VARCHAR(64) | 可空 | 评测批次 |
| provider | VARCHAR(32) | 非空 | 客户端提供方 |
| model | VARCHAR(64) | 非空 | 模型名 |
| prompt_id | VARCHAR(64) | 非空 | 提示词标识 |
| prompt_version | VARCHAR(32) | 非空 | 已锁定的提示词版本 |
| prompt_sha256 | CHAR(64) | 非空 | 提示词文件摘要 |
| input_sha256 | CHAR(64) | 非空 | 首轮 messages 摘要 |
| status | VARCHAR(24) | 非空，chk_ai_call_status | 当前状态 |
| error_code | VARCHAR(64) | 可空 | 失败或降级原因 |
| attempts | INT | 非空，默认 0 | 已结账的模型请求次数 |
| output_summary | JSON | 可空 | 通过校验的结构化结果 |
| uncached_input_tokens | INT | 可空 | 未命中输入，含仅有输入总数时的估算 |
| cache_read_tokens | INT | 可空 | 缓存读 |
| cache_write_tokens | INT | 可空 | 缓存写 |
| output_tokens | INT | 可空 | 输出 |
| cost_micro_yuan | BIGINT | 可空 | 逐次累加的成本，缺少有效桶单价时为 NULL |
| cost_estimated | BOOLEAN | 非空，默认 FALSE | 有请求采用估算 |
| latency_ms | INT | 可空 | 逻辑调用总耗时，毫秒 |
| started_at | DATETIME(3) | 非空 | 开始时刻 |
| finished_at | DATETIME(3) | 可空，chk_ai_call_pending | 结束时刻 |

`chk_ai_call_feature` 只允许 ANNOUNCEMENT_CHECK、POST_MODERATION、CS_AGENT。`chk_ai_call_status` 只允许 PENDING、OK、TIMEOUT、ERROR、PARSE_FAILED、CIRCUIT_OPEN、CONCURRENCY_LIMITED、BUDGET_EXCEEDED、DISABLED、ABANDONED。遇到同键在途请求，调用方收到 IN_FLIGHT，行状态仍是 PENDING。`chk_ai_call_pending` 要求 PENDING 当且仅当 finished_at 为 NULL。

查询索引为 `idx_ai_call_feature (feature, started_at)`、`idx_ai_call_ref (ref_type, ref_key)`、`idx_ai_call_status (status, started_at)` 和 `idx_ai_call_eval (eval_run_id)`。

#### `fd_ai_budget` 每日预算

| 字段 | 类型 | 约束 | 用途 |
|---|---|---|---|
| feature | VARCHAR(32) | 非空，联合主键，chk_ai_budget_feature | 取值与 fd_ai_call.feature 相同 |
| day | DATE | 非空，联合主键 | 请求预留时的上海日期 |
| calls_used | INT | 非空，默认 0，CHECK (calls_used >= 0) | 已使用的请求次数，含重试 |
| cost_micro_yuan | BIGINT | 非空，默认 0，CHECK (cost_micro_yuan >= 0) | 已结账成本加在途预留 |
| updated_at | DATETIME(3) | 非空 | 最近一次调整时刻 |

主键 `(feature, day)` 保证每个功能每天只有一行。请求跨午夜仍在预留日结账。

### 4.9 发售公告

#### `fd_drop_announcement` 公告（ANN-1、ANN-2）

| 字段 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `id` | `BIGINT` | PK | |
| `drop_id` | `BIGINT` | NOT NULL | |
| `version` | `INT` | NOT NULL | 这场发售的第几版公告 |
| `title` | `VARCHAR(128)` | NOT NULL | |
| `body` | `TEXT` | NOT NULL | |
| `body_hash` | `CHAR(64)` | NOT NULL | |
| `config_snapshot` | `JSON` | NOT NULL | 校验时的结构化配置：时间、款式、价格、名额、分桶、付款时限 |
| `config_hash` | `CHAR(64)` | NOT NULL | `config_snapshot` 规范序列化后的 SHA-256 |
| `status` | `VARCHAR(16)` | NOT NULL，CHECK `IN ('DRAFT','CHECKING','PASSED','BLOCKED','PUBLISHED','SUPERSEDED')` | 见 requirements.md 4.9 节 |
| `published_drop_id` | `BIGINT` | 生成列：`CASE WHEN status = 'PUBLISHED' THEN drop_id END`，唯一 | 一场发售同时只有一版是已发布的 |
| `created_by` | `BIGINT` | NOT NULL | |
| `published_at` | `DATETIME(3)` | NULL | |
| `created_at`、`updated_at` | `DATETIME(3)` | | |

索引：`uk_announcement_version (drop_id, version)`、`uk_announcement_published (published_drop_id)`、`idx_announcement_drop (drop_id, status)`。

- MySQL 没有带条件的唯一索引，用生成列加唯一索引实现「每场发售最多一版 PUBLISHED」：状态是 PUBLISHED 的行，生成列等于 `drop_id`，同一场只能有一行；其他状态的行，生成列是 NULL，互不冲突；
- 发布时再算一次当前配置的哈希，和 `config_hash` 不一样就不能发布，要重新校验；
- 已发布那一版的 `config_hash` 进抽签承诺（`fd_draw.config_hash`）。

#### `fd_announcement_check` 公告校验（ANN-1）

| 字段 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `id` | `BIGINT` | PK | |
| `announcement_id` | `BIGINT` | NOT NULL | |
| `attempt` | `INT` | NOT NULL | |
| `extracted` | `JSON` | NULL | 从文案里抽取出的字段 |
| `diff` | `JSON` | NULL | 和配置不一致的字段及两边的值 |
| `verdict` | `VARCHAR(16)` | NOT NULL，CHECK `IN ('CONSISTENT','INCONSISTENT','UNDETERMINED')` | 模型失败、抽取不全都是 `UNDETERMINED`，不能发布 |
| `ai_call_id` | `BIGINT` | NULL | |
| `created_at` | `DATETIME(3)` | NOT NULL | |

索引：`uk_announcement_check (announcement_id, attempt)`。

### 4.10 外壳专属的表

演唱会、校园两个外壳还没写，下面只列它们会多出来的表。

| 表 | 外壳 | 字段要点 | 唯一约束 | 为什么 |
|---|---|---|---|---|
| `fd_registration_identity` | 演唱会 | `drop_id`、`identity_hash`（登记人或同行人的实名 HMAC）、`user_id`、`role`（`SELF` / `COMPANION`） | `(drop_id, identity_hash)` | 一个证件在一场里只能出现一次，不管是作为登记人还是同行人 |
| `fd_student_binding` | 校园 | `user_id`、`school_code`、`student_no_hash`、`department_code`、`verified_at` | `(user_id)`、`(school_code, student_no_hash)` | 学号认证，一个学号只绑一个账号；院系用于配额分桶 |
| `fd_user_credit` | 校园 | `user_id`、`score`、`updated_at` | `(user_id)` | 信用分，抽签时按它降权 |
| `fd_credit_event` | 校园 | `user_id`、`drop_id`、`event_type`（`NO_SHOW` / `ATTENDED`）、`delta`、`created_at` | `(user_id, drop_id, event_type)` | 同一场同一件事只扣一次分 |

校园外壳的签到用 Redis BitMap 记（偏移量是用户编号），签到结果汇总进 `fd_credit_event`。信用分要在冻结名单时一起快照、一起进名单哈希，否则抽签复算不出来。

---

## 5. ER 图

表之间都没有外键，下面的连线是逻辑关系。

### 5.1 现有的表（已实现）

```mermaid
erDiagram
    fd_user ||--o{ fd_registration : "登记"
    fd_drop ||--o{ fd_drop_sku : "包含款式"
    fd_drop ||--o{ fd_registration : "被登记"
    fd_drop_sku ||--o{ fd_registration : "被选中"

    fd_user {
        bigint id PK
        char phone UK
        varchar nickname
        varchar role "USER 或 ADMIN"
        char real_name_hash UK "可空"
        datetime real_name_verified_at
        datetime created_at
        datetime updated_at
    }
    fd_store {
        bigint id PK
        varchar name UK
        double x "经度"
        double y "纬度"
        varchar address
        time open_time
        time close_time
        boolean enabled "停用不删除"
    }
    fd_drop {
        bigint id PK
        varchar title
        varchar skin
        datetime opens_at
        datetime closes_at "不含"
        datetime draw_at
        int payment_window_minutes
        varchar status "DRAFT PUBLISHED DRAWN CANCELLED"
    }
    fd_drop_sku {
        bigint id PK
        bigint drop_id "和 name 组成唯一键"
        varchar name
        int total_quota
    }
    fd_registration {
        bigint id PK
        bigint drop_id "和 user_id 组成唯一键"
        bigint user_id
        bigint sku_id
        datetime accepted_at "受理时间（Redis TIME，SYNC_DB 用应用 Clock）"
        datetime created_at "落库时间"
    }
```

`fd_store` 现在和别的表没有关系，计划中经 `fd_drop_store` 和发售关联。

### 5.2 抽签、订单、递补、提货（计划中）

现有的表只画主键。

```mermaid
erDiagram
    fd_drop ||--o| fd_draw : "抽一次"
    fd_drop ||--o{ fd_draw_exclusion : "剔除"
    fd_drop ||--o{ fd_drop_quota : "分桶名额"
    fd_drop ||--o{ fd_drop_store : "参与门店"
    fd_store ||--o{ fd_drop_store : "参与"
    fd_registration ||--o| fd_draw_result : "冻结进名单"
    fd_draw ||--o{ fd_draw_result : "结果"
    fd_draw_result ||--o| fd_slot_assignment : "中签或递补"
    fd_drop ||--o{ fd_backfill_cursor : "每桶一个"
    fd_slot_assignment ||--o| fd_order : "生成订单"
    fd_user ||--o{ fd_order : "下单"
    fd_order ||--o{ fd_payment : "支付尝试"
    fd_payment ||--o| fd_refund : "退款"
    fd_order ||--o| fd_pickup_booking : "预约提货"
    fd_store ||--o{ fd_pickup_slot : "提货时段"
    fd_pickup_slot ||--o{ fd_pickup_booking : "被预约"
    fd_pickup_booking ||--o| fd_redemption : "核销"
    fd_store ||--o{ fd_store_staff : "店员"
    fd_user ||--o| fd_store_staff : "任店员"

    fd_drop {
        bigint id PK
    }
    fd_store {
        bigint id PK
    }
    fd_user {
        bigint id PK
    }
    fd_registration {
        bigint id PK
    }
    fd_draw {
        bigint id PK
        bigint drop_id UK
        varchar status
        char list_hash
        char config_hash
        bigint beacon_round
        char seed
    }
    fd_draw_exclusion {
        bigint drop_id "和 user_id 组成唯一键"
        bigint user_id
        varchar reason_code
    }
    fd_drop_quota {
        bigint drop_id "和 bucket_key 组成唯一键"
        varchar bucket_key
        int quota
    }
    fd_drop_store {
        bigint drop_id "和 store_id 组成唯一键"
        bigint store_id
    }
    fd_draw_result {
        bigint drop_id
        varchar bucket_key
        bigint user_id "drop_id 加 user_id 唯一"
        char score
        int bucket_rank "drop_id 加 bucket_key 加 bucket_rank 唯一"
        boolean won
    }
    fd_slot_assignment {
        bigint id PK
        varchar bucket_key
        int slot_no
        int slot_round "名额加轮次唯一"
        bigint user_id
    }
    fd_backfill_cursor {
        bigint drop_id
        varchar bucket_key
        int next_rank
    }
    fd_order {
        bigint id PK
        varchar order_no UK
        bigint assignment_id UK "先到先得为空"
        varchar source
        varchar status
        datetime expire_at
    }
    fd_payment {
        bigint id PK
        varchar payment_no UK
        bigint order_id
        varchar channel_txn_id "和 channel 组成唯一键"
        varchar status
    }
    fd_refund {
        bigint id PK
        bigint payment_id UK
        varchar reason
        varchar status
    }
    fd_pickup_slot {
        bigint id PK
        date slot_date
        time start_time
        int capacity
        int booked
    }
    fd_pickup_booking {
        bigint id PK
        bigint order_id UK
        bigint slot_id
        char code_hash UK
        varchar status
    }
    fd_redemption {
        bigint id PK
        bigint booking_id UK
        bigint clerk_user_id
    }
    fd_store_staff {
        bigint user_id UK
        bigint store_id
    }
```

### 5.3 先到先得、社区、AI、公告（计划中）

```mermaid
erDiagram
    fd_drop ||--o{ fd_fcfs_sale : "先到先得场次"
    fd_fcfs_sale ||--o{ fd_stock_bucket : "库存桶"
    fd_drop ||--o{ fd_stock_transfer : "调拨"
    fd_drop ||--o{ fd_order : "先到先得订单"
    fd_user ||--o{ fd_post : "发帖"
    fd_post ||--o{ fd_post : "评论"
    fd_post ||--o{ fd_moderation_record : "审核"
    fd_post ||--o| fd_review_task : "转人工"
    fd_moderation_record }o--o| fd_ai_call : "LLM 阶段"
    fd_drop ||--o{ fd_drop_announcement : "公告"
    fd_drop_announcement ||--o{ fd_announcement_check : "校验"
    fd_announcement_check }o--o| fd_ai_call : "抽取"

    fd_drop {
        bigint id PK
    }
    fd_user {
        bigint id PK
    }
    fd_order {
        bigint id PK
    }
    fd_fcfs_sale {
        bigint id PK
        bigint drop_id
        varchar status
    }
    fd_stock_bucket {
        bigint sale_id "和 sku_id、stock_bucket 组成唯一键"
        bigint sku_id
        varchar stock_bucket
        int initial_stock
    }
    fd_stock_transfer {
        varchar transfer_no UK
        varchar from_bucket
        varchar to_bucket
        int quantity
        varchar status
    }
    fd_post {
        bigint id PK
        bigint drop_id
        bigint parent_id
        varchar kind
        varchar status
    }
    fd_moderation_record {
        bigint post_id "post_id 加 stage 加 attempt 唯一"
        varchar stage
        int attempt
        varchar verdict
        bigint ai_call_id
    }
    fd_review_task {
        bigint post_id UK
        varchar status
    }
    fd_ai_call {
        bigint id PK
        varchar call_key UK
        varchar feature
        varchar model
        varchar status
        bigint cost_micro_yuan
    }
    fd_drop_announcement {
        bigint id PK
        bigint drop_id "和 version 组成唯一键"
        int version
        char config_hash
        varchar status
    }
    fd_announcement_check {
        bigint announcement_id "和 attempt 组成唯一键"
        int attempt
        varchar verdict
        bigint ai_call_id
    }
```

`fd_outbox` 和 `fd_reconcile_run` 是各模块共用的，不和某一张业务表绑定，图里没画。

---

## 6. 需求和表的对照

| 需求 | 表 | 关键约束 | 状态 |
|---|---|---|---|
| AUTH-1、AUTH-2 | 无（Redis） | | **已实现** |
| AUTH-3 | `fd_user` | `uk_user_real_name_hash`；`real_name_hash IS NULL` 条件更新 | **已实现** |
| AUTH-4 | `fd_user.role` | CHECK | **已实现** |
| AUTH-5 | `fd_user.role`、`fd_store_staff` | `uk_store_staff_user` | **计划中** |
| STORE-1、STORE-2 | `fd_store` | `uk_store_name`；`enabled` 列 | **已实现** |
| DROP-1～3 | `fd_drop`、`fd_drop_sku` | | **已实现** |
| DROP-4 | `fd_drop`、`fd_drop_sku` | 带当前状态的条件更新；`uk_drop_sku_name` | **已实现** |
| DROP-5 | `fd_fcfs_sale`（`fd_drop` 不加玩法字段） | `uk_fcfs_sale_active` | **计划中** |
| REG-1～5、CLOSE-1～2 | `fd_registration`（加 Redis、RabbitMQ） | `uk_registration_drop_user` | **已实现** |
| REG-6 | — | — | **不做** |
| DRAW-1 | `fd_draw_exclusion` | `uk_draw_exclusion` | **计划中** |
| DRAW-2、DRAW-3、DRAW-5 | `fd_draw` | `uk_draw_drop` | **计划中** |
| DRAW-4、DRAW-6 | `fd_draw_result`、`fd_drop_quota` | `uk_draw_result_user`、`uk_draw_result_rank` | **计划中** |
| PAY-1、PAY-3 | `fd_order`、`fd_outbox` | 条件更新；`idx_order_status_expire` | **计划中** |
| PAY-2 | `fd_payment` | `uk_payment_channel_txn` | **计划中** |
| PAY-4 | `fd_refund` | `uk_refund_payment` | **计划中** |
| BACK-1、BACK-2 | `fd_slot_assignment`、`fd_backfill_cursor`、`fd_outbox` | `uk_slot_round`、`uk_slot_user` | **计划中** |
| BACK-3 | `fd_backfill_cursor.exhausted_at`、`fd_drop.backfill_deadline` | | **计划中** |
| FCFS-2、FCFS-5 | `fd_stock_bucket`、`fd_stock_transfer`（加 Redis） | `uk_stock_transfer_no` | **计划中** |
| FCFS-3、FCFS-4 | `fd_order` | `uk_order_drop_user` | **计划中** |
| FCFS-6 | `fd_reconcile_run` | | **计划中** |
| PICK-1 | `fd_store`、`fd_drop_store`（加 Redis GEO） | | **计划中** |
| PICK-2、PICK-3、PICK-6 | `fd_pickup_slot`、`fd_pickup_booking` | `booked BETWEEN 0 AND capacity`；`uk_pickup_booking_order` | **计划中** |
| PICK-4 | `fd_pickup_booking.code_hash` | `uk_pickup_booking_code` | **计划中** |
| PICK-5 | `fd_redemption` | `uk_redemption_booking` | **计划中** |
| POST-1 | `fd_post` | | **计划中** |
| POST-2、POST-3 | `fd_moderation_record`、`fd_review_task` | `uk_moderation`、`uk_review_task_post` | **计划中** |
| ANN-1、ANN-2 | `fd_drop_announcement`、`fd_announcement_check` | `uk_announcement_published` | **计划中** |
| AI-1 | `fd_ai_call`、`fd_ai_budget` | `uk_ai_call_key`、预算联合主键 | **已实现** |
