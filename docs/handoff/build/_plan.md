# fairdrop 收尾计划（规划 workflow 定稿）

> **2026-11-30 起，这份文件的简历条目、模块表和构建顺序被 `docs/handoff/2026-11-30-plan-v4.md` 取代。「统一压测」里「怎么确认机器空闲」「数字怎么取」仍然有效，分段要按第四版重排；其余部分当历史看。**

**项目名**：潮玩限量发售平台

**一句话**：潮玩限量发售平台的后端，规则参照球鞋抽签和演唱会预登记：用户实名后免费登记，截止后用公开随机数抽签，结果谁都能复算；中签者限时原价付款，超时就递补给候补，最后到门店按时段凭核销码提货，小批量的款走先到先得。针对登记洪峰下「提示成功却不在名单里」、抽签公平没法自证、付款与递补并发冲突等问题做了设计，并用切主演练、到期边界演练和逐人对账验证。

**技术栈**：Spring Boot 3.5、MyBatis-Plus、MySQL 8.4、Redis 7.4（Lua、BitMap、GEO、Pub/Sub）、RabbitMQ 4.3（publisher confirm、死信队列）、Caffeine、DeepSeek

## 简历条目草稿

数字都还是占位，最后由统一压测填进去。填不进去的条目删掉。

### reg-confirm（invariant，靠 walkfix、bench-scaffold）

登记洪峰与确认点：登记集中在开放后和截止前几分钟，「提示成功却不在名单里」属于公平性事故。用 Redis Lua 按 Redis 时钟判截止、BitMap 一人一签，登记经 RabbitMQ 落盘确认后才回成功，Redis 切主后只按库里的行回答成功。切主演练中，Redis 受理即成功的做法有 {a}–{b} 人提示成功却不在名单里，本方案 {0} 人；代价是切主后 {x}%–{y}% 的登记先回「处理中」，补登一轮后全部进了名单。

- 指标：每次演练两种模式各报五个数，都写进 drill-summary.json 和 INDEX.md：(1) 主轮 200 人数；(2) 主轮 202 人数；(3) 告诉了成功却不在名单里的人数 = 主轮和补登轮收到 200 的用户集合减去截止、开抽前检查 ready 之后 MySQL fd_registration 里这场发售的用户集合，逐人对账（lost-users.csv 行数）；(4) 补登后最终进名单的人数；(5) 最后一人第一次拿到 200 距主轮结束的秒数。简历里的 {a}–{b} 是 REDIS_STREAM 三次的 (3) 的最小到最大；{0} 要求 BROKER_CONFIRM 三次的 (3) 都是 0；{x}–{y} 是 BROKER_CONFIRM 三次的 (2)÷10 万。另报丢位后换款式：回了 200、回显的 skuId 和库里最终 sku_id 不一样的人数（sku-mismatch.csv 行数），只进话术。

### draw-replay（latency，靠 draw-core、draw-web）

可复算抽签：针对抽签结果由平台说了算、用户没法自证公平，发布时按抽签时间定死要用的 drand 公开随机数轮次并写进配置哈希，截止后在这一轮产生之前冻结名单、公布名单哈希，再用该轮随机数以 HMAC-SHA256 给每条登记打分、按款式取前 K 名，其余排成候补；公示文件加一个只依赖 Python 标准库的脚本，任何人都能复算出同一份名单。{10} 万条登记从取到随机数到公布用时 {x} 秒。

- 指标：抽签用时 = fd_draw.seeded_at 到 published_at（FixedBeacon，不含等随机数的时间），另记冻结、打分排序、写结果三段各自的用时；3 个种子取最小到最大。逐条一致、篡改检出、承诺先于轮次这三项是每次都必须成立的前提（draw-bench 里不成立就不写用时），只进话术和测试，不当简历数字。

### pay-backfill（invariant，靠 payment-core、backfill、ids）

中签支付与递补：针对到期那一刻支付回调和超时关单同时到、关单后才到账、同一名额被递补两次，订单状态只用带当前状态和到期条件的 UPDATE 推进，回调验签并按渠道流水号去重，关单和递补事件在同一个本地事务里写进消息表，递补按（名额, 轮次）唯一索引幂等，关单后到账自动退款。{3} 次到期边界演练中（{2000} 单回调集中在到期前后 {200}ms、每单重复 {3} 次），{7} 项对账检查的违例都是 {0}。

- 指标：bench/audit_payment.py 的 7 项 SQL 检查各自的违例数：(1) 同一订单既 PAID 又有 closed_at；(2) 成功支付落在非 PAID 订单上、或不是这张订单第一笔成功支付，却没有退款记录；(3) 同一 (drop, bucket, slot, round) 多于一条分配或一张订单；(4) 每个桶 PAID + PENDING_PAYMENT 超过名额；(5) 每个桶递补分配的名次不是严格递增；(6) 同一 channel_txn_id 多于一笔 SUCCEEDED；(7) PAID 订单的 paid_at ≥ expire_at。有效性门槛：按 MySQL 时间统计，到期前到达和到期后到达的回调都要大于 0，这一次才算数。

### fcfs-failpath（invariant，靠 fcfs、antiscalper）

先到先得的失败路径：针对超卖、Redis 扣了库存订单却没落库、抢到后马上查订单查不到，同一个 Lua 判开售、一人一单并扣库存，下单消息经 broker 确认才回「抢到了」，「我的订单」在落库前按 Redis 预留显示生成中，对账任务按订单补偿库存；库存分桶，桶空时跨桶调拨，不少卖。主轮中 kill -9 应用，对账后库存守恒差 {0}、提示抢到却没订单 {0} 人；抢到后马上查不到订单的次数从 {x} 降到 {0}。

- 指标：库存守恒差 = Σ(初始 + 调入 − 调出) − Redis 剩余 − 有效订单 − 在途预留；提示抢到却没订单 = 收到 200 PURCHASED 的用户里、对账和队列排空后库里没有订单的人数；读己之写失败 = 收到 200 之后立刻调「我的订单」没看到这一单（库里的订单或生成中）的次数，只查库和默认两种读法同轮配对；另报超卖（有效订单 − 初始库存，大于 0 即超卖）、重复（有多于一张订单的用户数）、少卖（需求大于库存时，主轮结束并对账后 Redis 各桶和总池剩余之和减去主轮结束后对账补回的数量），后三项要求都是 0，进话术。

### ai-moderation（quality，靠 ai-rule、ai-post）

AI 黄牛帖识别：晒单和评论经 RabbitMQ 异步审核，规则先把变体字、谐音、数字写法归一化再粗筛联系方式，DeepSeek 识别规则漏掉的代抽引流帖，超时降级为关键词匹配，拿不准的转人工、人审结论回流评测集；开售前后这场发售的帖子一律先审后发，模型审核暂停。在留出的 {350} 条测试集上，召回从只用规则的 {a}% 提到 {b}%，误伤 {c}%，每千条成本 {y} 元。

- 指标：在帖子评测集的 test 部分（构建阶段没看过、规则和提示词都已冻结版本）上：只用规则、规则加模型两档各自的召回（正类是引流帖）和误伤率（NORMAL 被判成引流的比例），3 次取最小到最大；每千条成本 = 这次评测 fd_ai_call.cost_micro_yuan 之和 ÷ 帖子数 × 1000（单价按核对日期的官方价）；结果文件里记命中已有调用记录的条数，必须是 0。按类别的召回、P50/P95 耗时进话术。

### ai-rule-check（quality，靠 ai-rule）

发售规则一致性检查：公告由运营自由撰写，容易和后台配置对不上。发布前用 DeepSeek 从公告里抽取时间、款式、数量、价格和付款时限，逐项和结构化配置比对，对不上或模型不可用都不能直接发布，只能由两位管理员确认，并在抽签公示里写明；通过校验的配置哈希写进抽签承诺。在 {120} 条公告评测集上，不一致公告拦截率 {d}%，一致公告误拦 {e}%。

- 指标：不一致公告拦截率 = 注入了不一致的公告里被判 INCONSISTENT 或 UNDETERMINED 的比例；一致误拦 = 一致公告里被判 INCONSISTENT 或 UNDETERMINED 的比例；3 次取最小到最大。字段级抽取准确率、UNDETERMINED 率、每次成本、P50/P95 耗时进话术。

### alt-cache（invariant，靠 cache）

【备选，替换第 4 条】发售页缓存：开售那一刻所有人刷新同一场发售。利用发布后内容不变，发布时预热进 Redis，各实例用 Caffeine 再缓存一层，只在发布、取消、开奖三种状态变化时经 Pub/Sub 失效；能否登记以 Redis 登记窗口为准，取消用 Lua 写标记并记下 Redis 时间，Redis 换进程后按库重建可见集合和取消标记。取消之后被受理的登记 {0} 条，切主后可见性错误 {0} 次，每次登记查库从 {3} 次降到 {x} 次。

- 指标：(1) 取消后受理数 = 受理时间（Redis 时间）≥ cancelledAtMs（取消脚本写下的 Redis 时间）的 200/202 登记条数，两边同一个钟；库已取消、Redis 还没写标记那几毫秒里受理的条数单独报，作为已知窗口；(2) 切主可见性错误 = 切主前 1 秒内发布的发售在切主后不可见的次数 + 切主前 1 秒内取消的发售在切主后还能登记的次数；(3) 每次登记查库次数 = 主轮 Com_select 增量 ÷ 请求数（BROKER_CONFIRM）。击穿回源次数照实测写（1 或 2），不预设。

### alt-shard（comparison，靠 ids、shard-route、shard-migrate）

【备选，替换第 5 或第 6 条】分布式 ID 与分库分表：登记表、订单表按 user_id 分 {2} 库 {8} 表，雪花 ID 带分片基因，订单号用带密钥的 Feistel 置换生成，看不出顺序和单量，还能反解出所在分片；按发售的查询逐分片合并，冻结抽签名单时逐分片流式读取；迁移工具按 id 区间复制、可重跑，按行哈希校验。{10} 万行迁移用时 {t} 秒，分片后登记 P99 是不分片的 {a}–{b} 倍。

- 指标：(1) 迁移用时 = MigrationRunner 从开始复制到校验通过的秒数，3 次取范围；(2) 分片代价 = BROKER_CONFIRM 并发 200 登记，分片和不分片同轮配对的 P99 比值，3 轮取最小到最大。迁移后冻结名单 entries.csv 哈希相同、注入差异全部检出是必须成立的前提，只进话术。

### concert-ident（invariant，靠 concert-core）

【演唱会外壳，替换第 1 条】实名登记与同行人：每个登记可带一位同行人，本人和同行人的证件哈希在同一个 Redis Lua 里原子去重（同一个 hash tag），同一证件一场只能出现一次，库里唯一索引兜底；登记经 RabbitMQ 落盘确认后才回成功，切主后只按库里的行回答成功，库里撞键时已回成功的登记保留、冲突进开抽前检查。演唱会外壳下切主演练 {3} 次，提示成功却不在名单 {0} 人，同一证件出现在两组 {0} 次。

- 指标：(1) 告诉了成功却不在名单里的人数，定义同 reg-confirm，在演唱会外壳下（一半登记带同行人）；(2) 同一证件出现在两组的次数 = fd_registration_identity 里 status 正常的行按 (drop_id, identity_hash) 分组多于 1 的组数；另报冲突数（库里撞键被记成冲突的组数）。

### concert-group（invariant，靠 concert-core）

【演唱会外壳，替换第 2 条】组队可复算抽签：截止后冻结名单并公布哈希，随机数轮次在发布时定死，用公开随机数以 HMAC 给每个登记组打分，按「场次 · 票档」分桶，同行人同中同不中，剩余座位放不下一组就跳到下一组；公开脚本可复算。{1} 万组登记（一半带同行人）抽签，同组结果不一致 {0} 组、座位超发 {0} 个，用时 {x} 秒。

- 指标：同组结果不一致 = 同一登记组的本人和同行人结果不同的组数（结果按组存，审计 SQL 核对电子票和订单）；座位超发 = Σ max(0, 中签组 seats 之和 − 票档座位数)；用时 = seeded_at 到 published_at。v1-group 复算逐条一致是前提。

### concert-refund（invariant，靠 concert-fulfil）

【演唱会外壳，替换第 3 条】退票回流与按组递补：中签组限时付款，超时关单和用户退票空出的座位都经本地消息表进同一套递补，在候补游标的行锁内按名次找第一个放得下的组，每组最多分配一次；电子票入场码定时刷新、只能核验一次。退票和超时关单同时触发递补 {3} 轮，座位守恒差 {0}、超发 {0}、同一组分配两次 {0}。

- 指标：座位守恒差 = 票档座位数 − 有效分配 seats 之和 − 游标 free_seats − 作废座位数；超发 = 有效分配 seats 之和超过座位数的票档数；同一组分配两次 = 同一 (drop, bucket, rank) 的有效分配多于 1 的数量。

### campus-weighted（quality，靠 campus-core）

【校园外壳，替换第 2 条】院系配额与信用降权抽签：学号认证一号一绑，按院系配额分桶抽签，剩余名额从第一轮没中签的人里二次抽取，两轮各有独立的承诺和随机数；爽约扣信用分，冻结名单时把信用分快照进名单哈希，按只含整数运算的公开公式降权，Java 和 Python 结果逐条一致。{1} 万条登记中，信用最低一档的中签率是满分一档的 {r} 倍，公式的期望是 {e} 倍。

- 指标：按份数分档（份数 = 公式按信用分算出的整数）统计各档中签率；r = 最低档中签率 ÷ 最高档中签率，3 次取范围；e = 按公式和名额解析计算（或 1 万次蒙特卡洛）得到的期望比值，写进 score.json。两轮复算逐条一致、二次抽取名单等于第一轮没中签的人是前提。

### campus-checkin（invariant，靠 campus-checkin）

【校园外壳，替换第 3 条】签到与爽约释放：活动免费，中签即生成入场预约，学生出示定时刷新的动态码签到；签到和「开场后限时未签到即释放」都是带状态条件的 UPDATE，谁先成功算谁的，爽约扣分按（用户, 活动, 类型）唯一索引只扣一次。签到和释放并发 {3} 轮共 {600} 次，一个预约出现两种结果 {0} 个，重复扣分 {0} 次。

- 指标：两种结果 = 同一预约既有签到记录又有爽约记录的数量；重复扣分 = fd_credit_event 同一 (user, drop, type) 多于 1 的数量（唯一索引在，审计核对应用没有绕过）；另报每轮签到先成功、释放先成功各多少，两者都大于 0 这一轮才算数。

## 模块和构建顺序

| 顺序 | 模块 | 规模 | 依赖 |
|---|---|---|---|
| 1 | walkfix：走查问题修复（重启与核对模式、我的登记、换款式提示）和公共基础（迁移、测试隔离、compose 锁） | M | — |
| 2 | bench-scaffold：统一压测脚手架（空闲判定、结果目录约定、三种确认模式矩阵、窗口总入口、指标索引） | M | walkfix |
| 3 | cache：发售详情接口与两级缓存（含取消即时生效、Redis 换进程后重建） | L | bench-scaffold |
| 4 | draw-core：可复算抽签：表、状态机、轮次承诺、打分、公示文件和复算脚本 | L | cache |
| 5 | draw-web：抽签的 drand 接入、用户结果和前端页面 | M | draw-core |
| 6 | ids：分布式 ID 和不可推算的订单号 | S | walkfix |
| 7 | payment-core：中签订单、模拟支付、回调、超时关单与退款 | L | draw-web、ids |
| 8 | backfill：递补：本地消息表投递、候补游标、递补截止，以及到期边界演练 | M | payment-core |
| 9 | fcfs：先到先得：失败路径、库存分桶与跨桶调拨、对账补偿 | L | backfill |
| 10 | antiscalper：反黄牛：多维限流与一次性购买资格 | M | fcfs |
| 11 | pickup：门店分时提货、改约与核销 | L | payment-core |
| 12 | shard-route：登记表、订单表分库分表：路由、按发售查询合并、抽签冻结逐分片读 | L | draw-core、backfill、fcfs、pickup、ids |
| 13 | shard-migrate：单表到分片的迁移工具、等价性和分片代价压测 | M | shard-route |
| 14 | ai-rule：模型调用公共部分与发售规则一致性检查 | M | draw-core、payment-core |
| 15 | ai-post：社区帖子与黄牛帖识别（含开售时段隔离） | L | ai-rule、antiscalper |
| 16 | concert-core：演唱会外壳（一）：同行人登记、一证一场、按组抽签 | L | shard-route、draw-web |
| 17 | concert-fulfil：演唱会外壳（二）：组订单、按组递补、退票回流、电子票 | L | concert-core、backfill、pickup |
| 18 | campus-core：校园外壳（一）：学号认证、院系配额、二次抽取、信用降权抽签 | L | concert-fulfil |
| 19 | campus-checkin：校园外壳（二）：免费订单自动预约、动态码签到、爽约释放与扣分 | M | campus-core |

## 统一压测

## 统一压测窗口 w1

所有正式数字都在最后一个模块（campus-checkin）合进 main 以后、在同一个 jar 上跑。窗口编号 w1，结果写到 bench/results/w1/<块>/<名字>/。入口是 bench/window.sh（bench-scaffold 建框架，每个模块加自己的块），先 --dry-run 看计划和估计时长，中断后 --from <块> 续跑（有 DONE 的跳过，.partial 的删掉重跑）。

### 开跑之前（约 30 分钟）
- 选能整段空着的时间（建议晚上无人值守），接电源；关掉其他会话、IDE 索引、Time Machine；课程会话和其他 agent 这段时间不跑 compose、不跑 mvn（window.sh 全程持有 compose 锁）。
- Colima 里只留 fairdrop 的容器。
- docker-compose down -v 后重新 up，数据卷是空的；make shard-db；make db-migrate。
- 在 main 最新提交上 mvn -DskipTests package 打一次 jar，整个窗口只用这一个 jar。
- bench/hostcheck.sh --baseline 10 重新取一次基线，确认 bench/hostcheck.conf 的阈值；阈值写进 window.json。
- window.json 记提交、jar 的 sha256、开始和结束时间、机器规格（Apple M1 Pro 10 核 16GB，Colima 4 vCPU 6GiB，JDK 21 -Xms2g -Xmx2g）。
- DeepSeek key 只在 segment 3 跑 ai 块时在那个 shell 里 export，window.sh 只检查变量在不在，只传给 eval.sh。

### 怎么确认机器空闲
每一次运行之前 hostcheck：CPU 空闲率（top -l 2 的第二次采样）≥ 基线定的阈值、fairdrop 以外进程的 CPU 合计 ≤ 阈值（排除 window.sh 自己的进程树和白名单里的 agent、终端）、Colima 里没有别的容器；不看 load average。不满足每 30 秒再看，最多等 10 分钟。运行期间每 5 秒采一次 fairdrop 以外进程的 CPU（host-cpu.csv），平均超过阈值的那次标成受干扰。被判忙或受干扰的那次，连同同一轮里配对的其他模式一起重跑，不单补一次。每次运行之间冷却 60 秒。每块开始前检查宿主机和虚拟机的时钟差，超过 50ms 停下。全程 caffeinate -dimsu。

### 分三段跑（每一块的全部重复必须在同一段里跑完）
时长按 2026-11-28、29 的 summary.json 推算（并发 200 主轮 50–230 秒，带核对模式的演练加补登 60–130 秒），最后以 --dry-run 按冒烟实测重算的结果为准。

**segment 1（P0，约 5 小时）**
1. modes（约 2.5–3 小时）：run-mode-matrix.sh，3 轮 × 并发 50、200、500 × 三种模式 = 27 次，嵌套顺序「轮 → 并发 → 模式」、模式按拉丁方轮换；开头先跑一组 A/A（BROKER_CONFIRM 背靠背两次，并发 200）当噪声下限；再加「库是瓶颈」一档：--mysql-cpus 0.5、并发 200，SYNC_DB 和 BROKER_CONFIRM 交替各 3 次。缓存和登记限流关掉。给第 10–12 章和 reg-confirm 的话术。
2. drill（约 1.5–2 小时）：切主演练 BROKER_CONFIRM、REDIS_STREAM 交替各 3 次（B、R、B、R、B、R），复制延迟 1000ms、第 20 秒切主、并发 200、10 万人；--sku-switch 同样交替各 3 次。缓存和登记限流关掉。给第 12 章和简历 reg-confirm。

**segment 2（约 5 小时）**
3. cache（约 60 分钟）：取消竞态 3 次、切主可见性 3 次、登记缓存开关交替各 3 次、击穿（l1 关掉时重建锁开关交替各 3 次，L1+L2 冷启动 3 次）、详情接口三种配置交替各 3 次。
4. draw（约 20 分钟）：draw-bench 三个种子各一次（含篡改用例、公示日志校验、并发冻结）。
5. shard（约 50 分钟）：shard-draw-equivalence 3 次；分片和不分片 BROKER_CONFIRM 并发 200 交替各 3 次。
6. payment（约 25 分钟）：payment-race 3 次，每次后 audit，要求 valid=true。
7. fcfs（约 70 分钟）：fcfs-suite 默认读法和只查库读法交替各 3 次；倾斜分布 3 次；fcfs-kill-drill 3 次；fcfs-hotkey 一次（只给推算）。
8. pass（约 40 分钟）：pass-ttl，TTL 5、15、30 秒轮换各 3 次；四类无效资格各 1 万次；单用户高频一组。
9. pickup（约 20 分钟）：pickup-race 3 次。

**segment 3（约 3.5 小时）**
10. ai（约 1.5–2 小时）：帖子评测先跑只用规则一次（不调模型），再跑规则加模型 3 次（test 部分约 350 条，--max-calls 400，并发 4）；公告评测 3 次（--max-calls 140，并发 4）；桩注入故障一次；isolation 三种情况交替各 3 次（桩模型，不调真接口）。真实模型调用预计约 1500 次，整个窗口硬上限 2000 次，由 eval.sh 的累计计数控制，超了自己停。某次因网络或接口波动失败，记 skipped，在同一段里补跑。
11. skins（可选，约 1.5 小时）：应用以 concert 外壳启动，drill.sh BROKER_CONFIRM 3 次、concert-drill --phase draw 3 次、--phase backfill 3 轮；以 campus 外壳启动，campus-drill --phase draw 3 次、--phase checkin 3 轮。跑不完不影响潮玩简历，外壳条目保留占位。
12. 汇总（约 20 分钟）：python3 -I bench/summarize.py --window w1 生成 bench/results/w1/INDEX.md（resume-metrics.yaml 里每个指标 → 聚合结果、文件和字段），退出码必须是 0；更新 docs/benchmark.md 和 bench/REPORT.md 的新一节。

总计约 13–15 小时，分三个晚上；segment 1 必须是第一个晚上、两块连着跑。

### 数字怎么取
- 比较类的数只比同一轮里的配对，写 3 轮的最小到最大，不写平均，不跨轮比绝对 QPS；比值落在 A/A 噪声范围内的，写「测不出差别」。
- 宿主机打满时，优先用库侧成本（每千次登记的提交、fsync、MySQL CPU 秒，积分到库里行数达到 10 万为止）和每请求应用 CPU 时间，QPS 只在写全条件时用。
- 不变量类的数（0 人、0 单、0 次）每次都要成立，3 次里有一次不成立就不写，先查原因；有有效性门槛的（payment 的 valid、campus 签到的两种先到都大于 0）不满足的那次不算，重跑。
- reg-confirm 只引 w1 的结果；2026-11-28、29 的旧结果留在 REPORT.md 当历史。BROKER_CONFIRM 切主演练出现非 0、或者对照组变成 0，停下查原因，两边的数都先不写。
- 倍数类的数连同 env.txt 里的 Redis、MySQL 往返延迟一起写。
- 每个写进简历的数，INDEX.md 里都能找到对应的文件和字段；INDEX.md 里找不到的数不写。

## 已知问题怎么处理

1. Redis 重启后都进核对模式（run_id 变了）：放进 walkfix 模块。读 register.lua 的结论（动手前先用测试确认）：脚本先判窗口再比 run_id，所以已截止的发售不受影响；重启时窗口开着的发售会进核对模式；重启前预热、重启后才开放的发售，开放后第一个人登记时也会进，这一种是误报。决定：重启时窗口已开的照旧进核对模式，这是想要的行为（AOF everysec，崩溃时可能丢最后一秒，脚本分不清正常关机和崩溃，按会丢处理）；重启后才开放的发售可以豁免，条件是「当前进程是重启出来的、没当过从节点，并且 opensAt ≥ 当前进程启动时刻（now − uptime）」；从节点被提升成主的情况保持现状。「当过从节点」用哪个字段判，先在 Redis 7.4.12 上实测正常重启、崩溃重启、REPLICAOF NO ONE 三种情况（主节点加载 RDB/AOF 时可能把复制 ID 恢复进 master_replid2，不能预设）。豁免规则放在开关 fairdrop.registration.verify.restart-exemption 后面，默认 false，实测能可靠区分才打开；分不清就保持现状，只在 design.md 写证据。现有用改 runId 模拟切主的测试把发售的 opens_at 改成按 Redis uptime 现算的「Redis 启动之前」，断言不变；另加两个 slow 测试真的重启主节点、真的提升从节点。演练冒烟改成第 5 秒切主加 --sku-switch，保证切主落在主轮当中，并检查换款式错误 200 为 0。
2. 没有公开的发售详情接口：放进 cache 模块。先做不带缓存的 GET /api/drops/{id}（@PublicApi，草稿、已取消、别的外壳 404），它是第 13 章压测的「改之前」；再加两级缓存。前端详情页改用它，取消后显示「这场发售已取消」。
3. 没有「我的登记」列表接口：放进 walkfix 模块。GET /api/users/me/registrations 分页、以库为准、返回 hasMore 不返回总数，加索引 idx_registration_user (user_id, created_at)，固定 3 条 SQL（当前外壳的发售、按 user_id 和 drop_id IN 分页取登记、这一页的款式），不发 COUNT、不逐行查；处理中、核对中的仍由 /registrations/me 显示，前端「我的登记」页只对登记中的发售补查 /me。draw-web、payment-core 往每一项里加抽签结果和订单状态（各多一条 SQL）。
4. 换款式被拒（409）提示里是款式 id：放进 walkfix 模块。detail 改写款式名，Problem Details 加 skuId、skuName 扩展字段；名字从这场发售一次查出的款式里取（cache 模块之后走缓存）；核对模式下库里没行的那个分支仍然不点名款式；SYNC_DB 同样改；前端 RegisterPanel 用 skuName。

## 风险

- 压测机器不稳：同一个 jar 跑出过 359 和 1267 QPS，宿主机 CPU 在压测中一直 94%–99%。统一压测靠新的空闲判定、同轮配对、A/A 噪声组、库侧成本口径来压住，但三段 13–15 小时仍可能被系统任务打断；简历优先用不变量，比较类数字只进话术
- SYNC_DB 从来没有正式跑过，在这台 CPU 打满的笔记本上它端到端很可能和 BROKER_CONFIRM 持平甚至更快。bench-scaffold 合并后的 w0 预跑先看方向；简历的 reg-confirm 不依赖这个比较，话术里事先写好两种结果各自的说法
- 问题 1 的豁免依赖能在 Redis 里分清「主节点重启」和「从节点被提升」，主节点加载数据时可能把复制 ID 恢复进 master_replid2。分不清就保持开关关闭，简历和第 12 章照实写「正常重启时窗口开着的发售也会进核对模式」
- 模块拆成 19 个、完全串行，总构建时间长；每个模块都要跑越来越多的集成测试（已经 215 个，故障注入测试慢），后期还有 test-sharded、test-concert、test-campus。GitHub Actions 因账号计费起不来，CI 不能当门槛，每个模块合并前必须在本机跑全量
- 抽签的轮次改成发布时由 draw_at 定死、冻结要在轮次前完成，触发时机从「到 draw_at 才开抽」变成「到 freeze_at 自动冻结」。第 14 章和需求文档的描述要跟着改；dev 下 draw_at 设得离截止太近会每次都「承诺迟到」，管理端只给提示，不改发布规则
- shard-route 采用单 DataSource、带库名的表名来保住同一事务，ShardingSphere-JDBC 能不能这样配、和 MyBatis-Plus 3.5.18 是否兼容都没验证过；spike 不通就手写路由，工作量会变大，简历技术栈按结论写
- 两个外壳都是 L 级，改到登记脚本、消息格式、抽签算法、递补游标这些核心路径，最容易把潮玩的已有行为改坏；放在最后，验收要求潮玩全部测试不改照过；skins 块在窗口最后且可选，外壳简历条目可能一直是占位
- 第 04 章「库表设计」按现在的五张表写，walkfix 加一个索引，后面的模块给 fd_drop、fd_drop_sku、fd_user、fd_registration 加列或改 CHECK，都是加法；课程会话要知道第 04 章只讲五张表的现状，新列在各自的章里讲，迁移用 make db-migrate
- ai-rule 让 application.yml 默认要求公告校验，dev、test、bench、e2e 都关掉；课程会话写第 07 章不受影响，但写第 21 章时要讲清楚这个开关和人工放行
- 课程 worker 同时往本地 main 合并 course/；模块不改 course/，但改 README 和 docs 标题会断掉课程里的链接，每个模块要 grep 并在 CHANGELOG 里列出；compose 锁要课程会话配合才有效
- AI 评测集是合成的，数字只说明在这份评测集上的表现；dev/test 分开、先定评测集再写规则、抽查一致率能减轻循环标注，但改变不了「同一个人写的」这件事，话术里照实说。DeepSeek 单价和模型会变，成本写核对日期；构建阶段不调真接口，提示词不在数据上调，效果可能一般
- 开售时段隔离按主人要求保留，但模型调用主要是网络 IO，isolation 很可能测不出对登记的影响；测不出就照实写，暂停的理由落在「敏感时段帖子先审后发、简单可控」上
- 撞车：缓存、限流、超时关单、分库分表、秒杀在原版点评和站上的 Hello 后端都讲过。主简历 6 条放在这个业务独有的不变量（确认点、可复算、到期规则、先到先得失败路径、AI 两件事），缓存和分片作为备选条目；话术里主动说明哪些是通用做法
- drand 在 dev 环境要联网，取不到随机数时抽签停在「等待随机数」；测试、压测、e2e 都用固定随机数源
- 仓库是个人项目：每个模块都可能引入新依赖、新配置和新脚本，合并前要扫一遍公司名、公司邮箱、内网源、本机绝对路径和密钥；DeepSeek key 和各种 HMAC 密钥只在环境变量里，dev 默认值只能是明显的演示值

## 审查意见的取舍

逐条列出两份审查的处理。编号：面试官视角记为 I，可行性视角记为 F。

## 面试官视角
- I1 简历格式（must）：采纳。
  - 主简历压到 6 条：reg-confirm、draw-replay、pay-backfill、fcfs-failpath、ai-moderation、ai-rule-check。每条 150–200 字，带 1–2 个数字，长度对照范本和 11-28 样稿。
  - bench-modes 不再单独成条，三种确认模式的成本数字放进 reg-confirm 的 howMeasured 和追问。
  - pickup 只进话术。缓存和分片做成两条备选条目，可以替换主简历里的某一条。
  - techStack 去掉括号备注，ShardingSphere 等 spike 有了结论再加。正文里不出现「原版点评」，对照组写成「Redis 受理即成功的做法」。oneLiner 压到两句。
  - schema 里没有话术字段，删下来的长内容挪进 followUps（每条带「答：」要点）和 howMeasured。
- I2 bench-modes 对照不成立（must）：采纳。
  - 口径改成库侧成本：每千次登记的 Com_commit、fsync、MySQL 容器 CPU 秒（积分到 10 万行为止）、每请求应用 CPU 时间。
  - 加「MySQL 限到 0.5 核」一档和 A/A 噪声组。MySQL 前面没有 Toxiproxy 代理，所以用 docker update --cpus，没用加延迟。
  - bench-scaffold 合并后先跑 w0 看方向，兜底的说法事先写进追问。
- I3 reg-confirm 口径（must）：采纳。每次报五个数（主轮 200、主轮 202、丢失人数、最终入名单人数、最后一人拿到 200 的时间），简历写上代价「{x}–{y}% 先回处理中」。1795 只留在 REPORT 当历史，换款式那一项改成 w1 同 jar 上 BC、RS 交替各 3 次，只进话术。
- I4 承诺时间（must）：采纳，但没做站内信。
  - 轮次在发布时由 draw_at 定死，进配置哈希，复算脚本从快照算轮次。冻结在轮次时间减提前量时自动做，赶不上按公开规则顺延，并标「承诺迟到」。
  - 没做站内信，因为要新建一套消息系统，按「先保证能做出来」取舍。换成只追加、带链的公示日志，脚本用 --log 校验。能证明什么、不能证明什么，写进 design.md 和追问。
  - 不加新的发布规则，第 07 章不受影响。
- I5 先到先得标题和少卖（must）：采纳。
  - 标题改成失败路径，分桶降成一句。
  - FCFS 发售限定一个款式，省掉「用户桶」那一层。桶空了先从总池调，再跨桶调，加少卖不变量和倾斜分布压测。
  - 单 key 上限只做推算，不进简历。
- I6 取消竞态口径（must）：采纳。cancel_window.lua 写 cancelledAtMs，两边用同一个 Redis 时钟比较。提交到写标记之间那几毫秒单独报。验收改成「取消接口返回之后发起的登记」。
- I7 缓存设计（should）：采纳。
  - 主路径是发布即预热、状态变化时失效，逻辑过期放长到 10 分钟。
  - 用 DropCacheGuard 检测 Redis 换了进程，按库重建可见集合和取消标记。
  - 简历数字换成「取消后受理 0」「切主可见性错误 0」「每次登记查库次数」，穿透只当冒烟。env.txt 记往返延迟。
  - 缓存降为备选条目。
- I8 开售时段隔离（should）：部分采纳。隔离是主人定的，功能保留。
  - 敏感时段里，这场发售下的帖子规则判 PASS 也改成先审后发，模型暂停（并发可配）。
  - isolation 改测真正共享的资源：broker 确认 P99、Hikari 等待、RabbitMQ 磁盘写入，登记 QPS 只记录。
  - 「调用 0 次」不进简历，代价写成「帖子发出到可见的延迟」。
- I9 评测口径（should）：采纳。call_key 带评测编号，每次评测前清空 fd_ai_call，记命中旧记录的条数（必须为 0）。评测集先定稿再写规则，分 dev 和 test，规则只在 dev 上调，然后冻结版本；test 用另一套模板生成，抽查 50 条。构建阶段不调真接口，提示词不在评测数据上调。
- I10 规则检查场景和门槛（should）：采纳。场景写清楚：运营自由撰写、模板只能生成核心字段。加了两位管理员确认的放行（OVERRIDE），在 draw.json 和详情页公示。追问不讲 JSON 重试。
- I11 购买资格（should）：采纳。签发处集中限流，追问补上「脚本两步都调」，直打成功数只进冒烟和话术。TTL 数字只进话术，原因见 F22。
- I12 到期边界规则（should）：采纳，选「MySQL NOW(3) 和 expire_at 比」。回调的 UPDATE 带 expire_at > NOW(3)，不满足就退款。审计加第 7 项 paid_at ≥ expire_at，有效性门槛改成按 MySQL 时间分到期前、到期后两组统计。
- I13 分片在简历里的位置（should）：采纳。
  - 分片单独做一条备选条目（Feistel 订单号、迁移用时、分片代价的 P99 比值）。
  - 等价性只当迁移没丢行的证据。fd_draw_entry 按发售存，理由和另一种做法写进 design.md。同实例两个库的说法写进追问。
- I14 外壳覆盖（should）：采纳。加了演唱会 3 条、校园 2 条替换条目，各自标明替换主简历的哪一条。数字只出自 w1 的 skins 块，没跑就保留占位。skins 块加演唱会外壳下的 drill.sh 3 次。
- I15 hostcheck 和时长（should）：采纳，详见 F17。
- I16 分组冲突（should）：采纳，改成全部串行，详见 F4。
- I17 pickup（nit）：采纳。
  - 只进话术，猜码只当冒烟。
  - 改测两类失败的耗时分布，前端显示二维码，文本码作备用。
  - 解绑时用 user:tokens 索引删掉旧 token。
- I18 抽签数字（nit）：采纳。简历只留用时，逐条一致和篡改检出作为前提。国内摇号的例子要求先核实再讲，没核实的不写。

## 可行性视角
- F1 可见集合挡住现有路径（must）：采纳。加统一入口 DropChangeNotifier，publish、cancel、bench create/close、DevDataInitializer、测试夹具都走它。集合未命中时按 meta 里的 run_id 判断要不要先重建。另加一个「直接插库会 404」的测试。
- F2 不可变前提和 bench 改截止（must）：采纳。
  - 例外清单写进 design.md，bench close 也走统一入口，并把 config_hash 置空。
  - SYNC_DB 每次读库判截止（第 10 章写法不变），开抽前检查读库。验收加「bench close 后 1 秒内三种模式按新截止拒收」。
  - 去掉「提前 draw_at」的 bench 操作，原因是轮次由 draw_at 定。测试和压测建发售时直接把 draw_at 设近。
- F3 测试隔离（must）：采纳。walkfix 把 RegistrationStateReset 改成 TestStateReset，按前缀列表清理。加 schema.sql 和 test-drop-tables 的一致性测试。通用约束要求每个模块登记自己的表和前缀。
- F4 分组（must）：采纳，19 组每组一个模块。compose 锁改用 mkdir（macOS 没有 flock），由 walkfix 建。
- F5 分片的同一事务（must）：采纳。单物理 DataSource，分片表用带库名的表名访问；spike 加第 5 项回滚验证，不通就手写路由。
- F6 分片等价和「各分片打分」（must）：采纳。
  - 轮次由 draw_at 定，同一场发售的随机数不变。等价性改成重新冻结到 bench 专用的 round 99，比 entries.csv，再用原随机数复算。
  - 「各分片打分」改成「冻结时逐分片读，内存排序」。没照审查写 k 路归并，因为 entry_ref 是 HMAC，库里没法按它排序。
- F7 取消竞态（must）：同 I6。
- F8 cancelled 写在不存在的窗口上（should）：采纳。写 cancelled 时一起 PEXPIREAT；register.lua 先判 cancelled；warm 判窗口在不在时看 opensAtMs，有取消就拒绝预热。加了对应用例。
- F9 drill 冒烟（must）：采纳。改成 3 万人、第 5 秒切主、带 --sku-switch，检查切主落在主轮当中。另加真实 REPLICAOF NO ONE 的 slow 测试。
- F10 重启判定和夹具（should）：采纳。
  - 夹具 openedBeforeRedisStart() 按 uptime 现算。
  - 加 @Tag slow 和 make test-slow。
  - 实测矩阵覆盖三种情况。豁免规则放在开关后面，默认 false。
- F11 我的登记 SQL（should）：采纳。固定 3 条、不发 COUNT、返回 hasMore。第 1 条查库，没走可见集合，因为要列出已取消的发售。后面模块每加一个字段多一条 SQL，验收里的条数跟着改。
- F12 模块规模（must）：采纳。
  - walkfix 拆出 bench-scaffold。
  - draw 拆成 draw-core 和 draw-web；payment 拆成 payment-core 和 backfill。
  - ID 单独成 ids 模块，排在 payment 之前；分片拆成 shard-route 和 shard-migrate。
  - 两个外壳各拆成两块。
  - 没有继续往细拆，以「一个会话装得下」为准。
- F13 hostcheck 门槛（must）：采纳。
  - 不看 load average，改看 CPU 空闲和非 fairdrop 进程的 CPU 合计（排除自身进程树，agent 进白名单），阈值按基线定。
  - 运行中受干扰的标出来，整轮配对一起重跑，每次之间冷却 60 秒。
  - 加 caffeinate 和时钟差检查。
  - 总时长重估为 13–15 小时，分三段跑。
- F14 modes 的配置和成本口径（should）：采纳。
  - modes、drill 两块关掉缓存和登记限流，生效的开关记进 build.txt。
  - MySQL CPU 积分到 10 万行为止，嵌套顺序改为「轮 → 并发 → 模式」，加 A/A。
  - INSERT…SELECT 和取消判断仍在最终 jar 里，这一点写进风险，没做成开关。
- F15 限流 fail-open（should）：采纳。Redis 出错时放行；bench 下三类限流默认都关；加 Toxiproxy 测试。
- F16 击穿对照（should）：采纳。对照组改在 l1-enabled=false 下做，L1+L2 照实测写，等待时间可配，并记重建耗时。
- F17 DrawRunner（should）：采纳。
  - 加认领租约。写结果和改 DRAWN 放在同一个事务里，重试没有残留。
  - 公布后调 DropChangeNotifier.drawn。
  - e2e 用 FixedBeacon。
- F18 支付测试和压测（should）：采纳。
  - 测试不依赖定时任务，直接调 closeOne 加 CountDownLatch。
  - payment-race 按 MySQL 时间安排回调，递补截止设为开始后 3 分钟，结束条件写进脚本。
- F19 少卖和调拨热点（should）：采纳。
  - 加少卖不变量和倾斜分布压测。
  - 每个桶加调拨锁，从来源扣库存用 Lua 取 min，不用裸 DECRBY。
  - 订单 id 在调用脚本之前先生成。
- F20 pass 误伤率（should）：采纳。LoadGen 加用户思考时间分布（对数正态，写明是假设的），误伤率只进话术。
- F21 dev 默认要求公告（must）：采纳。application.yml 默认 true，dev、test、bench、e2e 设为 false；另加一条 required=true、用桩模型的走查。
- F22 评测独立性（should）：同 I9。isolation 只保留共享资源指标和调用条数；key 只传给 eval.sh。
- F23 dev 库迁移（should）：采纳。walkfix 建 db/migrations 和 make db-migrate（可重复执行，fairdrop 和 fairdrop_bench 两个库都跑），另加 check-migrations.sh。没有引入 Flyway，避免给课程加依赖。
- F24 --from 续跑（should）：采纳。结果先写 .partial，完成后改名并写 DONE；resume-metrics.yaml 生成 INDEX.md，缺文件或不变量不成立时退出码非 0。
- F25 订单号时机（should）：采纳。ids 模块排在 payment 之前，两种 profile 从一开始就用 Feistel 订单号，fd_order.id 由应用生成。
- F26 外壳和分片衔接（should）：采纳。
  - 改分片表时同时改 schema-sharded.sql。
  - 演唱会写死映射：一组一条分配，seats 记在分配上，用 uk_slot_rank 保证每组只分配一次，游标记 free_seats，事件键是被释放的分配 id。
  - 身份表跨库的问题用单连接事务解决。skins 块放在最后，标为可选。
- F27 简历格式（should）：同 I1。
- F28 猜码（nit）：同 I17。
- F29 测试基线（nit）：采纳。每个模块开工时把实跑的测试数记进 CHANGELOG（文档现在写的是 215 和 56）。database.md 4.4 第 5 步和第 3 节 FCFS 的 draw_at，在 payment-core 和 fcfs 里改正。
- F30 可复算的前提（nit）：采纳，做成公示日志，同 I4。

## 没有采纳或有改动的地方
- 站内信：没做，理由见 I4。
- 分片 k 路归并：改成内存排序，理由见 F6。
- 敏感时段改用并发上限、不暂停：没采纳为默认值。默认仍是暂停，同时改成先审后发，并发可配。理由是主人要求开售时段隔离；先审后发以后，暂停也不会让帖子在没审核的情况下可见。
- 「库是瓶颈」用 Toxiproxy 给 MySQL 加延迟：没采纳。compose 里 MySQL 前面没有 Toxiproxy 代理，改用 docker update 限核。

## 读材料时核实过的事实
- 测试数是 215 和 56。
- register.lua 先判窗口再比 run_id。
- BenchController、DevDataInitializer、测试夹具都是直接插 PUBLISHED 行。
- e2e 第 316–339 行会走「建草稿并发布」。
- dev 不执行 schema.sql。
- REPORT 4.5 的 after1–after3 主轮 202 占 81%–92%，对照组那次是 313。