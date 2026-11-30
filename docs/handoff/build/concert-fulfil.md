# 模块 concert-fulfil：演唱会外壳（二）：组订单、按组递补、退票回流、电子票

> **第四版砍掉了这个模块（场景改成最后写包装章），不要照这份做。** 见 `docs/handoff/2026-11-30-plan-v4.md`。

- 依赖（必须已经合进 main）：concert-core, backfill, pickup
- 对应课程章节：第 22 章 换外壳：演唱会（付款、递补和入场部分）
- 需求编号：CONCERT-3（新：以组为单位的付款和递补）, CONCERT-4（新：退票回流进递补）, CONCERT-5（新：电子票动态码、一次性核验）
- 规模：L

## 任务说明

## 通用约束
- 仓库在 ~/code/fairdrop。从最新的 main 拉分支 feat/concert-fulfil，做完 rebase 到 main，在本地合并，不推送。不改 course/ 下任何文件；README、docs 冲突时以 main 上的新内容为底；改了标题要 grep course/ 里的链接并在 CHANGELOG 列出。
- 整台机器只有一套 compose（项目名、端口固定，只有独立的 docker-compose 命令）；跑测试、起应用、跑压测之前先拿 compose 锁。
- Maven：make test MVN_ARGS='-s ~/.cache/fairdrop-maven/settings.xml'，路径只在命令行里用。
- 代码、文档、提交信息里不能出现公司名、公司邮箱、内网源、本机绝对路径、密钥；票密钥 dev 默认值只能是明显的演示值。
- 测试不访问外网。
- 改表：schema.sql 写最终形态，改 fd_order 的列要同时改 db/schema-sharded.sql；交可重复执行的迁移文件（含改 CHECK），新表加进 test-drop-tables.sql。
- 压测脚本只在 bench profile 上跑，用 bench/lib.sh 的 bench_begin、bench_end，在 bench/window.sh 的 skins 块里加递补部分，在 bench/resume-metrics.yaml 里登记 concert-refund 的指标。
- 前端照 web/ 现有写法；Playwright 走查补新页面。
- 文档中文、句子平实，不写金句，不写「不是 A，而是 B」这类对照句；没测过的数不写。
- 开工先跑 make test、make test-sharded、make test-concert、make web-test 记基线；交付前它们和 npm run e2e 全过。更新 README「功能」（演唱会外壳挪到「已实现」）、requirements.md（第 6 节补 CONCERT-3 到 5）、database.md、architecture.md、design.md、api.md、testing.md、frontend.md、benchmark.md、CHANGELOG.md。

## 先读
- concert-core 合并后的 design.md 演唱会一节；docs/database.md 4.3、4.4（uk_slot_round、uk_slot_user、uk_slot_rank）；payment 包、backfill 的 BackfillConsumer 和游标；pickup 的店员角色和 STORE_CLERK 路由；skin/FulfillmentMethod.java。

## 范围
ConcertFulfillmentMethod（E_TICKET）；组订单；按组递补；退票回流；电子票和验票；前端电子票页、检票页、退票入口、管理端报表。

## 关键设计决定
- 组订单：fd_order 加 quantity TINYINT NOT NULL DEFAULT 1；一组一张订单，金额 = 单价 × quantity。
- 分配的映射（写死，保证潮玩的递补不变）：fd_slot_assignment 加 seats TINYINT NOT NULL DEFAULT 1；一组占一条分配，seats = party_size；桶的名额按座位数计。首轮发订单时 slot_no 按中签组的次序 1..G、round 0。uk_slot_round、uk_slot_user、uk_slot_rank 都不变：uk_slot_rank 保证一个组（一个名次）只被分配一次。
- 按组递补（演唱会用 GroupBackfillStrategy，潮玩继续用原来的按名额递补，由外壳选）：空出座位的事件（超时关单、退票）写 outbox，event_key = concert:free:<被释放的分配 id>（uk 去重）。消费者在游标行锁内：free_seats（fd_backfill_cursor 新列，默认 0）加上释放的 seats；然后按名次从小到大找第一个还没分配、seats ≤ free_seats 的组（放不下的大组保留位置，等下一次空座位），插分配（slot_no 取游标里的下一个序号，round 0）和订单，free_seats 减去 seats，重复直到放不下或候补用完。约束：座位不超发、每组最多分配一次、分配顺序在「放得下的组」里按名次。design.md 写清映射和为什么潮玩不受影响。
- 退票回流：已付款、开演前 X 小时（可配）之前可以退；退款走 fd_refund（reason 加 USER_REFUND，改 CHECK）；订单改 REFUNDED，票改 VOID，空出的座位写 outbox 进同一套递补。和超时关单的递补并发时都锁同一个游标行，串行化。
- 电子票：新表 fd_eticket（order_id、seat_index、version、status ISSUED/USED/VOID、used_at、gate_store_id），一单 quantity 张，付款后生成。入场码 = base32(HMAC(票密钥, ticket_id:version:time_step)) 截断再拼上 ticket_id，time_step = floor(now / 30 秒)，前端每 30 秒刷新；验票接口接受当前和上一个 time_step，条件更新 ISSUED → USED，第二次失败。动态码工具抽成公共类（campus-checkin 复用）。检票员复用 STORE_CLERK 和 fd_store_staff（场馆就是一家门店）。闸机离线验票只写设计，不实现。

## 表
- fd_order 加 quantity（schema.sql 和 schema-sharded.sql）；fd_slot_assignment 加 seats；fd_backfill_cursor 加 free_seats INT NOT NULL DEFAULT 0；fd_refund.reason 的 CHECK 加 USER_REFUND；新表 fd_eticket。

## 接口
- 用户：POST /api/orders/{orderNo}/refund（退票）；GET /api/orders/{orderNo}/tickets（入场码，30 秒刷新）。检票员：POST /api/store-staff/tickets/verify。管理端：每场演出的座位、中签组、递补、退票报表。

## 前端
- 电子票页（动态码倒计时刷新）；检票页；退票入口；管理端报表。

## 不做
- 选座；转赠和二级市场；闸机硬件和离线验票实现。

## 测试
- 演唱会外壳测试上下文：组订单金额；递补以组为单位、座位不超发、放不下的大组保留位置；退票回流和超时关单并发递补，座位守恒；同一释放事件重复投递只加一次座位；入场码只能用一次、过期的 time_step 失败、退票后的票验不过；sharded profile 下组订单和递补通过；潮玩外壳的递补测试全部不变。

## 压测脚本
- bench/concert-drill.sh --phase backfill：在 --phase draw 的基础上发订单，3 轮里每轮让一批订单超时、同时让另一批已付款订单退票，等 outbox 排空后审计座位守恒、超发、同一组分配两次。冒烟用 1000 组。window.sh 的 skins 块加这一部分（3 轮）。

## 验收标准

- 以组为单位发订单和递补，座位不超发，每组最多分配一次；潮玩外壳的递补测试不变
- 退票回流和超时递补并发时座位守恒
- 入场码 30 秒刷新、只能用一次；退票后票作废
- sharded profile 下组订单和递补通过
- README 演唱会外壳挪到「已实现」
- bench/concert-drill.sh --phase backfill 冒烟跑通并接进 window.sh 的 skins 块

## 要交付的压测或演练脚本（构建阶段只跑冒烟，不出正式数字）

bench/concert-drill.sh --phase backfill：退票回流与超时递补并发后的座位守恒、超发数、同一组分配两次的次数。构建阶段 1000 组冒烟。

## 对已有表和接口的改动

fd_order 加 quantity TINYINT NOT NULL DEFAULT 1（schema.sql 和 schema-sharded.sql）；fd_slot_assignment 加 seats TINYINT NOT NULL DEFAULT 1；fd_backfill_cursor 加 free_seats INT NOT NULL DEFAULT 0；fd_refund.reason 的 CHECK 加 USER_REFUND（只增不减）；新表 fd_eticket；fd_outbox 新 event_type（释放座位）。

## 这个模块要支撑的简历条目

最后统一压测时要靠这里的脚本测出下面的指标。脚本和数据口径要能直接测出它们。

### concert-refund

- 草稿：【演唱会外壳，替换第 3 条】退票回流与按组递补：中签组限时付款，超时关单和用户退票空出的座位都经本地消息表进同一套递补，在候补游标的行锁内按名次找第一个放得下的组，每组最多分配一次；电子票入场码定时刷新、只能核验一次。退票和超时关单同时触发递补 {3} 轮，座位守恒差 {0}、超发 {0}、同一组分配两次 {0}。
- 指标：座位守恒差 = 票档座位数 − 有效分配 seats 之和 − 游标 free_seats − 作废座位数；超发 = 有效分配 seats 之和超过座位数的票档数；同一组分配两次 = 同一 (drop, bucket, rank) 的有效分配多于 1 的数量。
- 怎么测：w1 的 skins 块：bench/concert-drill.sh --phase backfill 3 轮，每轮让一批订单超时、同时让另一批已付款订单退票，等 outbox 排空后跑审计 SQL。结果在 bench/results/w1/skins/concert-backfill-r<n>/。
- 脚本：bench/concert-drill.sh（concert-fulfil 模块）
- 面试官会追问：
  - 退票和超时同时空出座位，怎么不超发？——答：两种事件都锁同一个游标行，串行化
  - 放不下的大组怎么办？——答：保留位置，等下一次空座位
