# payment 改动交接

## 表与接口

迁移 `0004-payment.sql` 给款式加 `price_cents`。订单、支付、退款分别在 `fd_order`、`fd_payment`、`fd_refund`。关单消息写 `fd_outbox`，发单批次、候补进度和释放记录写 `fd_order_issue`、`fd_backfill_cursor`、`fd_slot_release`。每张抽签订单自己记录桶、名额、轮次及名次。四列对先到先得订单均为空。

用户接口覆盖我的订单、详情、建支付和放弃。模拟渠道使用签名回调，模拟收银台只在 dev、test、bench 注册。管理端查询订单和递补并可重发单条 outbox。详细路径和错误码见 [API 文档](../../api.md)。前端接入支付页面时要保存整组款式的价格。

## 用到的模式

| 模式 | 类 | 原因 |
|---|---|---|
| 状态迁移规则表 | OrderStatus、RefundRule | 用状态和数据库时间表达能否入账、关单以及钱应退往哪里 |
| 适配器 | PaymentChannel、MockPaymentChannel | 建支付、查账、退款可以共用业务流程 |
| Outbox | OrderClosingService、OutboxRelayService | 关单和递补事件同事务。等消息确认在事务外 |
| 仓储 | OrderRepository、PaymentRepository、BackfillRepository、OutboxRepository 及 JDBC 实现 | 条件写、锁的顺序与索引查询均在基础设施层 |
| 扩展点 | WaitlistLookup、PaymentWaitlistLookup、PendingOrderSource | draw 批量取候补结束状态，payment 可读取先到先得尚在生成的订单 |
| 领域事件 | OrderClosed、SlotReleased | 先到先得可以在提交前记录自己要返还的库存，释放方无需依赖下游 |

## 第 7、14、15 章涉及的行为

1. 第 7 章的旧草稿请求省略价格即可，默认免费。价格由 drop 的表单随款式整组写入，使草稿一次保存即可完整发布。
2. 第 14 章新发布的 v2 快照对款式价格也做承诺。v1 继续按原文复算，支付扫描只给它写发单标记，避免历史中签者凭空多出免费订单。
3. 第 15 章按到期索引扫描。每场付款时限不同，classic 队列逐条 TTL 会被队头挡住。回调和扫描用 MySQL 的 NOW(3) 判边界。
4. 递补截止取发单时间加 72 小时，可配置。等待信标导致的晚公布不会占用这段时间。递补消息按取到游标锁后的处理时间判断截止。
5. 免费订单落库即已付，省去无金额的收款流程。
6. 未中签者已在候补中，客服只需查位次。放弃或超时后，一个人一场一单的约束仍生效，先到先得也不能再次购买。递补遇到已有这场订单的候选人时推进游标跳过。
7. 同一名额同一轮的消息可能被再次确认。游标锁、轮次唯一索引和释放记录保证每个名额只走一次。判完截止还需要等在途递补提交，先到先得才能取得完整的已购人群。

## 验证与提交

后端用例、Python 复算、迁移与本地支付演练的结果见本模块 PR。`bench/payment-race.sh --smoke` 使用 200 个名额、300 个登记；正式三轮数字留给统一窗口。课程引用实现时可按 `git log --grep='payment：'` 找对应提交。
