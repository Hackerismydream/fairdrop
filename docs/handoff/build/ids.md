# 模块 ids：分布式 ID 和不可推算的订单号

> **第四版把这个模块并入 payment，说明由 Claude 重写，不要照这份做。** 见 `docs/handoff/2026-11-30-plan-v4.md`。

- 依赖（必须已经合进 main）：walkfix
- 对应课程章节：第 18 章 分布式 ID 与分库分表（ID 部分）；第 15 章用到订单号
- 需求编号：ID-1（新编号：分布式 ID 和不可推算的订单号）
- 规模：S

## 任务说明

## 通用约束
- 仓库在 ~/code/fairdrop。从最新的 main 拉分支 feat/ids，做完 rebase 到 main，在本地合并，不推送。不改 course/ 下任何文件；docs 冲突时以 main 上的新内容为底。
- 整台机器只有一套 compose；跑测试之前先拿 compose 锁（make 里的 lock 目标）。
- Maven：make test MVN_ARGS='-s ~/.cache/fairdrop-maven/settings.xml'，路径只在命令行里用。
- 代码、文档、提交信息里不能出现公司名、公司邮箱、内网源、本机绝对路径、密钥；Feistel 密钥在 dev 的默认值只能是明显的演示值，其他环境从环境变量读。
- 新的 Redis key 前缀（id:worker:）登记进 TestStateReset 的前缀列表。
- 文档中文、句子平实，不写金句，不写「不是 A，而是 B」这类对照句。
- 开工先跑 make test 记基线；交付前 make test 通过。更新 requirements.md（补 ID-1）、architecture.md、design.md、testing.md、CHANGELOG.md。

## 先读
- docs/database.md 第 1 节、第 3 节（分库分表设想、user_no 那一行）；docs/design.md 登录和鉴权（token 存 Redis 的写法）。

## 范围
雪花 ID 生成器（带分片基因）、机器号占用、分片路由的纯函数、订单号编码。payment-core 从一开始就用它们；shard-route 用路由函数。本模块不建表、不改已有表。

## 关键设计决定
- 雪花：1 位符号 + 41 位毫秒（自定义纪元，写进配置和文档）+ 5 位机器号 + 3 位分片基因 + 14 位序列。design.md 写清可用年限和每毫秒上限。
- 分片路由 ShardRouter（纯函数）：库 = user_id mod 2，表 = (user_id div 2) mod 4，分片号 = 库 × 4 + 表（0–7）。分片基因就是分片号，给 order_id、payment_id 这类按用户归属的 id 用：IdGenerator.next(userId)。这样 fd_payment、fd_refund 这些按 order_id 查的地方能从 id 直接算出订单在哪一片。
- 机器号：配置给候选号段，启动时在 Redis 里 SET id:worker:<n> <实例标识> NX EX 30 占号，每 10 秒续租；占不到换下一个，全部占不到启动失败。续租失败（被别人占了）停止发号并报错。
- 时钟回拨：≤ 5ms 就等；> 5ms 拒绝发号并抛错，记 metric。
- 号段模式不做，取舍写进 design.md（号段要一张表和一次网络往返，这里每个实例发号量小，雪花够用；缺点是依赖时钟）。
- 订单号 OrderNoCodec：order_no = FD + Crockford base32(带密钥的 Feistel 置换(id))。64 位 Feistel，至少 4 轮，轮函数用 HMAC-SHA256 截断；一一对应所以唯一，看不出顺序和量；按 order_no 反置换得到 id，再由基因得到分片。密钥配置项 fairdrop.id.order-no-key。
- 去重 BitMap 的偏移量：fd_user 不分片，id 仍是自增，偏移量不变。database.md 第 3 节「加 user_no」那一行改成「不做」并写原因。

## 测试
- 单元：同一毫秒序列溢出后等下一毫秒；时钟回拨 3ms 等待、10ms 拒绝；两个生成器（不同机器号）各发 100 万个不重复；基因可从 id 取回且等于 ShardRouter 的结果；Feistel 对 100 万个随机 id 编码再解码还原、编码结果不重复；订单号长度固定。
- 集成：两个应用上下文占号不冲突；占号被抢后停止发号。

## 验收标准

- IdGenerator 带分片基因，两个实例不重号，时钟回拨按规则处理
- 机器号在 Redis 里占号续租，冲突时停止发号
- OrderNoCodec 一一对应、可反解出 id 和分片，看不出顺序
- design.md 写明位数分配、可用年限、每毫秒上限、为什么不用号段
- database.md 第 3 节「加 user_no」改成不做并写原因

## 要交付的压测或演练脚本（构建阶段只跑冒烟，不出正式数字）

不新写压测脚本。

## 对已有表和接口的改动

无表结构改动。新增 Redis key id:worker:<n>；新配置 fairdrop.id.*。

## 这个模块要支撑的简历条目

最后统一压测时要靠这里的脚本测出下面的指标。脚本和数据口径要能直接测出它们。

### pay-backfill

- 草稿：中签支付与递补：针对到期那一刻支付回调和超时关单同时到、关单后才到账、同一名额被递补两次，订单状态只用带当前状态和到期条件的 UPDATE 推进，回调验签并按渠道流水号去重，关单和递补事件在同一个本地事务里写进消息表，递补按（名额, 轮次）唯一索引幂等，关单后到账自动退款。{3} 次到期边界演练中（{2000} 单回调集中在到期前后 {200}ms、每单重复 {3} 次），{7} 项对账检查的违例都是 {0}。
- 指标：bench/audit_payment.py 的 7 项 SQL 检查各自的违例数：(1) 同一订单既 PAID 又有 closed_at；(2) 成功支付落在非 PAID 订单上、或不是这张订单第一笔成功支付，却没有退款记录；(3) 同一 (drop, bucket, slot, round) 多于一条分配或一张订单；(4) 每个桶 PAID + PENDING_PAYMENT 超过名额；(5) 每个桶递补分配的名次不是严格递增；(6) 同一 channel_txn_id 多于一笔 SUCCEEDED；(7) PAID 订单的 paid_at ≥ expire_at。有效性门槛：按 MySQL 时间统计，到期前到达和到期后到达的回调都要大于 0，这一次才算数。
- 怎么测：w1 的 payment 块：bench/payment-race.sh 先查 MySQL 的 NOW(3)，按 MySQL 时间造一场已抽签的发售（2000 个中签，付款窗口 1 分钟，递补截止设为开始后 3 分钟），模拟渠道把回调安排在 expire_at 前后 200ms 内均匀到达、每个重复 3 次，关单扫描间隔 100ms，递补消息经 replay 接口每条重复 3 次；等 outbox 排空、所有订单到终态后再审计；跑 3 次。结果在 bench/results/w1/payment/run-<n>/（audit.json、timeline.json）。
- 脚本：bench/payment-race.sh、bench/audit_payment.py（backfill 模块）
- 面试官会追问：
  - 到期后 50ms 到的钱算不算？——答：不算，规则写死：以 MySQL NOW(3) 和 expire_at 比，回调的 UPDATE 带 expire_at > NOW(3)，不满足一律退款；代价是到期前一刻付款、回调晚到的人会被退款，渠道侧收银台在 expire_at 关闭来减少这种情况
  - 为什么关单用扫描，不用延迟消息？——答：付款窗口每场不同，classic 队列按消息设 TTL 会被队头挡住；延迟插件不在镜像里；要关的单数等于中签人数，扫描本身也是兜底对账
  - 回调和关单同时到，怎么保证只有一个生效？——答：两边都是带当前状态的条件更新，行锁串行化，到期条件决定谁能成功
  - 本地消息表发了消息没来得及改状态会怎样？——答：重发，消费端按 uk_slot_round 吸收
  - 候补用完或过了递补截止怎么办？——答：名额作废，管理端可见
  - 渠道回调丢了怎么办？退款失败怎么办？——答：主动查询任务兜底；退款失败退避重试，金额不对进人工对账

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
