# 模块 payment-core：中签订单、模拟支付、回调、超时关单与退款

> **第四版把这个模块并入 payment，说明由 Claude 重写，不要照这份做。** 见 `docs/handoff/2026-11-30-plan-v4.md`。

- 依赖（必须已经合进 main）：draw-web, ids
- 对应课程章节：第 15 章 中签支付与递补（付款和关单部分）
- 需求编号：PAY-1, PAY-2, PAY-3, PAY-4
- 规模：L

## 任务说明

## 通用约束
- 仓库在 ~/code/fairdrop。从最新的 main 拉分支 feat/payment-core，做完 rebase 到 main，在本地合并，不推送。不改 course/ 下任何文件；README、docs 冲突时以 main 上的新内容为底；改了标题要 grep course/ 里的链接并在 CHANGELOG 列出。
- 整台机器只有一套 compose（项目名、端口固定，只有独立的 docker-compose 命令）；跑测试、起应用之前先拿 compose 锁。
- Maven：make test MVN_ARGS='-s ~/.cache/fairdrop-maven/settings.xml'，路径只在命令行里用。
- 代码、文档、提交信息里不能出现公司名、公司邮箱、内网源、本机绝对路径、密钥；模拟渠道的签名密钥在 dev 的默认值只能是明显的演示值。
- 测试不访问外网。
- 改表：schema.sql 写最终形态，交 db/migrations/ 下可重复执行的迁移文件，新表按依赖顺序加进 test-drop-tables.sql；对已有表只做加法，沿用 docs/database.md 第 1 节约定。
- 前端照 web/ 现有写法，不放假数据和占位页面（模拟收银台页面上标明是模拟渠道）；Playwright 走查补新页面，重截受影响的截图。
- 文档中文、句子平实，不写金句，不写「不是 A，而是 B」这类对照句；没测过的数不写。
- 开工先跑 make test、make web-test 记基线；交付前 make test、make web-test、npm run e2e 全过。更新 requirements.md 状态、database.md、architecture.md、design.md、api.md、testing.md、frontend.md、CHANGELOG.md。README「中签支付与递补」等 backfill 合并后再挪。

## 先读
- docs/requirements.md 4.5、5.3、PAY-1 到 PAY-4、第 8 节待定 3、4、9；docs/database.md 4.3、4.4、2.4、第 3 节；docs/architecture.md 7.3、8.1–8.3。
- 代码：draw 包（fd_draw_result、DrawRunner、DropConfigSnapshot）、ids 模块的 IdGenerator、OrderNoCodec；registration/broker/BrokerConfirmPublisher.java、RegistrationBrokerConfig.java。

## 范围
中签发订单、价格、模拟支付渠道和回调、超时关单（写 outbox 事件）、关单后到账退款、主动查询、我的订单、管理端订单页。递补（outbox 的投递和消费、候补游标）在 backfill 模块；先到先得的订单在 fcfs 模块。

## 关键设计决定
- 发订单：draw PUBLISHED 之后 OrderIssuer 定时扫「已 PUBLISHED、订单没发完」的 draw（重启安全），给每个中签者插 fd_slot_assignment（round 0，slot_no 按名次 1..K）和 fd_order（source DRAW，expire_at = NOW(3) + payment_window_minutes），幂等靠 uk_slot_round 和 uk_order_assignment。fd_order.id 由 IdGenerator.next(userId) 生成（表里不自增），order_no 由 OrderNoCodec 生成；fd_payment、fd_refund 的 id 同样带订单所属分片的基因。
- 价格：fd_drop_sku 加 price_cents INT NOT NULL DEFAULT 0 CHECK ≥ 0；DropForm、DropView 加可选的 priceCents，不传为 0（第 07 章的请求照样能用）；配置快照 schemaVersion 加一，加上价格。金额为 0 的订单发订单时直接 PAID，不建支付。
- 到期规则（写死，写进 design.md）：判到期统一用 MySQL 的 NOW(3)。建支付要求订单 PENDING_PAYMENT 且 NOW(3) < expire_at，否则 409 ORDER_NOT_PAYABLE；回调入账的 UPDATE 带 status = PENDING_PAYMENT AND expire_at > NOW(3)；不满足的一律退款。代价：到期前一刻付款、回调晚到的人会被退款；模拟渠道在建支付时记下 expire_at，过了就拒绝「支付成功」，以减少这种情况。
- 关单（待定 9 的决定：扫描，不用延迟消息）：OrderTimeoutCloser 每秒（可配，bench 可调到 100ms）按 idx_order_status_expire 取 status = PENDING_PAYMENT AND expire_at <= NOW(3) 的前 500 条，逐条在事务里条件关单，同一事务写 fd_outbox（event_type BACKFILL，event_key = drop:bucket:slot:下一轮）。理由写进 design.md：付款窗口每场不同（1–1440 分钟），classic 队列按消息设 TTL 会被队头挡住；延迟插件不在现在的镜像里；要关的单数等于中签人数，扫描本身就是兜底对账。closeOne(orderId) 单独暴露，测试直接调。本模块只写 outbox，投递和消费在 backfill 模块；backfill 合并之前 outbox 行停在 NEW，CHANGELOG 写明。
- 模拟渠道 MOCK（payment/mock/ 包）：POST /api/orders/{orderNo}/payments 建支付，返回 paymentNo；前端模拟收银台点「模拟支付成功」调 POST /api/mock-channel/payments/{paymentNo}/succeed（只在 dev、test、bench profile 注册）；模拟渠道异步回调 POST /api/payments/callbacks/mock（@PublicApi），带 HMAC-SHA256 签名头，回调体有 paymentNo、channelTxnId、amountCents、paidAt。支持参数：回调延迟毫秒、重复次数、指定到达的 MySQL 时间点（bench 用）。验签失败 401，不改状态。
- 回调处理：同一事务里先 UPDATE fd_payment SET status = SUCCEEDED … WHERE payment_no = ? AND status = CREATED，0 行说明处理过，直接回成功；1 行再按上面的到期规则更新 fd_order；0 行（已关单、已到期、或已被别的支付付过）就插 fd_refund（PAID_AFTER_CLOSE、PAID_AFTER_EXPIRE 或 DUPLICATE_PAYMENT）。金额和订单对不上时记 MANUAL 对账、不入账。RefundWorker 调模拟渠道退款、改 SUCCEEDED，失败退避重试。
- 主动查询：支付建了超过 N 秒还是 CREATED 的，PaymentQueryJob 向模拟渠道查一次（回调丢了的兜底）。
- 待定 4（已付款没来提）留给 pickup 模块。
- database.md 4.4 第 5 步（「插入到期关单事件」）改成扫描关单的写法。

## 表
- database.md 4.3 的 fd_order（id 不自增）、fd_payment、fd_refund（reason 取值加 PAID_AFTER_EXPIRE）、fd_outbox，4.4 的 fd_slot_assignment；fd_drop_sku.price_cents。fd_order 和 fd_outbox 归本模块所有，后面的模块只加 source 和 event_type 的取值。

## 接口和鉴权
- 用户：GET /api/orders/me、GET /api/orders/{orderNo}（只能看自己的）、POST /api/orders/{orderNo}/payments。
- 回调：POST /api/payments/callbacks/mock（公开，验签）。
- 管理端：GET /api/admin/drops/{id}/orders（按状态计数、分页）。
- 「我的登记」列表加 orderStatus（可空，再加一条按 user_id 查订单的 SQL，SQL 条数断言改成 5 条）。

## 前端
- 用户端：/me/orders 我的订单、订单详情和付款页（倒计时按服务端时间，到期后按钮不可用）、dev 下的模拟收银台页；中签结果里有「去付款」。管理端：发售详情里加订单页（状态计数、列表）。

## 不做
- 真实支付渠道、分账、发票；延迟消息；部分退款；递补。

## 测试
- 回调和关单的竞态不依赖定时任务：建订单时 expire_at = NOW(3) − 1ms，用 CountDownLatch 同时调 closer.closeOne(id) 和回调处理，重复 200 次，每次订单只有一个终态、回调那笔一定退款；再用 expire_at = NOW(3) + 50ms 做一组，到期前到达的回调入账、关单 0 行。关单后回调 → 退款；同一回调 10 次 → 入账 1 次；一张订单两笔支付都成功 → 第二笔退款；验签失败 401；过了 expire_at 建支付 409；金额 0 的订单直接 PAID；OrderIssuer 重复触发不多发；关单事务里 outbox 行和订单状态一起提交、一起回滚。

## 验收标准

- 抽签公布后每个中签者有一张 PENDING_PAYMENT 订单和一条 round 0 分配，重复触发不多发；order_no 是 FD 加置换后的编码
- 回调和关单并发的集成测试（不依赖定时任务）200 次里每次只有一个生效，没有既 PAID 又关单的订单，也没有 paid_at ≥ expire_at 的 PAID 订单
- 关单后到账、到期后到账、同一订单两笔支付都自动生成退款记录并最终 SUCCEEDED
- 同一回调 10 次只入账 1 次；验签失败不改任何状态
- 关单和 outbox 事件同一事务
- 第 07 章的建草稿请求不带价格照样能用（price_cents 默认 0）
- 我的订单、付款页、模拟收银台、管理端订单页可用，Playwright 走查通过

## 要交付的压测或演练脚本（构建阶段只跑冒烟，不出正式数字）

不单独写压测脚本；到期边界演练 bench/payment-race.sh 在 backfill 模块写（要递补链路齐了才能跑）。

## 对已有表和接口的改动

fd_drop_sku 加 price_cents INT NOT NULL DEFAULT 0（DropForm、DropView 加可选 priceCents，旧请求不受影响）；配置快照 schemaVersion 加一（加价格，旧发售哈希不重算）。新表 fd_order（id 由应用生成）、fd_payment、fd_refund、fd_outbox、fd_slot_assignment（database.md 4.3、4.4）。「我的登记」列表加 orderStatus（加法）。requirements 待定 9 改成已决定；database.md 4.4 第 5 步改写。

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
