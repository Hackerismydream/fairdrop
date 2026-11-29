# 模块 walkfix：走查问题修复（重启与核对模式、我的登记、换款式提示）和公共基础（迁移、测试隔离、compose 锁）

- 依赖（必须已经合进 main）：无
- 对应课程章节：第 12 章（问题 1、4）；第 10 章（问题 3）；第 04 章要知道多了一个索引
- 需求编号：REG-2, REG-4, REG-5
- 规模：M

## 任务说明

## 通用约束
- 仓库在 ~/code/fairdrop。从最新的 main 拉分支 feat/walkfix，做完 rebase 到 main，在本地合并，不推送。课程会话也在往本地 main 合并 course/ 下的章节：不改 course/ 下任何文件；README、docs 冲突时以 main 上的新内容为底；改了 README 或 docs 的标题，grep 一遍 course/ 里指向它的链接，在 CHANGELOG 里列出来。
- 整台机器只有一套 compose（项目名、端口固定，只有独立的 docker-compose 命令）。本模块建 compose 锁（见下），建好之后跑测试、起应用、跑压测都先拿锁。
- Maven：make test MVN_ARGS='-s ~/.cache/fairdrop-maven/settings.xml'，这个路径只在命令行里用，不写进仓库。
- 代码、文档、提交信息里不能出现公司名、公司邮箱、内网源、本机绝对路径、密钥；提交身份用仓库里已经设好的本地配置。合并前 grep 一遍新增内容。
- 测试不访问外网。
- 前端照 web/ 现有写法（React、Ant Design、TanStack Query、skins/ 文案），Playwright 走查补改动的页面，重截 docs/screenshots/ 里受影响的图。
- 文档中文、句子平实，不写金句，不写「不是 A，而是 B」这类对照句；没测过的数不写。
- 开工先跑 make test、make web-test，把测试数记进 CHANGELOG 当基线（docs 里现在写的是后端 215、前端 56，以实跑为准）；交付前 make test、make web-test、npm run e2e 全过。更新 docs/design.md、api.md、frontend.md、testing.md、database.md、benchmark.md、CHANGELOG.md。

## 先读
- docs/design.md「登记链路 v1」全部，重点是「切主之后：核对模式」「三种确认模式」「已知的不足」；docs/api.md；docs/frontend.md「登记结果的说法」；docs/testing.md「测试怎么模拟故障」；docs/database.md 第 1 节和 fd_registration；bench/REPORT.md 第 4 节。
- 代码：src/main/resources/lua/register.lua、warm_window.lua、verify_leave.lua；registration/RegistrationService.java、RegistrationGate.java、RegistrationVerifyRecovery.java、syncdb/SyncDbRegistrationService.java；测试 RegistrationTestBase、RegistrationStateReset、RegistrationFailoverSkuIntegrationTest、RegistrationVerifyModeIntegrationTest；src/test/resources/db/test-drop-tables.sql；web/src/pages/user/MinePage.tsx、RegisterPanel.tsx；bench/drill.sh、restore-redis.sh、prepare.sh；Makefile；docker-compose.yml。

## 范围
走查问题 1、3、4（问题 2「公开的发售详情接口」在 cache 模块做，那里要先有不带缓存的版本当压测基线），以及后面每个模块都要用的三样公共基础：数据库迁移、测试隔离、compose 锁。

## 公共基础 A：数据库迁移
- 现状：dev profile 不执行 schema.sql，建表只靠 MySQL 容器的初始化脚本，而它只在数据卷为空时执行；bench profile 每次启动执行 schema.sql，但里面全是 CREATE TABLE IF NOT EXISTS，加列、加索引到不了已有的库。
- 加 db/migrations/NNNN-<模块 id>.sql 和 make db-migrate：对 fairdrop、fairdrop_bench 两个库按文件名顺序执行全部迁移。每个文件必须可以重复执行：建表用 CREATE TABLE IF NOT EXISTS；加列、加索引、改 CHECK 先查 information_schema 再做（MySQL 8.4 没有 ADD COLUMN IF NOT EXISTS，可以在 0000-helpers.sql 里建几个辅助存储过程，也可以在执行脚本里判断，实现者选）。schema.sql 始终是最终形态，新卷上 init 已经建好，迁移全部是空操作。
- bench/prepare.sh 开头调 make db-migrate。
- 加 bench/check-migrations.sh：在同一个 MySQL 里建临时库，按 git 里上一版的 schema.sql 建表，跑两遍迁移，再和按当前 schema.sql 新建的库逐表比 SHOW CREATE TABLE，一致才退出 0，最后删掉临时库。
- 本模块的第一个迁移是 0001-walkfix.sql（下面的索引）。

## 公共基础 B：测试隔离
- RegistrationStateReset 改名 TestStateReset，按一个前缀列表 SCAN 删除 Redis db 1 的 key（现在是 reg:*，以后每个模块把自己的前缀加进来），原有的复位动作（测试队列、Toxiproxy、MySQL read_only、RabbitMQ 水位）保留，另把 Toxiproxy 的 redis-app 代理恢复到启用、upstream 指回 redis-master。
- 加一个单元测试：解析 schema.sql 里所有 CREATE TABLE 的表名，断言每一张都出现在 test-drop-tables.sql 里，并且 DROP 的顺序和依赖一致（没有外键，按文件里的先后即可）。

## 公共基础 C：compose 锁
- macOS 没有 flock。用 mkdir 原子建目录做锁：锁目录 $HOME/.cache/fairdrop-compose.lock，里面写 pid、命令、开始时间；拿不到就每 10 秒再试，最多等 30 分钟（参数可改）；持有进程已经不在时自动清掉。路径只在 Makefile 和 bench/lib.sh 里用 $HOME 展开，不写死。
- make test、make integration-test、make test-slow、make e2e、bench/app.sh 启动应用，都先拿锁。在 CHANGELOG 里提醒课程会话：起 compose 或 dev 应用前也拿这把锁（make lock-shell 打开一个持锁的子 shell）。

## 问题 1：Redis 重启后哪些发售进核对模式
现状（读 register.lua 得出，动手前先写测试确认）：脚本先判窗口，已截止返回 -2、未开放返回 -1，都走不到 run_id 比对，所以已截止的发售不受影响；窗口开着的发售，重启后第一个人登记就进核对模式；重启前预热、重启后才开放的发售，开放后第一个人登记时也进。最后一种是误报：旧进程没受理过这场发售的任何登记，没有东西可丢，却让所有人 202 到队列排空。
决定：
- 重启前窗口已经开着的发售，照旧进核对模式。AOF 是 everysec，崩溃重启可能丢最后一秒的写入，脚本分不清正常关机和崩溃，按会丢处理。这是想要的行为，代价写进 design.md。
- 重启后才开放的发售可以豁免：脚本发现 runId 不同，并且能确定当前进程是重启出来的、没当过从节点，并且 opensAtMs ≥ 当前进程启动时刻（now − uptime_in_seconds × 1000；uptime 向下取整，算出的启动时刻只会偏晚，判断方向是保守的），就只把 runId 改成当前进程，不写 verifySince。INFO 只在 runId 不同时多调，正常路径不变。
- 从节点被提升成主（切主）时保持现状：窗口开着的发售全部进核对模式。
- 「当过从节点」怎么判，先做实测：Redis 7.4.12、appendonly 开着，分别做 docker restart（正常关机）、docker kill 加 docker start（崩溃）、从节点 REPLICAOF NO ONE 三种情况，各记 INFO server 的 run_id、uptime_in_seconds 和 INFO replication 的 role、master_replid、master_replid2、second_repl_offset。注意主节点从 RDB 或 AOF 加载时可能把复制 ID 恢复进 master_replid2，所以不能预设哪个字段可用。命令和输出原样写进 design.md。
- 豁免规则放在开关 fairdrop.registration.verify.restart-exemption 后面，默认 false。实测能可靠区分三种情况，才在 application.yml 里改成 true，并写清楚依据；分不清就保持 false，只在「已知的不足」里写结论和证据，不为这个改拓扑。
- 对照组 REDIS_STREAM 不变；warm_window.lua 的「窗口不在、库里有行就从核对模式开始」不变；核对模式的退出条件不变。
- 测试夹具：RegistrationTestBase 加 openedBeforeRedisStart()，opens_at = Redis 时间 − uptime − 1 分钟（每次现算，不写死偏移）。现有 RegistrationFailoverSkuIntegrationTest、RegistrationVerifyModeIntegrationTest 用「把窗口的 runId 改成别的值」模拟切主，把这些发售的 opens_at 改用 openedBeforeRedisStart()，测试意图和断言不变。
- 新测试：(a) 集成测试覆盖三种发售（已截止、重启前已开、重启后才开），开关开、关各一组；(b) @Tag("slow") 的集成测试：真的 docker restart fairdrop-redis-master-1（AOF 在），验证三种发售的结果，结束后等主从恢复复制；(c) @Tag("slow") 的集成测试：真的对从节点执行 REPLICAOF NO ONE，并把 redis-app 切到从节点，断言窗口开着、opens_at 晚于从节点启动时刻的发售也进核对模式，结束后用 bench/restore-redis.sh 恢复。surefire 默认排除 slow，加 make test-slow 单独跑；slow 测试重启 Redis 会改变 uptime，所以必须单独跑，不和普通测试混在一起。
- 演练冒烟：bench/drill.sh BROKER_CONFIRM 1000 5 200 30000 local-smoke --sku-switch。第 5 秒切主保证切主落在主轮当中；脚本加检查：failover.json 里的切主时刻小于主轮用时，否则判冒烟失败。通过条件：sku-mismatch.csv 0 行，verify-mode.log 里有进入核对模式的一行，lost-users.csv 0 行。冒烟结果目录不提交。

## 问题 3：「我的登记」列表接口
- GET /api/users/me/registrations?page=&size=（登录，size 默认 20、最大 50），以库为准，按 created_at 倒序。返回 {items, page, size, hasMore}，不返回总数。每项：dropId、dropTitle、dropStatus（PUBLISHED、DRAWN、CANCELLED）、phase、skuId、skuName、acceptedAt。只列当前外壳的发售，取消的也列出来（前端标「已取消」）。
- 固定 3 条 SQL，不发 COUNT，不逐行查：第 1 条查当前外壳、状态是 PUBLISHED、DRAWN、CANCELLED 的发售（id、标题、状态、时间，几十行）；第 2 条 WHERE user_id = ? AND drop_id IN (…) ORDER BY created_at DESC LIMIT size+1 OFFSET …，多取一条判断 hasMore；第 3 条按这一页的 drop_id IN (…) 查款式。MyBatis-Plus 分页插件不要用在这里（它会多发 COUNT）。
- 加索引 idx_registration_user (user_id, created_at)（迁移 0001-walkfix.sql）。在 IN 列表有 30 个 id 的情况下 EXPLAIN，结果写进 database.md。
- 列表只有库里的行。去重位在、库里还没行的（处理中、核对中）仍从发售详情页的 /registrations/me 看；前端「我的登记」页的主体是这个列表，另外只对当前「登记中」的发售各调一次 /me，把处理中、核对中的显示在列表上方。
- 每一项给后续模块留可空字段的位置（抽签结果、订单状态），本模块不加。

## 问题 4：换款式 409 的提示
- detail 写款式名：你在这场发售已经选了「{款式名}」，登记后不能更换……；Problem Details 另带扩展字段 skuId、skuName（加法，旧字段不变）。
- 名字的来源：登记前「款式属于这场发售」那一步改成一次查出这场发售的全部款式（最多 20 个），后面从里面取；取不到时退回写 id。cache 模块进来后改走缓存。
- 核对模式下库里没行、换了款式的那个分支照旧不点名款式（Redis 里的首次款式可能不是最终的）。
- SYNC_DB 模式同样改。前端 RegisterPanel 用 skuName 显示。

## 不做
- 不改核对模式的退出条件和对照组；不做改款接口；列表不查 Redis。

## 要改的文档
- design.md：「切主之后：核对模式」的进入条件、实测矩阵、开关；「已知的不足」里「Redis 正常重启也会进核对模式」按实测结论改写。api.md：列表接口、409 的扩展字段。frontend.md「我的登记」。testing.md：TestStateReset、slow 测试、make test-slow。database.md：新索引和 EXPLAIN，迁移的约定（第 1 节加一段）。benchmark.md：drill 冒烟参数。CHANGELOG：行为变化（重启后才开放的发售不进核对模式，前提是开关打开）、迁移和锁的用法，写清楚给课程会话看，第 12 章里提到重启进核对模式的地方由它改。

## 验收标准

- make db-migrate 在新卷和旧卷上都能跑，重复执行无报错；bench/check-migrations.sh 退出 0
- TestStateReset 按前缀列表清 Redis；schema.sql 与 test-drop-tables.sql 一致性的单元测试通过
- compose 锁可用：两个 make test 同时启动时第二个等待，第一个结束后才开始
- design.md 有三种情况（正常重启、崩溃重启、REPLICAOF NO ONE）的实测命令和输出，以及开关默认值的依据
- 集成测试：已截止的发售重启后不进核对模式；重启前已开放的进；重启后才开放的在开关打开时不进、关闭时进
- slow 测试（真的重启、真的提升从节点）通过；make test 默认不跑它们
- 改 runId 模拟切主的现有测试用 openedBeforeRedisStart() 后全部通过，断言没改
- drill 冒烟（3 万人、第 5 秒切主、--sku-switch）切主落在主轮当中，sku-mismatch 0 行、lost-users 0 行、verify-mode.log 有进入记录
- GET /api/users/me/registrations 字段齐全、带 hasMore，只发 3 条 SQL（用 SQL 日志或计数断言），EXPLAIN 用上 idx_registration_user
- 换款式 409 的 detail 写款式名并带 skuId、skuName；核对模式下库里没行的分支不点名；SYNC_DB 同样
- 前端「我的登记」用新接口，RegisterPanel 显示款式名；Playwright 走查通过
- make test、make web-test、npm run e2e 通过，测试数和文档一致

## 要交付的压测或演练脚本（构建阶段只跑冒烟，不出正式数字）

不新写压测脚本。修 bench/drill.sh 的冒烟参数和切主时刻检查，跑一次 3 万人、第 5 秒切主、--sku-switch 的冒烟；新增 bench/check-migrations.sh（迁移检查，不出数字）。

## 对已有表和接口的改动

fd_registration 加索引 idx_registration_user (user_id, created_at)，不加列（第 04 章要知道多了这一个）。新增 db/migrations/ 目录和 make db-migrate、make test-slow、compose 锁。register.lua 的进入核对模式条件在开关打开时变化（接口不变）。新接口 GET /api/users/me/registrations。409 REGISTRATION_SKU_LOCKED 的 detail 文案变了，Problem Details 多 skuId、skuName（加法）。RegistrationStateReset 改名 TestStateReset。

## 这个模块要支撑的简历条目

最后统一压测时要靠这里的脚本测出下面的指标。脚本和数据口径要能直接测出它们。

### reg-confirm

- 草稿：登记洪峰与确认点：登记集中在开放后和截止前几分钟，「提示成功却不在名单里」属于公平性事故。用 Redis Lua 按 Redis 时钟判截止、BitMap 一人一签，登记经 RabbitMQ 落盘确认后才回成功，Redis 切主后只按库里的行回答成功。切主演练中，Redis 受理即成功的做法有 {a}–{b} 人提示成功却不在名单里，本方案 {0} 人；代价是切主后 {x}%–{y}% 的登记先回「处理中」，补登一轮后全部进了名单。
- 指标：每次演练两种模式各报五个数，都写进 drill-summary.json 和 INDEX.md：(1) 主轮 200 人数；(2) 主轮 202 人数；(3) 告诉了成功却不在名单里的人数 = 主轮和补登轮收到 200 的用户集合减去截止、开抽前检查 ready 之后 MySQL fd_registration 里这场发售的用户集合，逐人对账（lost-users.csv 行数）；(4) 补登后最终进名单的人数；(5) 最后一人第一次拿到 200 距主轮结束的秒数。简历里的 {a}–{b} 是 REDIS_STREAM 三次的 (3) 的最小到最大；{0} 要求 BROKER_CONFIRM 三次的 (3) 都是 0；{x}–{y} 是 BROKER_CONFIRM 三次的 (2)÷10 万。另报丢位后换款式：回了 200、回显的 skuId 和库里最终 sku_id 不一样的人数（sku-mismatch.csv 行数），只进话术。
- 怎么测：统一压测 w1 的 drill 块，在最终 jar 上跑，缓存和登记限流用 bench 开关关掉（build.txt 里记下生效的开关）。bench/drill.sh 复制延迟 1000ms、主轮第 20 秒先禁用 redis-app 和 redis-replication 两个代理再 docker kill 旧主、REPLICAOF NO ONE、代理切新主；并发 200、10 万人。BROKER_CONFIRM 和 REDIS_STREAM 交替各 3 次（B、R、B、R、B、R），丢位后换款式（--sku-switch）同样交替各 3 次。每次之前 hostcheck、之间冷却 60 秒；被标成忙的那次连同配对的另一种模式一起重跑。结果在 bench/results/w1/drill/<模式>-drill-r<轮>/ 和 <模式>-skuswitch-r<轮>/。条件：Apple M1 Pro 10 核 16GB，Colima 4 vCPU 6GiB，JDK 21 -Xms2g -Xmx2g。2026-11-28、29 的旧结果（加核对模式之前的代码，以及修复前 1795 人那一次）留在 bench/REPORT.md 当历史，不进简历。同一窗口的 modes 块给出代价数字（进话术，不进简历）：三种确认模式同轮配对的每千次登记 Com_commit、fsync 增量、MySQL 容器 CPU 秒、每请求应用 CPU 时间，以及 MySQL 容器限到 0.5 核时两种模式的 QPS、P99 和 202 数。
- 脚本：bench/drill.sh（已有，walkfix 修冒烟参数，bench-scaffold 接上结果目录约定并输出 drill-summary.json）；bench/run-mode-matrix.sh（bench-scaffold 新写，三种确认模式同轮配对、库侧成本、MySQL 限核对照、A/A 噪声组）；bench/window.sh 的 drill、modes 两块。
- 面试官会追问：
  - 为什么不直接同步写库？——答：按 modes 块的同轮配对说：同步写库每次登记一次提交、一次 fsync，本方案批量提交，每千次登记 fsync 从 {p} 降到 {q}；MySQL 限到半核时同步写库 P99 {r}、本方案 {s}。如果这台机器上同步写库端到端更快，照实说「这台笔记本上同步写库更快，代价是库要扛全部峰值」，不讲倍数
  - broker 确认要等几百毫秒，为什么不用 Redis WAIT？——答：WAIT 只保证从节点内存里有，整组掉电还会丢；Redis 和 MQ 两份数据之间断了还要补偿；确认是异步回调，请求线程不阻塞
  - 对照组每次丢的人数为什么正好等于切主那一刻 Stream 还没投递的条数？——答：受理即成功的登记只在旧主内存和 Stream 里，切主时没复制过去、没投递的那部分跟着旧主丢了
  - 两边当时各有多少人拿到 200？——答：直接给五个数，承认本方案切主后大量 202，但 202 的人补登后全部进了名单，对照组全是 200 却丢了人
  - 核对模式的代价是什么？——答：从切主后第一次登记到队列排空后静置期结束，新登记都回 202、要补登一轮，演练里最后一人拿到 200 比主轮结束晚 {t} 秒
  - 演练为什么要先断开复制链路再 kill？只 kill 会怎样？——答：只 kill 时旧主在关闭前可能把最后的写入同步完，测不出丢失（bench/results/leak-check/result.txt）
  - Redis 正常重启也会进核对模式吗？——答：按 walkfix 的实测结论回答：开关打开时，重启前窗口已开的进、重启后才开放的不进；开关没打开时照实说都会进
  - RabbitMQ 是单节点 classic 队列，确认只说明一个节点写了盘，生产上怎么做？——答：quorum 队列多数派确认，代价是延迟更高

## 另外要带上的

**第一批构建顺手带上的小改动**（写课程时发现的，都不改行为）

1. **代码注释里的开发进度用语**，改成直接描述代码在做什么：
   - AdminDropService「抽签（后续章节）」；
   - ClockConfig「后续章节」；
   - DropController「后续「登记洪峰」一章」；
   - schema.sql 里的「后续章节」，以及文件头的「主键这一批用自增」；
   - DropStatus 里 DRAWN 的注释；
   - ChineseIdNumber、UserController、QuotaBucketing、FulfillmentMethod、TrendyToyQuotaBucketing、TrendyToyFulfillmentMethod 里的「这一批」；
   - 下面这些位置的「这一批」「这一版」：UserService:62、StoreService:29、RegistrationService:63、RegistrationGate:263、register.lua:52 和 :79、application.yml:65、pom.xml:41。

   register.lua:52 被第 12 章摘了，改完以后要把提交号告诉写课程的那个聊天。
2. **dev 用的 pepper**：从 application-dev.yml 里拿掉写死的值，改成只引用 `${FAIRDROP_...}` 环境变量；默认值放进 .env.example 和 Makefile。没设这个变量时，启动直接报错，并说明怎么设。docs/getting-started.md 跟着改；第 02、09 章由写课程的那个聊天同步。我的决定是改，理由是第 09 章教读者「HMAC 密钥只从环境变量读，不进仓库」，参考项目自己得做到。
3. 「改了角色要重新登录才生效」是已知行为，不改。


## 另外要带上的（第 10 章写课时发现，后补进来）

下面四条也算 walkfix 的验收标准：
- application.yml:77 的注释写着「登记链路（第 3 章：登记洪峰与截止对账）」，章号已经过时。代码注释里一律不写章号。
- 「后续章节」这类写课过程中的说法，除了上面清单列的，还有这些：ClockConfig.java:10、RegistrationWindowWarmer.java:25、AdminDropService.java:21、DropStatus.java:12、StoreService.java:16 和 :29、Store.java:9、StoreForm.java:22。全部改成直接描述代码在做什么。改完在 src/ 下 grep「后续章节」「这一批」「这一版」「第 [0-9]+ 章」，结果应该为空。
- **行为修正**：POST 登记时传 `"skuId":1.5`，现在 Jackson 默认把它转成 1，照常登记。应该回 400：关掉 DeserializationFeature.ACCEPT_FLOAT_AS_INT，或者在字段上做校验，二选一。加测试。
- **行为修正**：请求体类型不对（例如 `"skuId":"abc"`）时，400 响应里没有 `code` 字段，其他错误都有。补上统一的 code（例如 INVALID_REQUEST_BODY，按现有命名来），加测试。
- 后两条改的是行为，第 06 章写到了现在的表现。在报告的 courseNotes 里写明改了什么、新的 code 叫什么。
- 再加 3 处注释和代码对不上，要按代码改（第 12 章的诊断查出来的，改之前自己再核一遍）：
  - RegistrationController.java:46 写着「请求线程发完消息就归还给 Tomcat」。ffe02a6 以后，消息改由发送线程池发，请求线程不发消息。BrokerConfirmPublisher.java:32 和 docs/design.md:151 的写法是对的。
  - readiness/RabbitQueueProbe.java:18 写着「默认配置下管理 API 最长约 5 秒还显示 0」。design.md:236–237 的实测是：默认配置 4.23–9.27 秒；约 5 秒是 compose 里设了 collect_statistics_interval = 1000 以后的数。
  - schema.sql:87–88、94 把 accepted_at 写成「服务端受理时间」「服务端时钟」。实际取值看确认模式：SYNC_DB 用应用的 Clock；BROKER_CONFIRM 和 REDIS_STREAM 记的是 Redis 受理时的时间（见 RegistrationMessage.java 和 design.md:25）。注释按模式分开写。第 88 行的「后续章节」也一起改掉。
