# payment-web 交接

## 表与接口

沿用 payment 的表和迁移 0004。浏览器通过本人订单接口和管理端接口读写，HTTP 路径、响应与错误码见 `build/payment.md` 第 16 节。

| 使用方 | 页面与数据 |
|---|---|
| 我的订单、先到先得 | `/me/orders`。受理回执提供 `orderNo, dropId, dropTitle, skuId, skuName, status: 'CREATING', acceptedAt`。落库后链接到 `/orders/:orderNo` |
| 订单详情 | 点击付款时才创建支付单；开发模式按 `cashierPath` 进入收银台。用户明确确认后才提交放弃 |
| 管理端 | `/admin/drops/:id/orders` 查看各状态数量、支付和退款流水；`/admin/drops/:id/backfill` 查看各款式和名额区间 |
| 发售草稿 | 读取每款的 `priceCents` 换成元，保存时取 `Math.round(元 × 100)`。款式整组替换，每次保存都带回价格 |

## 行为与课程

- 第 7 章演示管理员录入 2.30、19.99 元，保存价为 230、1999 分。修改其他字段再次保存也保留价格。
- 第 14 章区分原抽签结果与实际发单。v1 中签没有订单，仍只显示抽签结果；v2 公布后主动复查，在后端扫描发单后补上入口。递补取本人、本场的 BACKFILL 订单与轮次。LOST 的文案归抽签卡。
- 第 15 章演示支付。页面用订单的带偏移量时间校准倒计时，到期即禁用操作。模拟渠道接收成功请求后再查订单，确认 PAID 才显示已付款。免费中签直接显示已付款；放弃中签需确认，下一位候补收到独立订单。
- 第 15 章管理端按 `slotCount` 解释释放记录。起点 2、数量 3 对应名额 2–4。死信数统计整个递补队列，退款卡住数按本场的重试次数超过 10 统计。
- FCFS 的受理回执保留在列表顶部。后端跨页剔除已入库单号，前端按单号再排除当前页实际订单及重复回执。受理中只能查看进度。

## 分层与用到的模式

| 位置 | 职责 |
|---|---|
| `payment/domain/order.ts` | 订单、支付、管理明细的类型及可付款条件。详情、列表和结果卡共享到期判定 |
| `payment/application/orders.ts` | 将先到先得回执和实际订单整理为用户可见的列表 |
| `payment/infrastructure/orderApi.ts` | 适配器将业务请求映射到 #49 的 HTTP 契约，读取响应时记录服务端时钟 |
| `payment/queries.ts` | 装配 HTTP 适配器和 TanStack Query，按会话、场次、单号和页码组织查询及轮询 |
| `payment/interfaces/` | 用户页、管理页、抽签卡的订单入口。会话或路由变化时卸载原来的确认框和支付操作 |

支付状态机、事务 Outbox 和退款策略均由后端执行。前端的写操作只由用户发起，遇到状态冲突重新查询。架构测试检查真实 TypeScript 导入路径，领域和应用规则独立于 HTTP 和组件。

## 抽签结果卡接线

结果组件提供当前发售 ID、本人 `drawResult.outcome`、公示配置的 `schemaVersion` 给 `DrawOrder`。WON 和 WAITLIST 只展示本人、本场的中签或递补订单。尚未发单的 v2 中签每 3 秒复查，候补每 15 秒复查；v1 空页保留原结果。LOST 和 EXCLUDED 沿用结果卡原文，不发订单请求。

## 验证与截图

`make web-test` 包含订单、到期、退款、释放区间以及换账号后旧请求迟到的回归。`bench/payment-web-smoke.sh` 用 dev、bench 后端、固定信标和本地模拟支付跑 Chromium。走查库为 `fairdrop_payment_web`，配套 Redis db 13 和专用队列，定时器只处理本走查的数据。截图路径为 `docs/screenshots/payment-*.png`。运行方式见 `docs/frontend.md`。

截图轮的免费发售 3 显示 2–4 已释放，金额 0 分、状态 PAID。发售 2 实际付款为 PAID，放弃原因为 FORFEIT，递补轮次为 1。草稿 4 改名保存后仍为 230、1999 分。冒烟，不上简历。 同一源码通过 Vitest 117 项，后端基线通过 373 项。

## 提交

分支 `feat/payment-web`，基线为 #49 的合并提交 `79babd9`。页面、HTTP 接线和浏览器走查在 `34a0a18`，待发单轮询和收银台状态在 `24292d9`。
