# 模块 backfill：递补：本地消息表投递、候补游标、递补截止，以及到期边界演练

> **第四版把这个模块并入 payment，说明由 Claude 重写，不要照这份做。** 见 `docs/handoff/2026-11-30-plan-v4.md`。

- 依赖（必须已经合进 main）：payment-core
- 对应课程章节：第 15 章 中签支付与递补（递补部分）
- 需求编号：BACK-1, BACK-2, BACK-3
- 规模：M

## 任务说明

## 通用约束
- 仓库在 ~/code/fairdrop。从最新的 main 拉分支 feat/backfill，做完 rebase 到 main，在本地合并，不推送。不改 course/ 下任何文件；README、docs 冲突时以 main 上的新内容为底；改了标题要 grep course/ 里的链接并在 CHANGELOG 列出。
- 整台机器只有一套 compose（项目名、端口固定，只有独立的 docker-compose 命令）；跑测试、起应用、跑压测之前先拿 compose 锁。
- Maven：make test MVN_ARGS='-s ~/.cache/fairdrop-maven/settings.xml'，路径只在命令行里用。
- 代码、文档、提交信息里不能出现公司名、公司邮箱、内网源、本机绝对路径、密钥。
- 测试不访问外网。
- 改表：schema.sql 写最终形态，交可重复执行的迁移文件，新表加进 test-drop-tables.sql；新队列名登记进 TestStateReset 的测试队列清单。
- 压测脚本只在 bench profile 上跑，用 bench/lib.sh 的 bench_begin、bench_end，在 bench/window.sh 里加 payment 块，在 bench/resume-metrics.yaml 里登记 pay-backfill 的指标；构建阶段只冒烟。
- 前端照 web/ 现有写法；Playwright 走查补新页面。
- 文档中文、句子平实，不写金句，不写「不是 A，而是 B」这类对照句；没测过的数不写。
- 开工先跑 make test、make web-test 记基线；交付前 make test、make web-test、npm run e2e 全过。更新 README「功能」（「中签支付与递补」挪到「已实现」）、requirements.md 状态、database.md、architecture.md、design.md、api.md、testing.md、frontend.md、benchmark.md、CHANGELOG.md。

## 先读
- docs/requirements.md BACK-1 到 BACK-3、待定 3；docs/database.md 4.4（六步）；payment-core 合并后的 design.md 付款一节；代码 payment 包（OrderTimeoutCloser、fd_outbox）、registration/broker/BrokerConfirmPublisher.java、RegistrationBrokerConfig.java。

## 范围
OutboxRelay、递补队列和消费者、候补游标、递补截止和名额作废、管理端递补记录和重发接口、到期边界演练和审计脚本。

## 关键设计决定
- OutboxRelay 每 200ms 取 NEW，经 publisher confirm 发到新的持久化队列 fairdrop.backfill（带死信，bench 下名字带 .bench），确认后改 SENT；发了没来得及改状态会重发，消费端吸收。
- BackfillConsumer 按 database.md 4.4 的六步在一个事务里做：锁 fd_backfill_cursor 这一行（行锁串行化同一个桶的递补）→ 判递补截止 → 取下一个名次 → 插 fd_slot_assignment（轮次 + 1），撞 uk_slot_round 说明处理过了，回滚并 ack → 插新订单（重新计时，id 用 IdGenerator.next(userId)）→ 游标前移。
- 候补游标 fd_backfill_cursor：OrderIssuer 发订单时初始化（next_rank = 名额 + 1），本模块补上这一步。
- 待定 3 的决定：fd_drop 加 backfill_deadline（可空，空时按 draw_at + 72 小时，配置项）；过了截止或候补用完，名额作废（游标记 exhausted_at，管理端可见作废名额数）。
- 递补的订单同样受到期规则约束，关单后继续递补。

## 表
- database.md 4.4 的 fd_backfill_cursor；fd_drop.backfill_deadline DATETIME(3) NULL。

## 接口
- 管理端：GET /api/admin/drops/{id}/backfill（每个名额的轮次历史、作废名额）、POST /api/admin/outbox/{id}/replay（bench 和运维用，重发一条事件）。

## 前端
- 管理端发售详情加递补记录页。用户端候补用户收到递补订单后在「我的订单」里看到。

## 测试
- 递补事件重复投递 3 次 → 一张订单；递补顺序和名次一致；候补用完、过了递补截止 → 作废；OutboxRelay 在确认回来后、改 SENT 前抛异常 → 重发，消费端吸收；两个消费者并发处理同一个桶的两个事件，名次不重复。

## 压测脚本
- bench/payment-race.sh：先查一次 MySQL 的 NOW(3)，按 MySQL 时间安排一切。bench 接口造一场已抽签的发售（N 个中签，付款窗口 1 分钟，backfill_deadline = 开始后 3 分钟）；模拟渠道把回调安排在 expire_at 前后 200ms 内均匀到达、每个重复 3 次；关单扫描间隔 100ms；递补消息经 replay 接口每条重复 3 次；模拟渠道对递补订单不付款。结束条件：outbox 没有 NEW、所有订单到终态、游标都已作废或用完（写进脚本，超时判失败）。
- bench/audit_payment.py：7 项 SQL 检查——(1) 同一订单既 PAID 又有 closed_at；(2) 成功支付落在非 PAID 订单上、或不是这张订单第一笔成功支付，却没有退款记录；(3) 同一 (drop, bucket, slot, round) 多于一条分配或一张订单；(4) 每个桶 PAID + PENDING_PAYMENT 超过名额；(5) 每个桶递补分配的名次不是严格递增；(6) 同一 channel_txn_id 多于一笔 SUCCEEDED；(7) PAID 订单 paid_at ≥ expire_at。另按 MySQL 时间输出到期前、到期后到达的回调各多少，两者都大于 0 这一次才有效（脚本输出 valid=true/false）。
- 冒烟 N=200 跑一次；window.sh 加 payment 块（3 次），resume-metrics.yaml 登记 7 项 all-zero 和 valid all-true。

## 验收标准

- OutboxRelay 发了没改状态会重发，消费端幂等
- 递补事件重复投递只产生一张订单；递补按名次顺序；候补用完和过了递补截止都作废名额
- 同一个桶的并发递补名次不重复
- bench/payment-race.sh 按 MySQL 时间安排回调，有明确的结束条件；audit_payment.py 输出 7 项检查和有效性
- 冒烟（N=200）7 项都是 0 且有效，接进 window.sh 的 payment 块
- README「中签支付与递补」挪到「已实现」

## 要交付的压测或演练脚本（构建阶段只跑冒烟，不出正式数字）

bench/payment-race.sh 造回调和关单在到期边界前后到达、回调和递补消息重复的场景；bench/audit_payment.py 输出 7 项不变量的违例数和到期前后回调的数量。构建阶段 N=200 冒烟。

## 对已有表和接口的改动

fd_drop 加 backfill_deadline DATETIME(3) NULL。新表 fd_backfill_cursor（database.md 4.4）。新队列 fairdrop.backfill 及死信。requirements 待定 3 改成已决定。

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
