# 库表设计

<callout kind="info" title="前置知识">
[需求分析](03-requirements.md)，知道有哪几种角色、用户故事和验收条件；[环境准备](02-setup.md)，compose 起得来，会用 `docker exec` 进 MySQL 容器执行命令。
</callout>

<callout kind="abstract" title="这一章做什么">
从第 03 章的用户故事里找出要存的东西，设计出用户、门店、发售、款式、登记五张表：每一列用什么类型，主键怎么定，哪些规则交给唯一索引和 CHECK 约束，为什么不建外键，时间按哪个时区存。

读完你的工程里有一份 `src/main/resources/db/schema.sql`，以及从参考项目复制过来的 `docker-compose.yml`。从这一章起，compose 在你自己的工程目录里起，MySQL 按你写的 `schema.sql` 建表。
</callout>

## 一、这一章要做出什么

做完这一章，你的工程里多三样东西：

| 文件 | 做什么 |
|---|---|
| `src/main/resources/db/schema.sql` | 五张表的建表语句 |
| `docker-compose.yml` | 从参考项目复制，起 MySQL、Redis、RabbitMQ 和 Toxiproxy |
| `docker/` | 从参考项目复制，compose 要用的几个配置文件 |

然后在你的工程目录里把 MySQL 重建一遍，它会按你的 `schema.sql` 建表。进 MySQL 看，库里正好五张表：

```text
+--------------------+
| Tables_in_fairdrop |
+--------------------+
| fd_drop            |
| fd_drop_sku        |
| fd_registration    |
| fd_store           |
| fd_user            |
+--------------------+
```

五张表之间的关系：

```mermaid
erDiagram
    fd_user ||--o{ fd_registration : "登记"
    fd_drop ||--o{ fd_drop_sku : "包含款式"
    fd_drop ||--o{ fd_registration : "被登记"
    fd_drop_sku ||--o{ fd_registration : "被选中"

    fd_user {
        bigint id PK
        char phone UK "手机号"
        varchar nickname
        varchar role "USER 或 ADMIN"
        char real_name_hash UK "可以为空"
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
        datetime created_at
        datetime updated_at
    }
    fd_drop {
        bigint id PK
        varchar title
        varchar skin "外壳"
        datetime opens_at
        datetime closes_at "不含"
        datetime draw_at
        int payment_window_minutes
        varchar status "生命周期"
        datetime created_at
        datetime updated_at
    }
    fd_drop_sku {
        bigint id PK
        bigint drop_id "和 name 一起唯一"
        varchar name
        int total_quota
        datetime created_at
        datetime updated_at
    }
    fd_registration {
        bigint id PK
        bigint drop_id "和 user_id 一起唯一"
        bigint user_id
        bigint sku_id
        datetime accepted_at "受理时间"
        datetime created_at "写进库的时间"
    }
```

*五张表。一场发售有多个款式；一个用户在一场发售里最多一条登记，登记记下选的是哪个款式。门店现在和别的表没有关系。*

图里的连线只表示数据上的对应关系，表上并没有建外键，原因在 2.7 节。

## 二、一步步写

### 2.1 从需求里找出实体

第 03 章的用户故事里，反复出现的名词就是要存的东西，叫**实体**。把它们挑出来：

| 故事里的说法 | 要存的东西 | 表 | 在哪一章用 |
|---|---|---|---|
| 用户用手机号登录、实名 | 用户 | `fd_user` | 第 08、09 章 |
| 看门店列表、到门店提货 | 门店 | `fd_store` | 第 06 章 |
| 管理员建一场发售、发布 | 发售 | `fd_drop` | 第 07 章 |
| 登记时选一个款式，每个款式有名额 | 款式 | `fd_drop_sku` | 第 07 章 |
| 用户登记一场发售 | 登记 | `fd_registration` | 第 10 章 |
| 抽签结果、订单、支付、提货时段、预约、核销记录 | 后面的章各自设计 | | 第 14、15、17 章 |

这一章只建前五张。抽签以后的表，等到了那一章、需求更具体了再设计，现在建了也用不上，还可能建错。

再看它们之间是什么关系，每一种关系都要在表上找到落点：

- 一场发售有多个款式：款式表里存 `drop_id`，记它属于哪场发售；
- 一个用户可以登记多场发售，一场发售有很多人登记，但同一个人在同一场里只能登记一次：登记表里存 `drop_id` 和 `user_id`，这一对不能重复；
- 登记时选了一个款式：登记表里存 `sku_id`；
- 门店现在和别的表没有关系。到了第 17 章，提货预约要记在哪家门店提，那时再加关系。

### 2.2 全表通用的几条约定

在你的工程里新建 `src/main/resources/db/schema.sql`。文件开头先写下几条所有表都遵守的约定：

`src/main/resources/db/schema.sql`

```sql
-- FairDrop 表结构（唯一一份）。
--
-- 谁会执行它：
--   1. docker compose 首次创建 MySQL 数据卷时，容器入口脚本在 fairdrop 库上执行（挂载为 10-schema.sql）。
--   2. mvn test 时，Spring 在 fairdrop_test 库上先删表、再执行本文件。
--   改了表结构之后，开发库要 docker compose down -v 再 up 才会重建（入口脚本只在空数据卷上执行）。
--
-- 约定：
--   1. 表名统一加 fd_ 前缀。user 是 MySQL 关键字、drop 是保留字，加前缀免得每条 SQL 都写反引号。
--   2. 时间列都是业务时区（Asia/Shanghai，+08:00）的 DATETIME(3)。应用侧用 LocalDateTime + 统一的 Clock，
--      MySQL 容器的 default-time-zone 也是 +08:00，所以 CURRENT_TIMESTAMP 和应用写入的时间是同一口径。
--   3. 不建外键：按架构约定，每张表只归一个模块读写，别的模块要数据调这个模块提供的方法；建了外键，库就把两个模块绑在一起了。
--      关联完整性由应用保证。这个项目不做分库分表；按 user_id 查的表保留 user_id 打头的索引（现在是 fd_registration 的 idx_registration_user）。
--   4. 主键都用 MySQL 自增（BIGINT AUTO_INCREMENT，实体上是 MyBatis-Plus 的 IdType.AUTO），不换分布式 ID。
--      用户 id 是稠密的自增编号，登记去重直接拿它当 Redis BitMap 的偏移量。
--      自增 id 能被猜出数量和顺序，以后对外、不能被猜的编号（订单号、核销码）另外生成，不拿主键充当（计划中）。

SET NAMES utf8mb4;
```

`--` 开头的是 SQL 的注释。开头先写这个文件会被谁执行：compose 第一次建 MySQL 时执行一次，2.9 节就会用到；跑测试时在测试库 `fairdrop_test` 上执行，等第一次写测试时再配。第 3 条不建外键，2.7 节讲；括号里的 `idx_registration_user` 是参考项目后来给我的登记列表加的索引，这门课的登记表没有加，你的文件里可以不写这半句。第 4 条主键的约定下面讲，里面的 BitMap 是第 12 章登记去重用的。最后一行 `SET NAMES utf8mb4` 告诉 MySQL，这个文件用 utf8mb4 编码，后面注释和 `COMMENT` 里的中文才不会变成乱码。utf8mb4 是 MySQL 里完整的 UTF-8，emoji 也存得下。

几条约定逐条看：

**表名加 `fd_` 前缀。** `drop` 是 MySQL 的保留字，不能直接当表名。在 MySQL 里试一下：

```bash
docker exec fairdrop-mysql-1 mysql -ufairdrop -pfairdrop fairdrop_test -e "CREATE TABLE drop (id BIGINT PRIMARY KEY);"
```

```text
mysql: [Warning] Using a password on the command line interface can be insecure.
ERROR 1064 (42000) at line 1: You have an error in your SQL syntax; check the manual that corresponds to your MySQL server version for the right syntax to use near 'drop (id BIGINT PRIMARY KEY)' at line 1
```

`fairdrop_test` 是 compose 顺手建的测试库，在这里试不影响开发库。1064 是语法错误：MySQL 把 `drop` 当成了删表的那个 `DROP`。用反引号写成 `` `drop` `` 能建，但以后每条 SQL 都得记得加。`user` 是关键字，没被 MySQL 保留，能直接当表名，但读的人容易和 MySQL 自己的 `mysql.user` 表搞混。统一加 `fd_` 前缀，这两个问题都没了。

**时间用 `DATETIME(3)`。** `DATETIME` 存一个日期加时间，括号里的 3 表示精确到毫秒，比如 `2026-12-01 10:00:00.123`。登记的受理时间要精确到毫秒，截止前最后一秒里进来的登记，才分得清谁先谁后。时区在 2.8 节讲。

**主键用自增的 `BIGINT`。** 每张表都有一列 `id`，写成 `id BIGINT NOT NULL AUTO_INCREMENT`，再加 `PRIMARY KEY (id)`：

- **主键**唯一标识一行，不能重复，不能为空。InnoDB（MySQL 默认的存储引擎）按主键的顺序存数据，按主键查最快；
- `AUTO_INCREMENT` 表示插入时不用给 id，MySQL 自动给一个比之前都大的数；
- `BIGINT` 是 8 字节整数。`INT` 最大是 2147483647，登记这种表数据多了有可能不够用，`BIGINT` 大得多。

自增最简单，但有两个问题：id 是连着往上涨的，别人能猜出你有多少用户、多少订单；以后把一张表拆到几个库里，各个库各自自增，id 会重复。第一个问题，约定 4 最后一行说了，对外、不能被猜的编号另外生成，不拿主键充当：订单号在第 15 章，核销码在第 17 章。第二个问题只有把表拆到几个库里才会碰到，这门课不做分库分表，主键一直用自增，面试被问到怎么答，见第五节。

**不建外键**，2.7 节讲。

### 2.3 用户表

接着写用户表：

`src/main/resources/db/schema.sql`

```sql
CREATE TABLE IF NOT EXISTS fd_user (
    id                    BIGINT          NOT NULL AUTO_INCREMENT,
    phone                 CHAR(11)        NOT NULL COMMENT '手机号，登录账号',
    nickname              VARCHAR(32)     NOT NULL,
    role                  VARCHAR(16)     NOT NULL DEFAULT 'USER' COMMENT 'USER / ADMIN',
    real_name_hash        CHAR(64)        NULL COMMENT '实名信息的 HMAC-SHA256（十六进制），明文不落库；NULL 表示未实名',
    real_name_verified_at DATETIME(3)     NULL COMMENT '完成实名的时间',
    created_at            DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at            DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_user_phone (phone),
    -- 一个证件只能绑一个账号，这是「一人一签」的身份基础；MySQL 的唯一索引允许多个 NULL
    UNIQUE KEY uk_user_real_name_hash (real_name_hash),
    CONSTRAINT chk_user_role CHECK (role IN ('USER', 'ADMIN'))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '用户';
```

先说这段 SQL 里第一次出现的写法：

- `CREATE TABLE IF NOT EXISTS`：表不存在才建，已经有了就跳过，同一个文件执行两遍不会报错；
- `NOT NULL` 表示这一列必须有值；`NULL` 表示可以空着；
- `DEFAULT` 是不给值时用的默认值；
- `COMMENT '...'` 是写给人看的列说明，存在表结构里，`SHOW CREATE TABLE` 能看到；
- `UNIQUE KEY 名字 (列)` 是**唯一索引**：这一列的值不能重复。`uk_` 是唯一索引名字的前缀，后面普通索引用 `idx_`；
- `CONSTRAINT 名字 CHECK (条件)` 是 **CHECK 约束**：写进来的每一行都要满足这个条件，不满足 MySQL 拒绝写入；
- 最后一行的 `ENGINE = InnoDB` 指定存储引擎，`DEFAULT CHARSET = utf8mb4` 指定这张表的字符集。

再看每一列为什么这样定：

- `phone CHAR(11)`：手机号固定 11 位，用定长的 `CHAR`。它是登录账号，加了唯一索引 `uk_user_phone`，一个手机号只能注册一个用户；
- `nickname VARCHAR(32)`：`VARCHAR(32)` 是最多 32 个字符的变长字符串，存多长占多长。昵称注册时随机生成；
- `role VARCHAR(16)`：角色，默认 `'USER'`。只能是 USER 或 ADMIN，靠 `chk_user_role` 这个 CHECK 约束保证，写个 STAFF 进去会被拒绝（第三节试）。用 `VARCHAR` 加 CHECK、不用 MySQL 的 `ENUM` 类型，是因为以后加一种角色只要改 CHECK 的条件，不用改列的类型；
- `real_name_hash CHAR(64)`：实名信息不存明文，只存它的 HMAC-SHA256。HMAC 是带密钥的哈希，结果是 32 个字节，写成十六进制正好 64 个字符，所以用 `CHAR(64)`。为什么要带密钥，第 09 章讲。它可以是 NULL，NULL 表示还没实名；
- `uk_user_real_name_hash`：同一个证件算出来的哈希一样，唯一索引保证一个证件只能绑一个账号，这就是第 03 章说的「一证一号」；
- `created_at`、`updated_at`：每张表都有这两列。`DEFAULT CURRENT_TIMESTAMP(3)` 表示插入时 MySQL 自动填上当前时间；`updated_at` 还多一句 `ON UPDATE CURRENT_TIMESTAMP(3)`，每次更新这一行，MySQL 自动刷新它。Java 代码不用管这两列。

<callout kind="question" title="没实名的人 real_name_hash 都是 NULL，唯一索引不会让他们互相冲突吗">
不会。MySQL 的唯一索引允许多个 NULL，NULL 表示没有值，两个没有值不算重复。第三节插入两个没实名的用户，两行都能插进去。所以「一证一号」只约束实名了的人，没实名的人有多少个都行。
</callout>

### 2.4 门店表

门店表的每一列、每个 CHECK 约束，第 06 章写门店接口之前会逐个过一遍，这里先把它写进文件：

`src/main/resources/db/schema.sql`

```sql
CREATE TABLE IF NOT EXISTS fd_store (
    id         BIGINT          NOT NULL AUTO_INCREMENT,
    name       VARCHAR(64)     NOT NULL COMMENT '门店名称',
    x          DOUBLE          NOT NULL COMMENT '经度',
    y          DOUBLE          NOT NULL COMMENT '纬度',
    address    VARCHAR(255)    NOT NULL,
    open_time  TIME            NOT NULL COMMENT '每日营业开始',
    close_time TIME            NOT NULL COMMENT '每日营业结束（不支持跨零点营业）',
    -- 门店只停用、不删除：后续章节的提货预约和核销记录按 store_id 引用门店，又没有外键，删掉之后这些记录就查不到门店了
    enabled    BOOLEAN         NOT NULL DEFAULT TRUE COMMENT '是否启用；停用的门店不出现在用户端门店列表',
    created_at DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_store_name (name),
    -- 范围与 Redis GEO 一致，后续章节把门店写进 GEO 时不会被拒
    CONSTRAINT chk_store_x CHECK (x BETWEEN -180 AND 180),
    CONSTRAINT chk_store_y CHECK (y BETWEEN -85.05112878 AND 85.05112878),
    CONSTRAINT chk_store_hours CHECK (open_time < close_time)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '提货门店';
```

`DOUBLE` 是浮点数，存经纬度；`TIME` 只存时分秒，存每天的营业时间；`BOOLEAN` 存是或否。这张表要先记住两点：

- 门店名不能重复，靠唯一索引 `uk_store_name`；
- 门店只停用、不删除，`enabled` 就是停用的开关。理由和下面 2.7 节不建外键有关，第 06 章细讲。

### 2.5 发售和款式

发售表：

`src/main/resources/db/schema.sql`

```sql
-- 发售。status 只记生命周期，不记「登记中 / 已截止」：
-- 是否在登记期由服务端时钟和 opens_at / closes_at 现算，不靠定时任务去翻状态，
-- 这样不会出现「定时任务晚跑了几秒，截止后还能登记」这类问题。
CREATE TABLE IF NOT EXISTS fd_drop (
    id                     BIGINT          NOT NULL AUTO_INCREMENT,
    title                  VARCHAR(128)    NOT NULL COMMENT '标题',
    skin                   VARCHAR(32)     NOT NULL COMMENT '外壳：trendy-toy / concert / campus',
    opens_at               DATETIME(3)     NOT NULL COMMENT '开放登记时间',
    closes_at              DATETIME(3)     NOT NULL COMMENT '登记截止时间（不含）',
    draw_at                DATETIME(3)     NOT NULL COMMENT '抽签时间',
    payment_window_minutes INT             NOT NULL COMMENT '中签后的付款窗口（分钟），超时递补',
    status                 VARCHAR(16)     NOT NULL DEFAULT 'DRAFT' COMMENT 'DRAFT / PUBLISHED / DRAWN / CANCELLED',
    created_at             DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at             DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    KEY idx_drop_status_opens (status, opens_at),
    CONSTRAINT chk_drop_window CHECK (opens_at < closes_at),
    CONSTRAINT chk_drop_draw CHECK (closes_at <= draw_at),
    CONSTRAINT chk_drop_payment CHECK (payment_window_minutes BETWEEN 1 AND 1440),
    CONSTRAINT chk_drop_status CHECK (status IN ('DRAFT', 'PUBLISHED', 'DRAWN', 'CANCELLED'))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '发售';
```

先看 `status`。一场发售在管理员手里要经过这几种状态：

| status | 什么意思 | 怎么变过来 | 在哪一章 |
|---|---|---|---|
| DRAFT | 草稿，用户看不到 | 新建的发售默认就是草稿 | 第 07 章 |
| PUBLISHED | 已发布 | 管理员发布草稿 | 第 07 章 |
| DRAWN | 已抽签 | 抽签结果公布以后 | 第 14 章 |
| CANCELLED | 已取消 | 管理员取消草稿或已发布的发售 | 第 07 章 |

这几种状态都是有人或者有流程明确去改的，叫**生命周期**。注意这里没有「登记中」「已截止」：一场已发布的发售到了 `opens_at` 就开始登记，到了 `closes_at` 就截止，这两个阶段完全由时间决定。

![上面一个框是存在库里的 status，写着 PUBLISHED；下面一根时间轴，被开放时间和截止时间两个刻度分成三段：未开始、登记中、已截止，登记中那一段用强调色；时间轴下面写着按现在的时间现算、不存。](../figures/04-status-phase.png)

*库里只存 PUBLISHED；未开始、登记中、已截止由现在的时间和 opens_at、closes_at 算出来。*

假如把「登记中」「已截止」也存成状态，就得有一个定时任务，到点去把状态改掉。定时任务晚跑几秒，截止以后这几秒里还能登记，状态和时间就对不上了。每次用的时候拿现在的时间和 `opens_at`、`closes_at` 比一下，结果永远和时间一致。第 07 章会把这个规则写成 `DropPhase` 枚举和 `Drop.phaseAt` 方法。

其他几列：

- `closes_at` 的注释写着「不含」：现在的时间正好等于 `closes_at` 时，已经截止了。开放是 `opens_at <= 现在`，截止是 `现在 >= closes_at`，每个用到截止时间的地方都按这个算；
- 三个 CHECK 约束把时间的先后关系定死了：`chk_drop_window` 要求开放早于截止，`chk_drop_draw` 要求截止不晚于抽签；`payment_window_minutes` 是中签后的付款窗口，只能在 1 到 1440 分钟之间，也就是最长一天；
- `draw_at` 和 `payment_window_minutes` 现在只存不用，第 14、15 章才用到；
- `skin` 记这场发售属于哪个外壳，比如 `trendy-toy`，第 05 章讲外壳；
- `KEY idx_drop_status_opens (status, opens_at)` 是一个普通索引，`KEY` 不带 `UNIQUE`，值可以重复。它由两列组成，叫**联合索引**，先按 `status` 排，`status` 一样的再按 `opens_at` 排。用户端的发售列表要查「已发布的，按开放时间排」，正好用得上。

再写款式表：

`src/main/resources/db/schema.sql`

```sql
CREATE TABLE IF NOT EXISTS fd_drop_sku (
    id          BIGINT          NOT NULL AUTO_INCREMENT,
    drop_id     BIGINT          NOT NULL,
    name        VARCHAR(64)     NOT NULL COMMENT '款式名',
    total_quota INT             NOT NULL COMMENT '总名额',
    created_at  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_drop_sku_name (drop_id, name),
    CONSTRAINT chk_drop_sku_quota CHECK (total_quota > 0)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '发售款式';
```

- `drop_id` 记这个款式属于哪场发售；
- `uk_drop_sku_name (drop_id, name)` 是两列一起唯一：同一场发售里款式名不能重复，不同发售里可以有同名的款式；
- `total_quota` 是这个款式的总名额，抽签时这个款式抽出几个人，就看它。`chk_drop_sku_quota` 要求它大于 0。

### 2.6 登记表

最后是登记表，「一人一签」就落在这里：

`src/main/resources/db/schema.sql`

```sql
-- 登记。accepted_at 是服务端受理时间，created_at 是落库时间：
-- 后续章节改成「受理 → MQ → 批量落库」后两者会不同，判断「是否截止前登记」只看 accepted_at。
CREATE TABLE IF NOT EXISTS fd_registration (
    id          BIGINT          NOT NULL AUTO_INCREMENT,
    drop_id     BIGINT          NOT NULL,
    user_id     BIGINT          NOT NULL,
    sku_id      BIGINT          NOT NULL,
    accepted_at DATETIME(3)     NOT NULL COMMENT '受理时间（服务端时钟）',
    created_at  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '落库时间',
    PRIMARY KEY (id),
    -- 一场发售一人只能登记一次；Redis 去重丢了位，这里是最终兜底
    UNIQUE KEY uk_registration_drop_user (drop_id, user_id),
    KEY idx_registration_drop_sku (drop_id, sku_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '登记';
```

**唯一索引。** `uk_registration_drop_user (drop_id, user_id)` 保证同一场发售、同一个用户只能有一行。你可能会想，插入之前先查一下这个人登记过没有，没有再插，不就行了？同一个人的两次请求同时到的时候，这样挡不住。组件里用两个连接交替执行，先看没有唯一索引的表：[两边都查到没有、都插入](#widget:04-unique?path=nouk&step=4)，[最后表里两行](#widget:04-unique?path=nouk&step=end)。换成有唯一索引的表，查的结果一样，[第二次插入直接报错](#widget:04-unique?path=uk&step=4)。

:::widget widgets/04-unique.html height=620

所以登记时不先查，直接插入。插入撞上唯一索引，说明这个人登记过，这时再查一次库里这一行，用查到的结果给用户一个友好的提示：款式一样，告诉用户已经登记过；款式不一样，告诉用户登记的是哪个款式、不能更换。第 10 章就是这么写的。保证一人一签的是唯一索引，第 12 章在前面加了 Redis 挡掉绝大部分重复请求，最后兜底的还是它。

**两个时间。** `accepted_at` 是受理时间：服务端收下这次登记、判断它没过截止的那一刻。`created_at` 是这一行写进库的时间，MySQL 自动填。第 10 章的第一版登记收下就写库，两列之间只差一次写库的时间，再加上应用和 MySQL 两边时钟的差。第 10 章 2.10 节在一台机器上跑过，紧挨着截止的几条登记，按受理时间算在截止前，按写库时间算在截止后。第 12 章改成先收下、再经消息队列排队凑一批写库，两个时间就可能差出几秒。一条登记在截止前一秒被受理，排队到截止以后才写进库，它算不算截止前的登记？

![一根时间轴，从左到右依次是受理、截止、写进库三个刻度；受理的刻度下面写 accepted_at，用强调色；写进库的刻度下面写 created_at；受理和写进库之间写着中间可能要排队、凑一批。](../figures/04-two-times.png)

*受理在截止前、写进库在截止后的登记，照样算截止前的。判断只看 accepted_at。*

算。用户在截止前提交、系统也收下了，就该算数。所以 `accepted_at` 由应用填，不用默认值；所有判断「是不是截止前登记的」的地方，都只看 `accepted_at`。

另外两点：

- 登记表没有 `updated_at`：一行写进去以后就不再改；
- `idx_registration_drop_sku (drop_id, sku_id)` 是给按款式统计、以后按款式抽签用的。

### 2.7 为什么不建外键

**外键**是表上的另一种约束。比如在登记表上写：

```sql
FOREIGN KEY (drop_id) REFERENCES fd_drop (id)
```

意思是登记表里的 `drop_id` 必须是 `fd_drop` 里存在的某个 `id`：插一条不存在的发售的登记，MySQL 拒绝；删一场还有人登记的发售，MySQL 也拒绝。这样数据之间的对应关系由数据库保证。

这个项目的五张表一个外键都没建。第三节会往空表里插一条 `drop_id = 1`、`user_id = 1` 的登记，那时候库里既没有 1 号发售，也没有 1 号用户，照样插得进去。

不建外键，很多公司的规范里就是这么定的。阿里巴巴 Java 开发手册的 MySQL 部分把它列成强制：不用外键和级联，外键的概念在应用层解决。手册给的理由是，外键和级联更新适合单机、低并发，不适合分布式、高并发的集群；级联更新是强阻塞，有数据库更新风暴的风险；外键还会拖慢插入。

这个项目还有一条自己的理由。代码按业务分成几个模块，往后定的规矩是每张表只归一个模块，只有这个模块读写它，别的模块要数据，就调这个模块提供的方法。登记表归登记模块，发售表归发售模块，要是在登记表上建一个指向发售表的外键，登记模块每写一行，库都要替它去查一次发售模块的表，两个模块在库里就绑在了一起。

当初定不建外键，也是想给分库分表留一条路：外键只能指向同一个库里的表，表拆到几个库以后，外键都得删掉。这门课最后没做分库分表，这一条现在用不上了。

数据之间的对应关系改由应用保证：

- 登记之前先确认发售存在、款式属于这场发售（第 10 章）；
- 门店只停用、不删除，发售只能取消、不能删除。以后的预约、订单记着 `store_id`、`drop_id`，被引用的那一行永远还在。

### 2.8 时间和时区

表里的时间都是 `DATETIME(3)`。`DATETIME` 不带时区，存的就是写进去的那串数字：应用写入 `2026-12-01 10:00:00`，存的就是它，读出来还是它。所以写进去的时候，大家必须说好按哪个时区。这个项目定的是**业务时区 Asia/Shanghai**，也就是北京时间，比 UTC 早 8 小时，写成 `+08:00`。

时间从两个地方写进库：

- **应用写的**，比如 `opens_at`、`accepted_at`。应用里所有「现在」都来自同一个时钟，时区在配置里固定为 Asia/Shanghai，不跟着部署的机器变。这个时钟第 05 章写；
- **MySQL 填的**，比如 `created_at` 的 `CURRENT_TIMESTAMP(3)`。它取的是 MySQL 当前会话的时区，所以 compose 启动 MySQL 时加了 `--default-time-zone=+08:00`（2.9 节的 compose 文件里能看到）。

两边都是 +08:00，同一行里应用写的时间和 MySQL 填的时间才能放在一起比。看一下 MySQL 现在的时区：

```bash
docker exec fairdrop-mysql-1 mysql -t -ufairdrop -pfairdrop fairdrop -e "SELECT @@global.time_zone, @@session.time_zone, NOW(3);"
```

```text
+--------------------+---------------------+-------------------------+
| @@global.time_zone | @@session.time_zone | NOW(3)                  |
+--------------------+---------------------+-------------------------+
| +08:00             | +08:00              | 2026-11-29 14:03:33.391 |
+--------------------+---------------------+-------------------------+
```

`-t` 让 mysql 把结果画成表格，`docker exec` 不加它时输出是用制表符隔开的。`@@global.time_zone` 是 MySQL 的默认时区，`@@session.time_zone` 是这一次连接的时区，`NOW(3)` 是现在的时间，精确到毫秒，应该和你电脑上的时间一样。下面的输出里都省掉了第一行的密码警告。

把这次连接的时区改成 UTC，再看现在的时间：

```bash
docker exec fairdrop-mysql-1 mysql -t -ufairdrop -pfairdrop fairdrop -e "SET time_zone = '+00:00'; SELECT @@session.time_zone, NOW(3);"
```

```text
+---------------------+-------------------------+
| @@session.time_zone | NOW(3)                  |
+---------------------+-------------------------+
| +00:00              | 2026-11-29 06:03:45.720 |
+---------------------+-------------------------+
```

早了 8 小时。MySQL 的官方镜像不设时区时用的就是 UTC，漏了 `--default-time-zone=+08:00`，`created_at` 就会比应用写的时间早 8 小时，第 06 章的常见错误里有这一条。

### 2.9 用自己的建表脚本重建 MySQL

把 2.2 到 2.6 节的几段按顺序写进 `schema.sql`，这个文件就写完了。接下来让 MySQL 按它建表。

到现在为止，compose 一直是在参考项目的目录里起的，MySQL 建表用的是参考项目的 `schema.sql`。从这一章起改成在你自己的工程里起：把参考项目根目录下的 `docker-compose.yml` 和整个 `docker/` 目录复制到你的工程根目录。看一下 compose 文件里 MySQL 那一段：

`docker-compose.yml`

```yaml
  mysql:
    image: mysql:8.4.13
    environment:
      MYSQL_ROOT_PASSWORD: fairdrop-root
      MYSQL_DATABASE: fairdrop
      MYSQL_USER: fairdrop
      MYSQL_PASSWORD: fairdrop
      TZ: Asia/Shanghai
    command:
      - --character-set-server=utf8mb4
      - --collation-server=utf8mb4_0900_ai_ci
      - --default-time-zone=+08:00
      - --skip-name-resolve
      # ...
      - --innodb-buffer-pool-size=256M
      - --performance-schema=OFF
    ports:
      - "127.0.0.1:13306:3306"
    volumes:
      - mysql-data:/var/lib/mysql
      # 入口脚本按文件名顺序执行，只在数据卷为空时执行一次
      - ./docker/mysql/init/00-databases.sql:/docker-entrypoint-initdb.d/00-databases.sql:ro
      - ./src/main/resources/db/schema.sql:/docker-entrypoint-initdb.d/10-schema.sql:ro
    healthcheck:
      # 走 TCP：初始化阶段的临时实例关了网络，这样初始化完成前不会误报健康
      test: ["CMD", "mysqladmin", "ping", "-h", "127.0.0.1", "-ufairdrop", "-pfairdrop", "--silent"]
      interval: 5s
      timeout: 3s
      retries: 30
      start_period: 20s
    mem_limit: 768m
```

- `image` 是用哪个镜像，冒号后面是版本号；
- `environment` 里是 MySQL 镜像认得的环境变量：root 密码，启动时建好的库 `fairdrop`，账号 `fairdrop` 和它的密码；`TZ` 是容器的系统时区；
- `command` 是给 MySQL 的启动参数：字符集 utf8mb4，默认时区 +08:00；`--skip-name-resolve` 让 MySQL 不去反查连进来的机器叫什么名字；`# ...` 下面两项和最后的 `mem_limit` 是限制内存用的；
- `ports` 把容器里的 3306 端口映射到你电脑上的 `127.0.0.1:13306`，所以本机连 MySQL 用 13306；
- `volumes` 的第一行 `mysql-data:/var/lib/mysql` 把 MySQL 的数据目录放在一个叫 `mysql-data` 的**数据卷**里，容器删了重建，数据还在；
- 后两行把两个 SQL 文件挂进容器的 `/docker-entrypoint-initdb.d/`。MySQL 镜像第一次启动、发现数据卷是空的，会按文件名顺序执行这个目录下的脚本：先 `00-databases.sql` 建测试库，再 `10-schema.sql`，也就是你的 `schema.sql`。路径 `./src/main/resources/db/schema.sql` 是相对 compose 文件算的，文件复制到你的工程以后，指的就是你自己的 `schema.sql`；
- `healthcheck` 每 5 秒用 `mysqladmin ping` 试一次，试通了 compose 才把这个容器标成健康，下面 `up` 加的 `--wait` 等的就是它。

在你的工程根目录下，先检查一下 compose 文件：

```bash
docker compose config -q
```

`config` 会读 compose 文件，把变量都替换好再打印出来，`-q` 表示不打印，只检查。没有任何输出就说明文件没写错。

数据卷里已经有参考项目建的表和第 02、03 章留下的数据，建表脚本不会再执行。要让 MySQL 按你的 `schema.sql` 重新建，得把数据卷删掉：

```bash
docker compose down -v
docker compose up -d --wait
```

`down` 停掉并删除 compose 起的容器，`-v` 连数据卷一起删，**库里的数据全部清空**，包括前两章登录的用户和登记，这里是有意的。compose 按 `docker-compose.yml` 里的 `name: fairdrop` 认项目，所以虽然这些容器是在参考项目的目录里起的，在你的目录里执行 `down` 也能把它们删掉。`down` 打印的是 5 个容器逐个停止、删除，然后 4 个数据卷和一个网络被删除；`up` 打印的是 5 个容器创建、启动，最后都是 Healthy。

进 MySQL 看，就是第一节那五张表：

```bash
docker exec fairdrop-mysql-1 mysql -t -ufairdrop -pfairdrop fairdrop -e "SHOW TABLES;"
```

```text
+--------------------+
| Tables_in_fairdrop |
+--------------------+
| fd_drop            |
| fd_drop_sku        |
| fd_registration    |
| fd_store           |
| fd_user            |
+--------------------+
```

用户表是空的：

```bash
docker exec fairdrop-mysql-1 mysql -t -ufairdrop -pfairdrop fairdrop -e "SELECT COUNT(*) FROM fd_user;"
```

```text
+----------+
| COUNT(*) |
+----------+
|        0 |
+----------+
```

以后改了 `schema.sql`，都要这样 `down -v` 再 `up` 一次才会生效。参考项目连的也是这个库：以后启动参考项目对照时，它在 dev profile 下会检查示例数据，门店表是空的就插 4 家示例门店，再补上管理员和一场登记中的发售。

## 三、跑起来验证

在 MySQL 里把这一章的设计逐条试一遍。先看登记表的结构：

```bash
docker exec fairdrop-mysql-1 mysql -t -ufairdrop -pfairdrop fairdrop -e "DESC fd_registration;"
```

```text
+-------------+-------------+------+-----+----------------------+-------------------+
| Field       | Type        | Null | Key | Default              | Extra             |
+-------------+-------------+------+-----+----------------------+-------------------+
| id          | bigint      | NO   | PRI | NULL                 | auto_increment    |
| drop_id     | bigint      | NO   | MUL | NULL                 |                   |
| user_id     | bigint      | NO   |     | NULL                 |                   |
| sku_id      | bigint      | NO   |     | NULL                 |                   |
| accepted_at | datetime(3) | NO   |     | NULL                 |                   |
| created_at  | datetime(3) | NO   |     | CURRENT_TIMESTAMP(3) | DEFAULT_GENERATED |
+-------------+-------------+------+-----+----------------------+-------------------+
```

`DESC` 列出每一列的类型、能不能为空、默认值。`Key` 一列里，`PRI` 是主键；`drop_id` 标的是 `MUL`，它是两个联合索引的第一列，这一列自己的值可以重复。`user_id` 是联合索引的第二列，这里不标。

插一条登记：1 号发售，1 号用户，选 1 号款式：

```bash
docker exec fairdrop-mysql-1 mysql -t -ufairdrop -pfairdrop fairdrop -e "INSERT INTO fd_registration (drop_id, user_id, sku_id, accepted_at) VALUES (1, 1, 1, '2026-11-29 14:00:00.123');"
```

没有输出，就是插进去了。同一个人、同一场发售再插一条，换成 2 号款式：

<callout kind="predict" title="同一个人在同一场发售再插一条登记，会怎样">
- [ ] 插进去了，表里两行
- [ ] 插进去了，覆盖掉原来那一行的款式
- [x] 被拒绝，报唯一索引冲突
</callout>

```bash
docker exec fairdrop-mysql-1 mysql -t -ufairdrop -pfairdrop fairdrop -e "INSERT INTO fd_registration (drop_id, user_id, sku_id, accepted_at) VALUES (1, 1, 2, '2026-11-29 14:00:01.456');"
```

```text
ERROR 1062 (23000) at line 1: Duplicate entry '1-1' for key 'fd_registration.uk_registration_drop_user'
```

1062 是重复键：`(drop_id, user_id)` 这一对值 `1-1` 已经有了。同一个人登记另一场发售是可以的：

```bash
docker exec fairdrop-mysql-1 mysql -t -ufairdrop -pfairdrop fairdrop -e "INSERT INTO fd_registration (drop_id, user_id, sku_id, accepted_at) VALUES (2, 1, 3, '2026-11-29 14:00:02.789');"
docker exec fairdrop-mysql-1 mysql -t -ufairdrop -pfairdrop fairdrop -e "SELECT id, drop_id, user_id, sku_id, accepted_at, created_at FROM fd_registration;"
```

```text
+----+---------+---------+--------+-------------------------+-------------------------+
| id | drop_id | user_id | sku_id | accepted_at             | created_at              |
+----+---------+---------+--------+-------------------------+-------------------------+
|  1 |       1 |       1 |      1 | 2026-11-29 14:00:00.123 | 2026-11-29 14:03:45.172 |
|  3 |       2 |       1 |      3 | 2026-11-29 14:00:02.789 | 2026-11-29 14:03:45.305 |
+----+---------+---------+--------+-------------------------+-------------------------+
```

这张结果里有三处值得看：

- 被拒绝的那一条没写进去，表里两行；
- id 是 1 和 3，没有 2。被拒绝的那次插入已经领走了自增的 2，失败了也不还。自增 id 只保证越来越大，不保证连续；
- `accepted_at` 是插入时给的，`created_at` 是 MySQL 填的执行时间，两个互不相干；你看到的 `created_at` 是你自己执行的时间。另外，库里根本没有 1 号、2 号发售，也没有 1 号用户，这两行照样插进去了，因为没有外键。

再试 CHECK 约束和可以为空的唯一索引。插两个没实名的用户，再插一个角色写成 STAFF 的：

```bash
docker exec fairdrop-mysql-1 mysql -t -ufairdrop -pfairdrop fairdrop -e "INSERT INTO fd_user (phone, nickname) VALUES ('13900040001', '用户_a'), ('13900040002', '用户_b');"
docker exec fairdrop-mysql-1 mysql -t -ufairdrop -pfairdrop fairdrop -e "INSERT INTO fd_user (phone, nickname, role) VALUES ('13900040003', '用户_c', 'STAFF');"
```

```text
ERROR 3819 (HY000) at line 1: Check constraint 'chk_user_role' is violated.
```

第一条没有输出，两个 `real_name_hash` 都是 NULL 的用户都插进去了；第二条违反了 `chk_user_role`，3819 是 CHECK 约束不满足。再插一场截止早于开放的发售：

```bash
docker exec fairdrop-mysql-1 mysql -t -ufairdrop -pfairdrop fairdrop -e "INSERT INTO fd_drop (title, skin, opens_at, closes_at, draw_at, payment_window_minutes) VALUES ('测试发售', 'trendy-toy', '2026-12-01 10:00:00', '2026-12-01 09:00:00', '2026-12-02 10:00:00', 30);"
```

```text
ERROR 3819 (HY000) at line 1: Check constraint 'chk_drop_window' is violated.
```

截止改成 12 点就能插进去，`status` 没给，用的是默认值 DRAFT：

```bash
docker exec fairdrop-mysql-1 mysql -t -ufairdrop -pfairdrop fairdrop -e "INSERT INTO fd_drop (title, skin, opens_at, closes_at, draw_at, payment_window_minutes) VALUES ('测试发售', 'trendy-toy', '2026-12-01 10:00:00', '2026-12-01 12:00:00', '2026-12-02 10:00:00', 30);"
docker exec fairdrop-mysql-1 mysql -t -ufairdrop -pfairdrop fairdrop -e "SELECT id, title, status, opens_at, closes_at FROM fd_drop;"
```

```text
+----+--------------+--------+-------------------------+-------------------------+
| id | title        | status | opens_at                | closes_at               |
+----+--------------+--------+-------------------------+-------------------------+
|  1 | 测试发售 | DRAFT  | 2026-12-01 10:00:00.000 | 2026-12-01 12:00:00.000 |
+----+--------------+--------+-------------------------+-------------------------+
```

`title` 那一列的竖线没对齐，是 mysql 按字节数算中文宽度造成的，内容没问题。`opens_at` 写的是 `10:00:00`，存下来补齐了毫秒 `.000`。

试完把这几行删掉，后面各章从空表开始：

```bash
docker exec fairdrop-mysql-1 mysql -ufairdrop -pfairdrop fairdrop -e "TRUNCATE TABLE fd_registration; TRUNCATE TABLE fd_user; TRUNCATE TABLE fd_drop;"
```

`TRUNCATE TABLE` 清空整张表，自增 id 也从 1 重新开始。输出只有那一行密码警告。

## 四、常见错误

### 4.1 改了 schema.sql 库里的表没变

比如给某张表加了一列，重启应用以后报这一列不存在，进 MySQL `DESC` 也看不到它。原因是建表脚本只在数据卷为空的时候执行一次，之后改了 `schema.sql`，MySQL 不会再执行。两种改法：不要库里的数据，就在工程目录下 `docker compose down -v` 再 `docker compose up -d --wait`；想留着数据，就自己写一条 `ALTER TABLE` 把这一列补上，第 06 章 4.3 节有例子。

### 4.2 down -v 再 up 以后库里一张表都没有

`SHOW TABLES` 是空的，或者应用启动报表不存在。先看 compose 文件和 `schema.sql` 是不是都在工程根目录、路径对不对：`volumes` 里的 `./src/main/resources/db/schema.sql` 是相对 compose 文件算的。用 Colima 的话，再看工程是不是放在了家目录外面，Colima 默认只把家目录共享给虚拟机，见第 02 章 4.6 节。

### 4.3 建表报 ERROR 1064 near 'drop'

表名或列名用了 MySQL 的保留字，比如 `drop`、`order`、`group`。MySQL 把它们当成了 SQL 的关键字，语法就错了。改个名字，或者加上前缀；实在要用，用反引号括起来。

### 4.4 插入报 ERROR 3819 Check constraint is violated

报错里带着约束的名字，比如 `chk_drop_window`，去 `schema.sql` 里找这个名字，看是哪个条件没满足。从接口进来的数据，应该在写库之前就被参数校验挡住，回 400 告诉调用方哪里不对；走到 3819，用户看到的是 500。第 06、07 章写接口时会在请求对象上加同样的校验。

### 4.5 自增 id 不连续

表里的 id 是 1、3、4，中间少了 2，但没人删过数据。插入失败（撞了唯一索引、违反了 CHECK）或者事务回滚，已经领走的自增值不会还回去。这是正常的，代码里不要假设 id 是连续的，比如用「最大 id」当总数。

### 4.6 SELECT NOW() 和电脑上的时间差 8 小时

MySQL 没有按 +08:00 跑。用 2.8 节的命令看 `@@global.time_zone`，是 `SYSTEM` 或者 `+00:00` 的话，检查 compose 文件 MySQL 的 `command` 里有没有 `--default-time-zone=+08:00`，加上以后 `docker compose up -d --wait` 重建容器。已经写进去的时间不会自己改过来，第 06 章 4.10 节有详细的说明。

## 五、面试会怎么问

**问：你们的表为什么不建外键？**

答：一是很多公司的规范就不让建，比如阿里巴巴 Java 开发手册把它列成强制，理由是外键和级联更新适合单机低并发，不适合分布式、高并发的集群，级联更新是强阻塞，外键还会拖慢插入。二是我们按模块划分表，每张表只归一个模块读写，建了外键，登记模块每写一行，库都要去查发售模块的表。当初还想给分库分表留路，后来分库分表没做。数据的对应关系由应用保证：登记前确认发售存在、款式属于这场发售；门店只停用不删除，发售只取消不删除，被引用的行永远在。代价是数据库不再替你兜底，应用有 bug 时可能写进对不上的数据，所以这几条检查都要有测试。

**问：一人一签在数据库里怎么保证？为什么不在插入前先查一下？**

答：登记表上有 `(drop_id, user_id)` 的唯一索引，同一个人同一场发售第二次插入会报 1062。先查后插挡不住并发：同一个人的两次请求同时到，两边都查到没有，两边都插入，就有两行。我在 MySQL 里用两个连接交替执行验证过，没有唯一索引时两行都写进去了，有唯一索引时第二次插入被拒绝。所以登记时不先查，直接插入，撞上唯一索引以后再查一次这个人的那一行，用它给用户一个友好的提示；兜底的是唯一索引。

**问：发售的「登记中」「已截止」为什么不存成状态？**

答：这两个阶段完全由时间决定。存成状态就要有定时任务到点去改，定时任务晚跑几秒，截止以后的这几秒里还能登记。库里的 status 只记 DRAFT、PUBLISHED、DRAWN、CANCELLED 这种要人或流程明确推进的生命周期，阶段由现在的时间和开放、截止时间现算，永远和时间一致。截止时间是不含的，`现在 >= closes_at` 就算截止，所有地方都按这一条算。

**问：主键为什么用自增？有什么问题？**

答：自增最简单，数据库自己生成，不用额外的服务。问题有两个：id 连着涨，别人能猜出业务量，也能顺着 id 去试别人的数据；以后分库分表，各个库各自自增会重复。第一个问题，订单号我另外生成了一个外人推不出顺序和数量的号。分库分表这个项目没做，真要拆库，id 就得换成在应用里生成、全局唯一的，比如雪花算法。

下一章：[架构设计](05-architecture.md)
