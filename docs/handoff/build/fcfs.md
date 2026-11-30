# 模块 fcfs：先到先得：失败路径、库存分桶与跨桶调拨、对账补偿

> **第四版要重写这份说明（依赖、放弃中签的去向都变了），新说明发出之前不要照这份做。** 见 `docs/handoff/2026-11-30-plan-v4.md`。

- 依赖（必须已经合进 main）：backfill
- 对应课程章节：第 16 章 先到先得与写热点
- 需求编号：DROP-5, FCFS-1, FCFS-2, FCFS-3, FCFS-4, FCFS-5, FCFS-6
- 规模：L

## 任务说明

## 通用约束
- 仓库在 ~/code/fairdrop。从最新的 main 拉分支 feat/fcfs，做完 rebase 到 main，在本地合并，不推送。不改 course/ 下任何文件；README、docs 冲突时以 main 上的新内容为底；改了标题要 grep course/ 里的链接并在 CHANGELOG 列出。
- 整台机器只有一套 compose（项目名、端口固定，只有独立的 docker-compose 命令）；跑测试、起应用、跑压测之前先拿 compose 锁。
- Maven：make test MVN_ARGS='-s ~/.cache/fairdrop-maven/settings.xml'，路径只在命令行里用。
- 代码、文档、提交信息里不能出现公司名、公司邮箱、内网源、本机绝对路径、密钥。
- 测试不访问外网。
- 改表：schema.sql 写最终形态，交可重复执行的迁移文件，新表加进 test-drop-tables.sql；新 Redis key 前缀（fcfs:）登记进 TestStateReset，新队列登记进测试队列清单。
- 压测脚本只在 bench profile 上跑，用 bench/lib.sh 的 bench_begin、bench_end，在 bench/window.sh 里加 fcfs 块，在 bench/resume-metrics.yaml 里登记 fcfs-failpath 的指标；构建阶段只冒烟。
- 前端照 web/ 现有写法；Playwright 走查补新页面，重截受影响的截图。
- 文档中文、句子平实，不写金句，不写「不是 A，而是 B」这类对照句；没测过的数不写。
- 开工先跑 make test、make web-test 记基线；交付前 make test、make web-test、npm run e2e 全过。更新 README「功能」（「先到先得」挪到「已实现」）、requirements.md 状态、database.md、architecture.md、design.md、api.md、testing.md、frontend.md、benchmark.md、CHANGELOG.md。

## 先读
- docs/requirements.md 1.2、4.7、DROP-5、FCFS-1 到 FCFS-6、待定 6；docs/database.md 4.6、4.3（fd_order）、第 3 节 mode 那一行；docs/design.md 登记链路（确认点、发送线程池、批量消费、202 的含义）；docs/architecture.md 8.1、8.3。
- 代码：lua/register.lua（脚本的写法）、registration/broker/*、RegistrationWriter.java（批量写库和错误分类）、payment 包（订单、关单、outbox）、ids 模块、drop/DropChangeNotifier。

## 范围
先到先得的发售类型、库存分桶和预热、扣减脚本、调拨（总池和跨桶）、下单消息和订单落库、「我的订单」读路径、对账补偿、关单退库存、压测。购买资格（pass）和限流由 antiscalper 模块加。

## 关键设计决定
- 玩法：fd_drop 加 mode（RAFFLE 默认，FCFS）。FCFS 发售 opens_at = 开售，closes_at = 停售，draw_at 由服务端设成 closes_at（不改 chk_drop_draw；database.md 第 3 节「FCFS 让 draw_at 可空」改成这个做法）。FCFS 发售只允许一个款式（只对 FCFS 做发布检查，RAFFLE 的发布规则不变），这样一人一单按发售算和按桶算是一回事，不需要单独的「用户桶」；代价（一场先到先得只卖一个款，多款要拆成多场）写进 design.md。登记接口对 FCFS 发售回 409 DROP_MODE_MISMATCH，抢购接口对 RAFFLE 发售同样。
- 分桶：发布时生成 fd_stock_bucket，每场 B 个桶（默认 8，草稿里可配 1–32）加一个总池；总库存的 80% 平均分到各桶，20% 留在总池（比例可配）。发布事务提交后预热进 Redis（和登记窗口一样，失败时第一次抢购时补）。
- 用户固定落在 b = hash(userId) mod B 的桶（hash 用一个固定的整数哈希，写进文档，压测脚本据此造倾斜分布）。每个桶一组 key，hash tag 是 {fcfs:<dropId>:<b>}：stock（String）、users（BitMap，偏移量用户 id）、resv（Hash，userId → orderId:受理毫秒）、窗口（每个桶各存一份开售停售时间和取消标记，避免跨 slot）；总池 {fcfs:<dropId>:pool}。各桶 hash tag 不同，Redis Cluster 下分到不同 slot。本机是单节点 Redis，分桶测不出吞吐收益，文档照实写。
- 下单 id 先发：请求进来先用 IdGenerator.next(userId) 生成订单 id，作为脚本参数传进去写进 resv，返回给用户的 orderNo 由它编码，落库时用同一个 id，幂等。
- fcfs.lua（单桶）：Redis TIME 判窗口 → 判 cancelled → SETBIT users 旧值为 1 回「已买过」（带已有 orderId）→ stock > 0 就 DECR、HSET resv、返回成功 → stock 为 0 就撤回 SETBIT、返回「桶空」。
- 调拨（不少卖）：收到「桶空」后，先拿这个桶的调拨锁（SET NX PX 2000，同一个桶同一时刻只有一个调拨，没拿到的人等 20ms 重试脚本，最多 5 次）；拿到的人在库里插 fd_stock_transfer（STARTED，transfer_no = drop:来源:目标:序号），从来源扣（Lua 脚本：取 min(剩余, n)，返回实际取到的量，不用裸 DECRBY），目标桶 INCRBY，改 DONE，再试一次 fcfs.lua。来源顺序：先总池，总池空了按固定顺序从别的桶调（b+1、b+2 … mod B），每个来源桶最多取它剩余的一半、至少 1。n = min(来源可取量, 50)（可配）。所有来源都是 0 才回 409 SOLD_OUT。中途挂了停在 STARTED 的，对账按 Redis 两边的实际值补齐。
- 待定 6 的决定：订单异步落库，确认点沿用登记——扣减成功后发持久化消息、等 broker 确认，确认了回 200 PURCHASED 带 orderNo，确认不到 202 PROCESSING。新队列 fairdrop.fcfs-order（带死信），批量消费者写 fd_order（source FCFS，按 id 和 uk_order_drop_user 吸收重复），expire_at = 受理时间 + 付款窗口。发送线程池、截止时刻、批量写库和错误分类复用登记的写法，抽出公共部分（抽多少由实现者定，登记的测试全部不改照过）。
- 我的订单（FCFS-4）：GET /api/drops/{id}/purchases/me 和 /api/orders/me 合并库里的订单和 resv 里还没落库的（显示「订单生成中」）。bench 下的对照开关 fairdrop.fcfs.my-orders-source=DB_ONLY 只查库，模拟原版做法。
- 对账（FCFS-6，FcfsReconciler，停售后和每 60 秒各跑一次，管理端可手动触发）：每个桶，期望 = 初始 + 调入 − 调出，实际 = Redis 剩余 + 有效订单数 + 在途预留（resv 里有、库里没有、受理时间在宽限期内；宽限期 = confirm-timeout + 静置期）；超过宽限期仍没落库且队列已排空的预留，按没卖出处理：补回 Redis 库存、删 resv、清去重位，记 fd_reconcile_run（COMPENSATED）；解释不了的差额记 MANUAL。收到 200 的人消息已经被 broker 确认，最终会落库，不能被补偿掉（测试覆盖）。
- 付款和关单走 payment-core：FCFS 订单关单后不递补，写 outbox STOCK_RETURN，消费者 INCR 回原桶（幂等键 order id）；关过单的人不能再买（uk_order_drop_user 也挡）。
- 取消：FCFS 发售取消时，cancel 逻辑给每个桶的窗口写取消标记（复用 cache 模块的 DropChangeNotifier 和 cancel 脚本的写法）。

## 表
- database.md 4.6 的 fd_stock_bucket（不带 sku 维度，或 sku_id 固定为唯一款式）、fd_stock_transfer、fd_reconcile_run（归本模块，后面的模块只加 kind）；fd_drop.mode。

## 接口和鉴权
- 用户：POST /api/drops/{id}/purchases（body 带 skuId；200 PURCHASED、202 PROCESSING、409 SOLD_OUT、SALE_NOT_OPEN、SALE_CLOSED、ALREADY_PURCHASED 带已有 orderNo，api.md 写清楚）；GET /api/drops/{id}/purchases/me。请求头 X-Drop-Pass 留一个可选的参数位置，antiscalper 模块接上。
- 管理端：DropForm 加 mode、bucketCount、poolRatio（可选）；GET /api/admin/drops/{id}/stock（各桶初始、Redis 剩余、调拨记录、对账记录）；POST /api/admin/drops/{id}/reconcile。

## 前端
- 用户端：发售详情按 mode 显示「立即抢购」、售罄、我的订单状态（生成中、待付款），跳到付款页。管理端：发售编辑加玩法和桶配置；库存页。

## 不做
- Redis Cluster 的搭建和压测；预约购、购物车；多款式的先到先得；库存按门店分桶。

## 测试
- 1000 人并发抢 100 件（2 个桶 + 总池）：订单正好 100、超卖 0、重复 0；同一人并发 50 次 1 单；桶空后从总池调拨继续卖；总池空后从别的桶调拨、所有人都落在一个桶的倾斜情况下也卖完；调拨中途抛异常后对账补齐；broker 断开时 202，恢复后对账把没进队列的预留补回库存；收到 200 后停掉消费者再起，订单最终落库、不被补偿；DB_ONLY 和默认两种「我的订单」读法；关单退库存且只退一次；RAFFLE、FCFS 接口互斥；已取消的 FCFS 发售拒收；FCFS 发售多于一个款式时发布 409。

## 压测脚本
- bench/fcfs-suite.sh：10 万用户、库存 1 万、8 桶加 20% 总池、并发 200；LoadGen 加 fcfs 模式，每个 200 之后马上查「我的订单」记可见性；结束后对账，输出超卖、重复、守恒差、少卖（主轮结束并对账后 Redis 各桶和总池剩余之和减去主轮结束后对账补回的量）、可见性失败次数；--my-orders-source 切对照；--skew 0.5 让一半用户落在同一个桶。
- bench/fcfs-kill-drill.sh：主轮第 20 秒 kill -9 应用、5 秒后拉起、跑完后触发对账，输出补偿条数、守恒差、收到 200 却没有订单的人数。
- bench/fcfs-hotkey.sh（只给话术推算用）：redis-benchmark 或 LoadGen 直连 Redis，测单 key 扣减脚本在这台机器上的上限，结果只用来推算桶数，文档写明是推算。
- 冒烟：1 万用户、库存 1000 各跑一次。window.sh 加 fcfs 块，resume-metrics.yaml 登记指标。

## 验收标准

- FCFS 发售可以建、发布、预热分桶库存；只允许一个款式；登记接口和抢购接口按 mode 互斥
- 并发集成测试：订单数等于库存，超卖 0、重复下单 0
- 桶空后先从总池、再从别的桶调拨，倾斜分布下也卖完（少卖 0）；调拨中途失败由对账补齐，fd_reconcile_run 有记录
- 收到 200 的人最终都有订单，不会被对账补偿掉；broker 断开期间的 202 预留在宽限期后被补回库存
- 「我的订单」在订单落库前显示「订单生成中」；DB_ONLY 开关只在 bench profile 生效
- FCFS 订单关单后库存回到原桶且只回一次
- 登记相关的已有测试全部照过（抽公共部分没有改坏登记）
- bench/fcfs-suite.sh（含 --skew）、fcfs-kill-drill.sh 冒烟跑通，接进 window.sh 的 fcfs 块

## 要交付的压测或演练脚本（构建阶段只跑冒烟，不出正式数字）

bench/fcfs-suite.sh：10 万人抢 1 万件的超卖、重复、守恒差、少卖，以及抢到后立刻查订单的可见性（只查库和默认两种对照），带倾斜分布一档；bench/fcfs-kill-drill.sh：主轮中 kill -9 应用后的对账补偿和守恒差；bench/fcfs-hotkey.sh：单 key 扣减上限（只给推算）。构建阶段小规模冒烟。

## 对已有表和接口的改动

fd_drop 加 mode VARCHAR(16) NOT NULL DEFAULT 'RAFFLE' 和 CHECK IN ('RAFFLE','FCFS')；FCFS 发售 draw_at 设为 closes_at，不改 chk_drop_draw；DropForm、DropView 加 mode、bucketCount、poolRatio（可选）；配置快照 schemaVersion 加一（加 mode、桶配置）。fd_order 开始写 source = FCFS（CHECK 已有）。新表 fd_stock_bucket、fd_stock_transfer、fd_reconcile_run（database.md 4.6）。fd_outbox 加 event_type STOCK_RETURN。登记接口对 FCFS 发售新错误码 DROP_MODE_MISMATCH。新队列 fairdrop.fcfs-order 及死信。requirements 待定 6 改成已决定；database.md 第 3 节 FCFS 的 draw_at 写法改掉。

## 这个模块要支撑的简历条目

最后统一压测时要靠这里的脚本测出下面的指标。脚本和数据口径要能直接测出它们。

### fcfs-failpath

- 草稿：先到先得的失败路径：针对超卖、Redis 扣了库存订单却没落库、抢到后马上查订单查不到，同一个 Lua 判开售、一人一单并扣库存，下单消息经 broker 确认才回「抢到了」，「我的订单」在落库前按 Redis 预留显示生成中，对账任务按订单补偿库存；库存分桶，桶空时跨桶调拨，不少卖。主轮中 kill -9 应用，对账后库存守恒差 {0}、提示抢到却没订单 {0} 人；抢到后马上查不到订单的次数从 {x} 降到 {0}。
- 指标：库存守恒差 = Σ(初始 + 调入 − 调出) − Redis 剩余 − 有效订单 − 在途预留；提示抢到却没订单 = 收到 200 PURCHASED 的用户里、对账和队列排空后库里没有订单的人数；读己之写失败 = 收到 200 之后立刻调「我的订单」没看到这一单（库里的订单或生成中）的次数，只查库和默认两种读法同轮配对；另报超卖（有效订单 − 初始库存，大于 0 即超卖）、重复（有多于一张订单的用户数）、少卖（需求大于库存时，主轮结束并对账后 Redis 各桶和总池剩余之和减去主轮结束后对账补回的数量），后三项要求都是 0，进话术。
- 怎么测：w1 的 fcfs 块：bench/fcfs-suite.sh（10 万用户、库存 1 万、8 个桶加 20% 总池、并发 200，每个 200 之后 LoadGen 马上查「我的订单」），「我的订单」只查库和默认两种读法交替各 3 次；另跑一档倾斜分布（一半用户落在同一个桶）3 次，专测调拨和少卖；bench/fcfs-kill-drill.sh 3 次（主轮第 20 秒 kill -9 应用、5 秒后拉起、跑完触发对账）。结果在 bench/results/w1/fcfs/。
- 脚本：bench/fcfs-suite.sh、bench/fcfs-kill-drill.sh（fcfs 模块）
- 面试官会追问：
  - 单机 Redis 上分桶有没有吞吐收益？——答：没有，分桶是给 Redis Cluster 准备的，这台机器只验证了正确性；要几个桶按单 key 扣减脚本的实测上限和目标峰值推算，写明是推算
  - 用户固定落在一个桶，他的桶先卖完了公平吗？——答：桶空时先从总池调、再按固定顺序从别的桶调，所有桶都空了才回售罄，倾斜分布下少卖是 0
  - 调拨分两步，中间挂了怎么办？——答：先在库里记调拨单 STARTED，对账按 Redis 两边实际值补齐
  - 收到 200 的人会不会被对账补偿掉？——答：200 的消息已被 broker 确认，最终会落库；对账只补偿超过宽限期、队列已排空仍没落库的预留
  - 脚本先领资格再下单怎么办？——答：资格只挡不领资格直打下单的请求；签发处按用户、IP、设备三个维度限流，账号要实名，挡不住群控真机，照实说
  - 资格的有效期怎么定？——答：按签发到使用间隔的 P99 定，压测里用的用户思考时间分布是假设的，照实说
  - 先到先得的订单超时不付，库存怎么回去？——答：关单写 outbox STOCK_RETURN，按订单 id 幂等加回原桶
