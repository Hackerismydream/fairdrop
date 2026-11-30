# 模块 cache：发售详情接口与两级缓存（含取消即时生效、Redis 换进程后重建）

> **第四版里 cache 是备选，排在最后；这份写在 draw-core 之前，开工前要按 draw-core 合并后的代码改（计划待定 D1），不要照这份做。** 见 `docs/handoff/2026-11-30-plan-v4.md`。

- 依赖（必须已经合进 main）：bench-scaffold
- 对应课程章节：第 13 章 发售页缓存
- 需求编号：DROP-1, DROP-6
- 规模：L

## 任务说明

## 通用约束
- 仓库在 ~/code/fairdrop。从最新的 main 拉分支 feat/cache，做完 rebase 到 main，在本地合并，不推送。不改 course/ 下任何文件；README、docs 冲突时以 main 上的新内容为底；改了 README 或 docs 的标题，grep 一遍 course/ 里的链接，在 CHANGELOG 里列出来。
- 整台机器只有一套 compose（项目名、端口固定，只有独立的 docker-compose 命令）；跑测试、起应用、跑压测之前先拿 compose 锁（make 里的 lock 目标）。
- Maven：make test MVN_ARGS='-s ~/.cache/fairdrop-maven/settings.xml'，路径只在命令行里用。
- 代码、文档、提交信息里不能出现公司名、公司邮箱、内网源、本机绝对路径、密钥。合并前 grep 一遍。
- 测试不访问外网。
- 改表要交 db/migrations/ 下可重复执行的迁移文件、更新 test-drop-tables.sql；新的 Redis key 前缀登记进 TestStateReset 的前缀列表（本模块：drop:cache:、drop:visible:、drop:rebuild:）。
- 压测脚本只在 bench profile 上跑，用 bench/lib.sh 的 bench_begin、bench_end，在 bench/window.sh 里加 cache 块，在 bench/resume-metrics.yaml 里登记指标；构建阶段只冒烟，结果放 bench/results/local-*。
- 前端照 web/ 现有写法，不放假数据和占位页面；Playwright 走查补新页面，重截受影响的截图。
- 文档中文、句子平实，不写金句，不写「不是 A，而是 B」这类对照句；没测过的数不写。
- 开工先跑 make test、make web-test 记基线；交付前 make test、make web-test、npm run e2e 全过。更新 README「功能」（「发售页缓存」挪到「已实现」）、requirements.md 状态、database.md、architecture.md、design.md、api.md、testing.md、frontend.md、benchmark.md、CHANGELOG.md。

## 先读
- docs/requirements.md DROP-1、DROP-6；docs/design.md「已知的不足」第一条（每次登记 3 次按主键查库）、「管理接口的设计」里发布预热和「取消不动 Redis」、「和黑马点评的差异」里逻辑过期返回 null 那条；docs/testing.md。
- 代码：drop/DropController.java、DropQueryService.java、DropView.java、AdminDropService.java（publish、cancel）；registration/RegistrationService.java、RegistrationGate.java（warm）、syncdb/SyncDbRegistrationService.java；lua/register.lua、warm_window.lua；bench/BenchController.java（create、close）；dev/DevDataInitializer.java；测试 RegistrationTestBase.createDrop；web/src/pages/user/DropDetailPage.tsx。

## 范围
1. 公开的发售详情接口（走查问题 2）。2. 发售状态变化的统一入口。3. 两级缓存。4. 登记链路读发售、款式改走缓存（BROKER_CONFIRM、REDIS_STREAM）。5. 取消即时生效。6. Redis 换进程后重建。7. 多实例 L1 失效。8. 压测脚本。

## 1. 详情接口
GET /api/drops/{id}，@PublicApi，返回和列表里一项相同的 DropView（标题、外壳、三个时间、付款窗口、阶段、款式名和名额）加 serverTime；草稿、已取消、别的外壳都 404 DROP_NOT_FOUND。先写不带缓存的版本，fairdrop.cache.enabled=false 时走它，这是压测的「改之前」。前端 DropDetailPage 改用它，取消后的详情页显示「这场发售已取消」（由 404 推出）。

## 2. 统一入口 DropChangeNotifier
- 方法：published(dropId)、cancelled(dropId)、drawn(dropId)、timesChanged(dropId)。在同一处维护可见集合、写或删 L2、发失效消息。
- 凡是写 PUBLISHED 或改已发布发售的时间的路径都必须调它：AdminDropService.publish、cancel；BenchController.create、close；DevDataInitializer；测试夹具 RegistrationTestBase.createDrop（只改夹具，断言不动）；以后的 DRAWN（draw 模块调）。
- 加一个测试：直接往库里插 PUBLISHED 行、不调入口时详情接口 404，测试名写明用意，提醒以后的人。

## 3. 两级缓存
- 发布以后发售内容不可变（DROP-4），会变的只有状态（发布、取消、DRAWN），以及 bench 的 close 改截止时间。缓存在这些时刻经统一入口失效。design.md 写明不可变的例外清单（bench close，以及以后任何改时间的接口都必须调统一入口），以及以后允许改已发布发售时缓存和登记窗口要怎么改。
- 缓存对象：「发售详情（含款式）」和「当前外壳可见的发售 id 集合」。
- 主路径：发布时预热进 L2（published 写 L2），状态变化时失效。
- L1：Caffeine，最多 1000 条，写入后 5 秒过期，用 cache.get(key, loader) 合并同一实例里同一个 key 的并发加载。
- L2：Redis String 存 JSON，带逻辑过期时间 expireAtMs，默认 10 分钟（只给失效消息丢了时兜底）；物理 TTL = 逻辑过期 × 3 再加 0–20% 的随机量。
- 击穿：L2 没有值或逻辑过期时，SET NX PX 3000 拿重建锁；拿到的线程回源、写 L2、发失效消息；没拿到的线程：L2 有旧值就返回旧值；完全没有值就每 20ms 查一次 L2，最多等 fairdrop.cache.rebuild-wait-ms（默认 200），还没有就自己回源。不返回空（这是对原版问题的修正）。记重建耗时。
- 穿透：Redis SET drop:visible:<skin> 精确记可见的发售 id；另一个 key drop:visible:<skin>:meta 记建集合时的 Redis run_id 和时间。集合未命中时，meta 在且 run_id 等于当前 Redis 进程，直接 404、不查库；meta 不在或 run_id 不同，先按库重建再判断。不缓存空值。不用布隆过滤器：集合小、没有误判、能删除；design.md 写明 id 多到什么量要换成布隆过滤器以及误判率怎么算。
- Redis 不可用：L2 和集合读失败时直接回源，回源用一个全局并发上限（Semaphore，默认 20）保护 MySQL，超了回 503；L1 照常。不做多级降级开关。
- 多实例 L1 失效：状态变化提交后 PUBLISH cache:drop:invalidate <dropId>，各实例订阅后删自己的 L1；订阅断开期间消息会丢，靠 L1 的 5 秒过期兜底。展示层最长不一致 5 秒，登记不受影响（见 5）。
- 用户：登记时查用户是为了实名状态。实现者在「实名状态放进 token Hash（绑定实名时更新这个用户的 token）」和「用户缓存（绑定实名时删）」之间选；约束：实名之后马上登记必须能过，不能被缓存挡成 403。
- 指标：Micrometer 记 L1、L2 命中，回源次数，重建次数和耗时，/actuator/metrics 能看。
- 只在 bench profile 生效的对照开关：fairdrop.cache.enabled、fairdrop.cache.l1-enabled、fairdrop.cache.rebuild-lock-enabled。

## 4. 登记链路
- BROKER_CONFIRM、REDIS_STREAM 读发售和款式走缓存；walkfix 加的「一次查出全部款式取名字」改从缓存取。
- SYNC_DB 保持第 10 章的写法：每次按主键从库里读发售（截止判断用的时间不会是旧的），只把 INSERT 改成带状态条件（INSERT … SELECT … WHERE 发售 status = PUBLISHED，或同等做法，实现者选），要求取消提交之后不再有新行。可重复读隔离级别下这条 INSERT 会给 fd_drop 这一行加共享锁，和取消的排他锁互斥，design.md 写一句。
- 开抽前检查读截止时间一律读库。

## 5. 取消即时生效
- 能不能登记以 Redis 登记窗口为准，缓存只给展示和登记前的预检用。
- 取消：库里条件更新提交之后，执行新脚本 cancel_window.lua：HSET cancelled=1、cancelledAtMs=Redis TIME，PEXPIREAT 到截止后 30 天（窗口 Hash 不在时也照写，并带上这个过期时间），返回 cancelledAtMs；写失败重试 3 次，还失败记 error，并在开抽前检查和管理端显示「取消没有同步到 Redis」。cancelledAtMs 写进日志和管理端的发售详情。
- register.lua 在判窗口在不在（-3）之前先判 cancelled，返回新的结果码，接口回 404 DROP_NOT_FOUND。
- warm_window.lua：判断窗口是否已在时看 opensAtMs 字段，不把只有 cancelled 的 Hash 当成窗口；发现 cancelled 就拒绝预热，返回取消码。
- design.md 里「取消不动 Redis」一段改写，并写明：库已取消、Redis 还没写标记的那几毫秒里受理的登记会落库，但发售已是 CANCELLED，不会开抽。

## 6. Redis 换进程后重建
- DropCacheGuard 每 5 秒（可配）和应用启动时读 INFO server 的 run_id，和 meta 里记的不同（切主或重启）就：按库重建各外壳的可见集合；对库里 CANCELLED、窗口还在的发售重新执行 cancel_window.lua；删掉全部 drop:cache:*。
- 这样切主前 1 秒内发布的发售在新主上仍可见，切主前 1 秒内取消的仍拒收。

## 测试
- 单元：逻辑过期、TTL 随机量、锁超时、等待超时后自己回源。
- 集成：未命中回源重建不返回空；逻辑过期返回旧值并只重建一次；L1 关掉时并发 200 个请求冷启动同一 id 回源 1 次（测的是重建锁）；L1 开着时同样断言（测的是 Caffeine 合并）；不存在的 id 不查库；直接插库不调统一入口会 404；取消后同一实例和另一个实例 1 秒内都 404；取消接口返回之后发起的登记全部 404 且不落库（三种确认模式各一个用例）；窗口不在时取消，再登记，404 且库里没有行；bench close 之后 1 秒内三种模式都按新的截止时间拒收；把 meta 的 run_id 改掉模拟换进程，可见集合和取消标记按库重建；Redis 断开（Toxiproxy 禁用 redis-app）时详情接口照样返回、回源并发不超过上限。
- 两个实例：集成测试里用 SpringApplicationBuilder 再起一个上下文（不同端口、共用 Redis），测 Pub/Sub 失效。

## 压测脚本（bench/cache-bench.sh）
- 取消竞态：10 万人并发 200 登记，第 20 秒调取消；统计受理时间 ≥ cancelledAtMs 的 200/202 条数（期望 0），以及受理时间在库提交时刻和 cancelledAtMs 之间的条数（单独报）。
- 切主可见性：复用 drill 的拓扑操作，复制延迟 1 秒，切主前 500ms 内发布一场、取消一场，切主后检查前者可见可登记、后者拒收，计错误次数。
- 登记：10 万人并发 200，缓存开、关同轮配对；记 Com_select 增量算每次登记查库次数。
- 击穿：两个实例（8080、8082，第二个不做 BenchSeeder），删掉这场发售的 L2、重启两个实例清空 L1，2000 个并发 GET 同一 id，读两个实例的回源计数之和；在 l1-enabled=false 下重建锁开、关各测；记重建耗时，超过等待上限的那次标出来。
- 详情 GET：并发 200 跑 60 秒，不加缓存、只有 L2、L1+L2 三种。LoadGen 加 GET 压测模式。
- 穿透：10 万次随机不存在的 id，只当冒烟。
- 每个用例小规模冒烟一次；正式次数在统一压测里定（每种 3 次）。window.sh 加 cache 块，resume-metrics.yaml 登记 alt-cache 的指标。

## 验收标准

- GET /api/drops/{id} 对草稿、已取消、别的外壳回 404，其余返回和列表一致的字段加 serverTime；cache.enabled=false 时不经过任何缓存
- 所有写 PUBLISHED 或改时间的路径都经 DropChangeNotifier；直接插库不调入口会 404 的测试在
- 集成测试：L1 关掉时冷启动并发 200 回源 1 次；不存在的 id 回源 0 次；逻辑过期返回旧值并只重建一次；未命中不返回空
- 两个应用上下文：A 取消后 B 在 1 秒内 404
- 三种确认模式下，取消接口返回之后发起的登记都是 404，库里没有新行；窗口不在时取消也拒收
- cancel_window.lua 记下 cancelledAtMs；warm_window.lua 不会把已取消的窗口重新预热
- 模拟 Redis 换进程后，可见集合和取消标记按库重建
- bench close 之后三种模式按新截止时间拒收；SYNC_DB 每次读库判截止
- Redis 不可用时详情接口照样可用，回源并发不超过上限
- 实名之后马上登记不会 403
- bench/cache-bench.sh 冒烟能跑通全部用例，结果只在 local- 目录，已加入 window.sh 的 cache 块并登记指标
- design.md 写明：不可变和它的例外、为什么不用布隆过滤器、L1 最长不一致 5 秒、能否登记以 Redis 为准、取消前后那几毫秒的窗口

## 要交付的压测或演练脚本（构建阶段只跑冒烟，不出正式数字）

bench/cache-bench.sh：取消竞态（同一个 Redis 时钟下取消后被受理的登记数）、切主可见性错误数、登记开关缓存的每次查库次数和 P99、击穿回源次数（L1 关掉时重建锁开关对照）、详情接口三种缓存配置的 QPS 和 P99；穿透只当冒烟。构建阶段只冒烟。

## 对已有表和接口的改动

表结构不变。Redis 登记窗口 Hash 多 cancelled、cancelledAtMs 字段，register.lua 多一个结果码（取消 → 404），warm_window.lua 遇到取消拒绝预热，新脚本 cancel_window.lua；取消接口现在会写 Redis（design.md「取消不动 Redis」要改）。新公开接口 GET /api/drops/{id}。新增 Redis key：drop:cache:<id>、drop:visible:<skin>、drop:visible:<skin>:meta、重建锁，频道 cache:drop:invalidate。SYNC_DB 的 INSERT 带上发售状态条件。BenchController、DevDataInitializer、测试夹具改为经 DropChangeNotifier。

## 这个模块要支撑的简历条目

最后统一压测时要靠这里的脚本测出下面的指标。脚本和数据口径要能直接测出它们。

### alt-cache

- 草稿：【备选，替换第 4 条】发售页缓存：开售那一刻所有人刷新同一场发售。利用发布后内容不变，发布时预热进 Redis，各实例用 Caffeine 再缓存一层，只在发布、取消、开奖三种状态变化时经 Pub/Sub 失效；能否登记以 Redis 登记窗口为准，取消用 Lua 写标记并记下 Redis 时间，Redis 换进程后按库重建可见集合和取消标记。取消之后被受理的登记 {0} 条，切主后可见性错误 {0} 次，每次登记查库从 {3} 次降到 {x} 次。
- 指标：(1) 取消后受理数 = 受理时间（Redis 时间）≥ cancelledAtMs（取消脚本写下的 Redis 时间）的 200/202 登记条数，两边同一个钟；库已取消、Redis 还没写标记那几毫秒里受理的条数单独报，作为已知窗口；(2) 切主可见性错误 = 切主前 1 秒内发布的发售在切主后不可见的次数 + 切主前 1 秒内取消的发售在切主后还能登记的次数；(3) 每次登记查库次数 = 主轮 Com_select 增量 ÷ 请求数（BROKER_CONFIRM）。击穿回源次数照实测写（1 或 2），不预设。
- 怎么测：w1 的 cache 块：bench/cache-bench.sh。取消竞态 3 次（10 万人并发 200 登记，第 20 秒调取消接口）；切主可见性 3 次（复制延迟 1 秒，切主前 500ms 内发布一场、取消一场）；登记缓存开、关交替各 3 次（同时记 Com_select 增量和 P99）；击穿在 l1-enabled=false 下重建锁开、关交替各 3 次，L1+L2 冷启动单独 3 次；详情 GET 并发 200 跑 60 秒，不加缓存、只有 L2、L1+L2 交替各 3 次。两个实例在 8080、8082。每个结果目录的 env.txt 记 Redis PING 和 MySQL SELECT 1 的往返延迟。结果在 bench/results/w1/cache/。
- 脚本：bench/cache-bench.sh（cache 模块）；LoadGen 的 GET 压测模式
- 面试官会追问：
  - 数据不变、量又小，发布时预热进 Redis 不就行了？——答：主路径就是这样：发布预热、三种状态变化时失效；逻辑过期放长到 10 分钟，只给失效消息丢了时兜底
  - L1 和 L2 最长不一致多久？Pub/Sub 消息丢了怎么办？——答：L1 写入后 5 秒过期兜底，登记不受影响，因为能否登记看 Redis 窗口
  - Redis 切主丢了可见集合或取消标记怎么办？——答：定时检测 Redis 进程换了，按库重建
  - 为什么不用布隆过滤器？——答：发售只有几十场，精确集合没有误判、能删除；id 多到什么量要换、误判率怎么算写在 design.md
  - Redis 挂了怎么办？——答：直接回源，全局并发上限保护 MySQL，超了回 503
  - 倍数为什么要连同往返延迟一起写？——答：这台机器上应用经端口转发连容器，回源延迟被放大
