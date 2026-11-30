# 模块 shard-migrate：单表到分片的迁移工具、等价性和分片代价压测

> **第四版砍掉了这个模块（分库分表），不要照这份做。** 见 `docs/handoff/2026-11-30-plan-v4.md`。

- 依赖（必须已经合进 main）：shard-route
- 对应课程章节：第 18 章 分布式 ID 与分库分表（迁移部分）
- 需求编号：SHARD-3（新编号：单表到分片的迁移和校验）
- 规模：M

## 任务说明

## 通用约束
- 仓库在 ~/code/fairdrop。从最新的 main 拉分支 feat/shard-migrate，做完 rebase 到 main，在本地合并，不推送。不改 course/ 下任何文件；README、docs 冲突时以 main 上的新内容为底；改了标题要 grep course/ 里的链接并在 CHANGELOG 列出。
- 整台机器只有一套 compose（项目名、端口固定，只有独立的 docker-compose 命令）；跑测试、起应用、跑压测之前先拿 compose 锁。
- Maven：make test MVN_ARGS='-s ~/.cache/fairdrop-maven/settings.xml'，路径只在命令行里用。
- 代码、文档、提交信息里不能出现公司名、公司邮箱、内网源、本机绝对路径、密钥。
- 测试不访问外网。
- 压测脚本只在 bench profile 上跑，用 bench/lib.sh 的 bench_begin、bench_end，在 bench/window.sh 里加 shard 块，在 bench/resume-metrics.yaml 里登记 alt-shard 的指标；构建阶段只冒烟。
- 文档中文、句子平实，不写金句，不写「不是 A，而是 B」这类对照句；没测过的数不写。
- 开工先跑 make test 和 make test-sharded 记基线；交付前 make test、make test-sharded、make web-test、npm run e2e 全过。更新 README「功能」（「分布式 ID 与分库分表」挪到「已实现」）、requirements.md（补 SHARD-3）、database.md、design.md、testing.md、benchmark.md、CHANGELOG.md。

## 先读
- shard-route 合并后的 design.md 分片一节；docs/database.md 第 3 节；代码 ShardRouter、分片 Repository、draw 包的 EntrySource 和冻结；bench/run-mode-matrix.sh；bench/draw-bench.sh。

## 范围
MigrationRunner、迁移校验、等价性压测、run-mode-matrix 的 --profile sharded。

## 关键设计决定
- MigrationRunner（bench 和运维用的管理接口加命令行入口）四步：建分片表；按 id 区间批量复制到目标分片（INSERT … ON DUPLICATE KEY UPDATE，可重跑）；校验：每场发售在源和目标的行数，以及按 (drop_id, user_id, sku_id, accepted_at) 排序后的 SHA-256 一致；切换配置（演示版在停写窗口里做，不做双写）。每一步记用时。生产上要双写或基于 binlog 的同步，文档写明这里没做。
- 等价性：分数只取决于随机数和 entry_ref，所以单表和分片结果相同在数学上是必然的；这个测试的用途是证明迁移和逐分片读取没有丢行、没有改行，不当简历数字。做法：单表 bench 库上一场发售正常抽签（round 1）→ 迁移 → 切 sharded → 用 bench 专用接口把同一场发售重新冻结到 round_no 99（只写 fd_draw_entry，不承诺、不取随机数）→ 导出 round 99 的 entries.csv，和 round 1 的 SHA-256 比；再用 round 1 的随机数对 round 99 的名单跑 verify_draw.py 的打分，结果和 round 1 的 results.csv 比。
- 校验能发现问题：测试里在目标分片删一行、改一行的 accepted_at、多插一行，校验都要报出来。

## 测试
- 迁移可重跑（跑两次结果相同）；三类注入差异都被校验发现；切换后 sharded profile 下能继续登记和开抽；round 99 重新冻结只在 bench profile 可用。

## 压测脚本
- bench/shard-draw-equivalence.sh：单表造 10 万条登记、抽签、迁移（记用时）、校验、重新冻结、比哈希、复算。
- bench/migrate-check.sh：注入三类差异各一次，统计校验检出数（只进话术和测试）。
- bench/run-mode-matrix.sh 支持 --profile sharded：BROKER_CONFIRM 并发 200，分片和不分片同轮配对交替。
- 冒烟：1 万条跑一次等价性，矩阵 1 万人 1 轮。window.sh 加 shard 块（等价性 3 次、分片代价 3 轮），resume-metrics.yaml 登记迁移用时和 P99 比值。

## 验收标准

- MigrationRunner 可重跑，校验能发现缺行、改行、多行
- 切换后 sharded profile 下能继续登记和开抽
- 同一场发售迁移前后的冻结名单 entries.csv 哈希相同，用同一随机数复算出的结果相同
- run-mode-matrix.sh --profile sharded 能跑
- bench/shard-draw-equivalence.sh、migrate-check.sh 冒烟跑通，接进 window.sh 的 shard 块
- README「分布式 ID 与分库分表」挪到「已实现」

## 要交付的压测或演练脚本（构建阶段只跑冒烟，不出正式数字）

bench/shard-draw-equivalence.sh：迁移用时、迁移后冻结名单和结果是否一致；bench/migrate-check.sh：注入差异的检出；run-mode-matrix.sh --profile sharded：分片和不分片同轮配对的登记 P99 比值。构建阶段 1 万条冒烟。

## 对已有表和接口的改动

表结构不变。新管理接口（bench 和运维）：迁移、校验、round 99 重新冻结（只在 bench profile）。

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
