# 模块 shard-route：登记表、订单表分库分表：路由、按发售查询合并、抽签冻结逐分片读

> **第四版砍掉了这个模块（分库分表），不要照这份做。** 见 `docs/handoff/2026-11-30-plan-v4.md`。

- 依赖（必须已经合进 main）：draw-core, backfill, fcfs, pickup, ids
- 对应课程章节：第 18 章 分布式 ID 与分库分表（分片部分）
- 需求编号：SHARD-1（新编号：登记表、订单表按 user_id 分片）, SHARD-2（新编号：不带分片键的按发售查询）
- 规模：L

## 任务说明

## 通用约束
- 仓库在 ~/code/fairdrop。从最新的 main 拉分支 feat/shard-route，做完 rebase 到 main，在本地合并，不推送。不改 course/ 下任何文件；README、docs 冲突时以 main 上的新内容为底；改了标题要 grep course/ 里的链接并在 CHANGELOG 列出。
- 整台机器只有一套 compose（项目名、端口固定，只有独立的 docker-compose 命令），compose 固定 6GiB，不加 MySQL 容器；跑测试、起应用之前先拿 compose 锁。
- Maven：make test MVN_ARGS='-s ~/.cache/fairdrop-maven/settings.xml'，路径只在命令行里用。新依赖写精确版本，只从 Maven Central 取。
- 代码、文档、提交信息里不能出现公司名、公司邮箱、内网源、本机绝对路径、密钥。
- 测试不访问外网。
- 前端照 web/ 现有写法；Playwright 走查补新页面。
- 文档中文、句子平实，不写金句，不写「不是 A，而是 B」这类对照句；没测过的数不写。
- 开工先跑 make test、make web-test 记基线；交付前 make test、make web-test、npm run e2e 全过，另跑 make test-sharded。更新 requirements.md（补 SHARD-1、SHARD-2）、database.md（第 3 节分库分表一段）、architecture.md、design.md、api.md、testing.md、frontend.md、CHANGELOG.md。README「分布式 ID 与分库分表」等 shard-migrate 合并后再挪。

## 先读
- docs/database.md 第 1 节（为什么不建外键）、第 3 节、2.5、4.3、4.4；docs/requirements.md 4.4 最后一条（分片抽签）；docs/design.md 登记链路里按发售的查询（countByDrop、findAllByDrop）；ids 模块合并后的 design.md（IdGenerator、ShardRouter、OrderNoCodec）。
- 代码：registration/RegistrationMapper.java、RegistrationWriter.java、RegistrationVerifyRecovery.java、readiness/DrawReadinessService.java、syncdb/*；draw 包的 EntrySource；payment、backfill、fcfs、pickup 里访问 fd_order 的地方；docker/mysql/init/00-databases.sql；bench/prepare.sh。

## 范围
登记表和订单表按 user_id 分片（只在 sharded profile 打开）、按发售查询的逐分片合并、抽签冻结逐分片读、test-sharded、管理端分片卡片。迁移工具和等价性压测在 shard-migrate。

## 关键设计决定
- 形态：同一个 MySQL 实例里两个分片库，每库 4 张表 fd_registration_0..3、fd_order_0..3，一共 8 片；路由用 ids 模块的 ShardRouter（库 = user_id mod 2，表 = (user_id div 2) mod 4），同一个 user_id 的登记和订单在同一片。库名：dev fairdrop_s0、fairdrop_s1；test fairdrop_test_s0、fairdrop_test_s1；bench fairdrop_bench_s0、fairdrop_bench_s1。其余表留在原来的库。
- 事务（关键）：关单加 outbox、回调加退款、递补六步、核销加 FULFILLED 这些「同一事务」里，订单在分片库、outbox、支付、分配、预约在主库。为了让一个本地事务覆盖两边：所有库在同一个 MySQL 实例上，只用一个物理 DataSource、一条连接，分片表用带库名的表名访问（fairdrop_s1.fd_order_2），主库表照旧。design.md 写明这是演示环境的简化，换成多个实例以后要改成每片一份 outbox，或者用 XA。
- 选型：先做 spike，用 ShardingSphere-JDBC 5.5.x 验证五件事：(1) Spring Boot 3.5 + MyBatis-Plus 3.5.18.1 能启动；(2) 多行 INSERT … ON DUPLICATE KEY UPDATE user_id = user_id 按行拆到不同分片；(3) 按 user_id 的单片查询；(4) 按 drop_id 的广播查询；(5) 一个事务里写分片订单和主库 outbox，中途抛异常两边都回滚。五件都通就用它；任何一件不通就手写路由：一个 Repository 层按 ShardRouter 拼出带库名的表名（业务代码里不出现表名后缀和库名），仍是一个 DataSource。spike 的命令和结论写进 design.md；简历技术栈按结论写。
- 新库怎么建：docker/mysql/init 只在空数据卷上执行。加 make shard-db（docker exec 以 root 执行 CREATE DATABASE IF NOT EXISTS 和授权，可重复执行），bench/prepare.sh、make test-sharded 启动前都调；建表用 db/schema-sharded.sql（fd_registration_n、fd_order_n，id 由应用生成、不自增）。
- 开关：sharded profile 打开分片；dev、test、bench 默认不分片，表结构和 schema.sql 完全一样（第 04 章不受影响）。
- 登记 id：sharded profile 下 fd_registration 的 id 由 IdGenerator.next(userId) 生成；默认 profile 仍自增。去重 BitMap 的偏移量是 user_id，不受影响。
- 唯一约束：(drop_id, user_id) 唯一索引在分片内仍然成立（同一 user 同一片）；uk_order_assignment 也在分片内成立（一个分配属于一个用户）。design.md 写明这两条为什么够用。
- 不带分片键的查询（SHARD-2）：开抽前检查的 countByDrop、退出核对模式的 findAllByDrop、管理端按发售的订单列表、FCFS 对账、按 order_no 查订单（反解 id → 基因 → 分片），全部逐分片查再合并。管理端分页按每片取前 page × size 再归并，深翻页慢，写进已知的不足。
- 抽签：draw 的 EntrySource 换成逐分片流式读，在内存里按 entry_ref 排序后批量写进 fd_draw_entry（按发售存，不分片）；打分照旧读 fd_draw_entry。fd_draw_entry、fd_draw_result 按发售存的理由写进 design.md：冻结后只读、一场只批量写一次；另一种做法（也按 user_id 分片、读时按桶归并）和它的代价一起写。100 万条以上要外部排序，写进已知的不足。requirements 4.4 和以前的「各分片取 Top-K 再归并」说法改成「冻结时逐分片读取合并」。
- 三种确认模式、核对模式、开抽前检查、抽签、付款、递补、先到先得、提货在分片下都要能跑。

## 接口
- 外部接口不变。管理端加 GET /api/admin/drops/{id}/shards（每片的登记数、订单数，只在 sharded profile 有数据，否则返回未分片）。

## 前端
- 管理端发售详情加「数据分片」卡片，显示每片行数（未分片时显示单库）。

## 不做
- 用户表分片；在线扩容；双写和 binlog 同步；跨实例事务；迁移工具（shard-migrate）。

## 测试
- 默认 profile 跑全量测试，schema.sql 不变；make test-sharded 用 test,sharded 跑登记（三种确认模式）、核对模式、开抽前检查、抽签、付款、递补、先到先得、提货的集成测试子集。spike 第 5 项写成正式测试：关单事务中途抛异常，分片订单和主库 outbox 都回滚。同一 user 的登记和订单在同一片；按 order_no 能定位分片。TestStateReset 和 test-drop-tables 覆盖分片库的表。

## 验收标准

- spike 五项（含跨分片库和主库的同一事务回滚）的结论和命令写进 design.md，选型有依据
- sharded profile 下登记（三种确认模式）、核对模式、开抽前检查、抽签、付款、递补、先到先得、提货的集成测试子集通过；默认 profile 全量测试通过，schema.sql 没变
- 关单、回调、递补、核销在分片下仍是一个本地事务，回滚测试通过
- 同一 user 的登记和订单在同一片；按 order_id、order_no 能直接定位分片
- 抽签冻结逐分片读取，打分读 fd_draw_entry，design.md 写明 fd_draw_entry 按发售存的理由
- make shard-db 可重复执行；db/schema-sharded.sql 存在
- 管理端分片卡片可用

## 要交付的压测或演练脚本（构建阶段只跑冒烟，不出正式数字）

不单独出数字；分片和不分片的相对代价、迁移等价性在 shard-migrate 模块的脚本里测。

## 对已有表和接口的改动

默认 schema.sql 不变（第 04 章不受影响）。新增 db/schema-sharded.sql（fd_registration_0..3、fd_order_0..3，id 不自增）和分片库（dev、test、bench 各两套），make shard-db 负责建库授权，make test-sharded。新 profile sharded；新管理接口 GET /api/admin/drops/{id}/shards。之后改 fd_registration、fd_order 列的模块都要同时改 schema-sharded.sql。

## 这个模块要支撑的简历条目

最后统一压测时要靠这里的脚本测出下面的指标。脚本和数据口径要能直接测出它们。

### alt-shard

- 草稿：【备选，替换第 5 或第 6 条】分布式 ID 与分库分表：登记表、订单表按 user_id 分 {2} 库 {8} 表，雪花 ID 带分片基因，订单号用带密钥的 Feistel 置换生成，看不出顺序和单量，还能反解出所在分片；按发售的查询逐分片合并，冻结抽签名单时逐分片流式读取；迁移工具按 id 区间复制、可重跑，按行哈希校验。{10} 万行迁移用时 {t} 秒，分片后登记 P99 是不分片的 {a}–{b} 倍。
- 指标：(1) 迁移用时 = MigrationRunner 从开始复制到校验通过的秒数，3 次取范围；(2) 分片代价 = BROKER_CONFIRM 并发 200 登记，分片和不分片同轮配对的 P99 比值，3 轮取最小到最大。迁移后冻结名单 entries.csv 哈希相同、注入差异全部检出是必须成立的前提，只进话术。
- 怎么测：w1 的 shard 块：bench/shard-draw-equivalence.sh 3 次（单表造 10 万条登记 → 迁移 → 校验 → 分片下重新冻结到 bench 专用轮次 → 比 entries.csv 哈希、用同一随机数复算比 results.csv）；bench/run-mode-matrix.sh --profile sharded：BROKER_CONFIRM 并发 200，分片、不分片交替各 3 次。结果在 bench/results/w1/shard/。
- 脚本：bench/shard-draw-equivalence.sh、bench/migrate-check.sh（shard-migrate 模块）；run-mode-matrix.sh 的 --profile sharded
- 面试官会追问：
  - 两个库在同一个 MySQL 实例里，分库有什么用？——答：路由按库名，换实例只改数据源配置；同实例让分片表和主库表能在一个本地事务里，换实例后要改成每片一份 outbox 或 XA，照实说
  - 抽签名单又合回一张表，分片白分了？——答：冻结后只读、一场只批量写一次，按发售存；也可以按 user_id 分片、读时按桶归并，取舍在 design.md
  - 雪花 ID 时钟回拨怎么办？机器号怎么防重复？——答：回拨 5ms 以内等，超过拒绝发号；机器号启动时在 Redis 里占号并续租
  - 订单号为什么不用雪花 ID 直接展示？——答：雪花 ID 能看出时间和量，Feistel 置换一一对应还能反解
  - 深翻页怎么办？——答：每片取前 page×size 再归并，深翻页慢，写进已知的不足
