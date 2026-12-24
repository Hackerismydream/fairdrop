# 测试

后端用 JUnit 5，分单元测试和集成测试；前端用 Vitest 和 Playwright。CI 怎么跑见文末。

## 跑测试

```bash
make test                       # 创建一次性中间件，运行本机 Maven，结束后清理
make test MVN_ARGS="-s <settings 文件>"
```

宿主需要 Python 3、OpenSSH 客户端（含 ssh-keygen）、JDK 21、Maven、Docker 和支持 `!reset` 的 Docker Compose。默认、集成、stress 和 slow 入口分别为每次调用创建一个随机命名的私有 Compose 项目。五项中间件使用新卷和内部网络，另外一个小容器承载 SSH 转发。测试进程连接启动器持有的随机回环端口。转发通过 `docker exec` 固定到该项目的容器 ID，服务没有发布宿主端口。

定向执行使用 `scripts/test-instance.py mvn -Dtest=AgentPoolOwnershipIntegrationTest test`。也可用 `scripts/test-instance.py sh` 打开一次性测试 shell 并串行运行多条 Maven 命令。启动器在命令退出后清理本项目。直接启动实库测试若缺少活动实例证明，会在建连与 SQL 初始化前失败；单元测试仍可独立执行。

> `~/.m2/settings.xml` 配了内网镜像、下载很慢或卡住的话，换一份只连 Maven Central 的 settings 跑，写法见 [faq.md](faq.md#maven-下载卡住或者走了内网镜像)。下面的命令都一样，加上 `-s <settings 文件>` 就行。

默认套件包含单元、架构和集成测试。参数化测试按每组参数计数。另有 4 项 stress 测试和 3 项 slow 测试单独运行（见[登记压力测试](#登记压力测试)和 [slow 测试](#slow-测试)）。

门店和发售管理用例包括 `AdminStoreIntegrationTest` 30 项、`AdminDropIntegrationTest` 36 项和 `PublishRulesTest` 7 项。`SkinApiIntegrationTest` 的 24 项中有 8 项通过真实 HTTP 发送原始路径，覆盖 Tomcat 的路径处理。`MyRegistrationVerifyingIntegrationTest` 的 2 项覆盖 `/me` 的 `verifying` 字段。故障注入的测试要等确认超时、重发冷却、消费者重连、核对模式的静置期，占了大部分时间。

集成测试起真实端口的 Tomcat，用 MockMvc 或 HTTP 调接口；MySQL、Redis、RabbitMQ 都是 compose 起的真实实例：

- MySQL 用 `fairdrop_test` 库。每个测试上下文启动时先删表，再按 `schema.sql` 重建，所以测的就是仓库里这份表结构。
- Redis 用 db 1。手机号每次随机生成，重复跑不会撞上 60 秒的发码冷却。
- RabbitMQ 使用本次项目的 broker、Toxiproxy 代理和以 `.test` 结尾的测试队列。登记队列每个测试上下文各有一套，名字里带随机串：上一个测试类留下的消费者和队列统计，不会影响下一个。
- 每个测试上下文启动时，`TestStateReset` 按前缀列表 `REDIS_PREFIXES`（现在只有 `reg:`）SCAN 删掉 Redis db 1 的 key，并清空测试队列。表重建后发售 id 从 1 重新开始，不清的话上一轮的登记窗口会冒充新发售的。新模块在 Redis 里存了按 id 编号的数据，就把自己的前缀加进这个列表。
- 测试类默认共用一个 Spring 上下文。改了配置的类（`@TestPropertySource`、`@DynamicPropertySource`、`@MockitoSpyBean`、`@Import` 等）会另起一个，要加 `@DirtiesContext`，跑完就关掉，否则它的消费者和定时任务会一直跑到整轮结束。单元测试 `TestContextIsolationTest` 会查漏加的。
- 造发售、算截止时间用注入的 `Clock`，不直接调 `LocalDateTime.now()`：业务时区是 Asia/Shanghai，跑测试的机器可能是 UTC。
- 单元测试 `TestDropTablesTest` 检查 `schema.sql` 里的每一张表都在 `test-drop-tables.sql` 里，删表顺序是建表顺序倒过来。加表时忘了加进删表脚本，这个测试会失败。
- 都不碰开发数据。

每次创建 Spring 上下文时，守卫对照活动启动器和 Docker 的容器 ID、项目标签、私有网络及路由记录，核验最终 JDBC 主机、端口和 `fairdrop_test` 库名。Redis、RabbitMQ、管理 API、直接 JDBC 和故障注入工具也使用本次实例。普通退出或 Ctrl-C 后，启动器删除该项目的容器、网络、卷和临时转发密钥。若宿主崩溃，先从启动输出核对随机项目名和 Docker 资源标签，再清理该项目。

只跑单元测试（不需要起 compose）：

```bash
make unit-test
```

只跑集成测试可执行 `make integration-test`。用 make 的话分别是 `make test`、`make unit-test`、`make integration-test`，Maven 参数放进 `MVN_ARGS`，比如 `make test MVN_ARGS="-s ~/central-settings.xml"`。

### 登记压力测试

`make stress-test` 在一次性实例中单独执行 4 个标有 `@Tag("stress")` 的集成测试。默认的 Maven 和 Make 测试使用同一组功能断言和较小的请求数。压力测试验证原负载下的响应状态、入库结果及冷却期上限，沿用 test profile 的 1.5 秒 broker 确认时限。

| 场景 | 默认套件（请求数 / 并发数） | stress（请求数 / 并发数） |
| --- | ---: | ---: |
| BROKER_CONFIRM，不同用户登记，最终每人 200 并入库 | 50 / 16 | 1000 / 200 |
| BROKER_CONFIRM，同一用户重复登记，最终只有一行 | 16 / 16 | 200 / 200 |
| 消费者暂停时，同一用户重试受重发冷却限制 | 16 / 16 | 200 / 200 |
| SYNC_DB，不同用户登记，最终每人 200 并入库 | 50 / 16 | 200 / 50 |

输出列出各场景首次 200、202、503 数，以及重试轮数、人数。从首次 503 起，客户端在 15 秒预算内按 `Retry-After` 重交；重交拿到 202 时等确认时限加 500ms 再交。孤立的首次 202 沿用原断言。不同用户最终各得 200，每人的受理时间与数据库行一致，BROKER_CONFIRM 同时核对位数。同一用户的请求保留一行和一个位。冷却窗口数为最早请求发出到最晚响应收齐的耗时除以冷却期，向下取整后加一。消费者开启时检查本场发售的发布数，消费者暂停时检查队列增量，两者均须落在 1 到窗口数之间。所有场景要求 500、`ASYNC_TIMEOUT` 为零。不同用户首次 503 超过 5% 时压力测试报错；正式数字取空闲窗口，忙机冒烟超限记入 D16。

常规套件对 `redis-app` 注入 2500ms 下行延迟，覆盖鉴权读超时和登记脚本已经执行但回复丢失。同一场景把冷却从测试默认的 1.5 秒延到 4 秒，可观察 503、202、200 三次响应，最终落库时间取自第一次执行脚本。

```bash
make stress-test MVN_ARGS="-s <settings 文件>"
```

### slow 测试

带 `@Tag("slow")` 的测试会真的动整套 compose 共用的 Redis：`pom.xml` 里 surefire 默认排除 `slow` 和 `stress`（属性 `excludedGroups`），`mvn test`、`make test`、`make integration-test`、`make unit-test` 都不跑它们。单独跑：

```bash
make test-slow MVN_ARGS="-s <settings 文件>"   # 拿锁，mvn test -Dgroups=slow -DexcludedGroups=
```

`RestartExemptionRealRedisSlowTest` 和 `ReadOnlyRegistrationSlowTest` 覆盖三种情况。

| 测试 | 做法 | 断言 |
|---|---|---|
| 真的重启主节点 | 三场发售：已截止、开放时间早于 Redis 启动、30 秒后才开放，重启前都预热；`docker restart fairdrop-redis-master-1`，等应用重连、AOF 读完 | 窗口还记着旧进程；已截止的 409 截止、不进核对模式；早于启动的 202、进核对模式；重启后才开放的（开关打开）200、不进核对模式、窗口认下新进程；最后等从节点重新连上 |
| 真的提升从节点 | 3 秒后开放的发售预热，等窗口复制到从节点、到了开放时间；从节点 `REPLICAOF NO ONE`，Toxiproxy 把 `redis-app` 指到它 | 新用户 202、进核对模式（开放时间晚于两个进程的启动，靠复制信息认出来）；最后让本次实例的副本重新复制，`redis-app` 指回主节点 |
| 从节点保持只读 | 等 token、窗口均复制，按 run_id 确认应用连到了副本后登记 | EXPIRE 失败仍认出身份；登记 WARN 命中 RedisReadOnlyException，回 503；恢复代理并按 run_id 确认连回主节点 |

slow 测试会改变本次实例中 Redis 的 uptime 和主从状态，因此单独执行。

### compose 锁

开发演示和 bench 使用固定项目与端口。操作这套环境前先拿共享锁。独立的后端实库测试由启动器管理。

- 锁是目录 `$HOME/.cache/fairdrop-compose.lock`（macOS 没有 `flock`），里面写持有进程（pid 和它的启动时刻）、命令和拿锁时间。拿锁时先建一个临时目录、把这几样写好，再用 `rename(2)` 把它改名成锁目录：锁目录已经在时改名失败，所以同一时刻只有一个进程拿得到，锁也不会有「目录建出来了、还没写持有进程」的时候。`mv` 遇到已经存在的目录会把源目录挪进去，不会失败，所以改名用 `perl` 的 `rename`。路径可以用环境变量 `FAIRDROP_COMPOSE_LOCK` 改。
- 拿不到就每 10 秒再试一次，最多等 30 分钟，用 `FAIRDROP_LOCK_INTERVAL`、`FAIRDROP_LOCK_TIMEOUT`（秒）改。等的时候会打印谁拿着锁。
- 持有进程已经不在（或者 pid 被别的进程复用了，启动时刻对不上），下一个拿锁的会把它当残留清掉。清之前先拿一把只持有几十毫秒的「清理锁」（`$HOME/.cache/fairdrop-compose.lock.clearing`），拿到以后重新判一遍才删：几个等待者同时碰上同一把残留的锁时，一个一个来，慢的那个看到的已经是快的那个刚拿到的新锁，不会把它删掉。`bench/app.sh stop` 按 pid 放锁时也拿这把清理锁。清理锁的持有进程被 kill 了，30 秒以后当残留挪走。
- 拿到锁的进程导出 `FAIRDROP_COMPOSE_LOCK_HELD`，它的子进程不再重复拿。
- 入口：`make e2e`，`bench/app.sh start`（锁记在后台的 JVM 名下，`bench/app.sh stop` 放锁），`bench/drill.sh`、`bench/run-load-suite.sh`、`bench/prepare.sh`、`bench/restore-redis.sh`、`bench/leak-check.sh`、`bench/redis-identity.sh`。
- 手动操作（起 compose、起 dev 应用、手动演练）先 `make lock-shell`：打开一个拿着锁的子 shell，`exit` 以后放锁。任意命令也可以用 `bench/with-compose-lock.sh <命令>` 包一层。

旧版共享测试入口的锁实验（2026-11-29）：当时同时起两个 `make test`（`MVN` 换成一条 `sleep` 命令，`FAIRDROP_LOCK_INTERVAL=2`），第二个每 2 秒打印一次「compose 锁被占着（pid …，开始时间，命令）」，第一个放锁的同一秒拿到锁、开始执行。

残留锁的清理也测过（2026-11-29，临时锁路径）：先放一把持有进程已经不在的锁，再同时起 8 个独立的 bash 进程拿锁，拿到以后检查有没有别的进程也在里面，测 30 轮。原来的做法（判成残留就 `mv` 挪走、再看一眼持有进程就删）有 9 轮出现两个进程同时拿着锁；加了清理锁以后 30 轮都是 0，每轮正好清一次残留，和 `make test` 同时跑（机器有负载）的 20 轮也是 0。

## 前端测试

在 `web/` 下：

| 命令 | 做什么 |
|---|---|
| `npm run lint` | ESLint，警告也算失败 |
| `npm run typecheck` | `tsc -b --noEmit` |
| `npm test` | Vitest + Testing Library，单元测试和组件测试，不需要后端 |
| `npm run e2e` | Playwright 在真浏览器里走一遍用户端和管理端，同时截图。要先起 compose 和后端，见 [frontend.md 的「走查和截图」](frontend.md#走查和截图) |

`draw-display.spec.ts` 在浏览器检查编辑、重开、新建和换店时的六个表单值。在 375px 和 1280px 公示卡上，它逐项检查 20 个款式的名称和人数是否落在卡片边界内。

根目录的 `make web-test` 依次跑前三个。抽签组件用例覆盖按状态开放文件和复算命令、取消时间差、本人结果、NDJSON 及停止轮询。走查用 `make run-e2e` 启动后端，核对新发售快照使用固定信标，再从登记、冻结一直走到公布，检查本人编号出现在结果 CSV 中。

支付专项浏览器走查用真实的 dev、bench 后端发单，断言付款、放弃后的递补、释放区间和草稿保存分价。启动命令见[支付浏览器走查](frontend.md#支付浏览器走查)。

## 测试怎么模拟故障

以下数量按默认集成套件统计：`RegistrationIntegrationTest`（15 个）、`RegistrationResendIntegrationTest`（4 个）、`PublisherFaultIntegrationTest`（3 个）、`ConsumerDatabaseOutageIntegrationTest`（2 个）、`RedisStreamAckModeIntegrationTest`（4 个）、`SyncDbAckModeIntegrationTest`（8 个）、`RegistrationWriterIntegrationTest`（2 个）、`RegistrationFailoverSkuIntegrationTest`（3 个）、`RegistrationVerifyModeIntegrationTest`（4 个）、`RestartExemptionIntegrationTest`（1 个）、`RestartExemptionOffIntegrationTest`（1 个）、`MyRegistrationListIntegrationTest`（4 个）。都起真实端口的应用，用 HTTP 并发调接口。另有单元测试 `RegistrationWriterTest`（6 个），用假的 Mapper 按顺序抛指定的异常，测写库失败怎么分类；`SyncDbRegistrationServiceTest`（13 个），用假的 Mapper 和固定的时钟测同步写库的判阶段、判资格和重复登记；`SyncDbReadinessRulesTest`（4 个）、`AckModeConditionsTest`（2 个）。

| 测试 | 做法 | 断言 |
|---|---|---|
| 同一用户并发 200 次（stress） | 200 个线程一起放行 | 响应是 200（成功或已登记）或冷却期内的 202，库里正好 1 行，BITCOUNT 是 1，本场发售的发布数在冷却窗口上限内 |
| 1000 个用户登记（stress） | 200 个线程跑 1000 个请求 | 补交后每人 200，库里正好 1000 行、1000 个去重位，每行 `accepted_at` 与对应用户的响应一致 |
| 截止后 | 发售 3 秒后截止，等 Redis 时钟过了截止时间 | 新用户和已登记的人都是 409 |
| broker 确认失败 | 临时解绑主队列，消息不可路由被退回 | 202 和「处理中，请稍后查看」，`/me` 是 PROCESSING；恢复绑定、等过重发冷却后同一用户重试是 200，随后落库 |
| broker 断开 | Toxiproxy 禁用 `rabbitmq-app` | 202，库里没有；恢复、消费者重连、等过重发冷却后同一用户重试是 200，随后落库 |
| 确认超时 | Toxiproxy 给 `rabbitmq-app` 加 3000ms 下行延迟，超过测试里的 1.5 秒确认超时 | 202；延迟去掉后消息照样落库，重试回「已登记」 |
| 开抽前检查 | 停掉消费者再登记 20 人，等过了截止和静置期 | 没排空时 `ready=false`；启动消费者、排空后 `ready=true`，库里 20 行 |
| 死信 | 往主队列直接塞格式不对的消息 | 进死信队列，开抽前检查是 false |
| 对照组 | `ack-mode=REDIS_STREAM` 单独一个上下文 | 50 人并发立刻成功、经 Stream 落库；停掉 Stream 消费者时开抽前检查看到未投递数 |
| 同步写库 | `ack-mode=SYNC_DB` 单独一个上下文 | 只注册同步的 Controller，登记不走 Servlet 异步；同一个人并发 50 次：1 个 REGISTERED、49 个 ALREADY_REGISTERED，库里 1 行，没有去重位；200 人以 50 并发登记，补交后每人 200 且受理时间逐行相符（stress）；登记、`/me`、开抽前检查的字段和前端用的一样；换款式 409，库里还是第一个款式；按应用时钟截止后，新用户和已登记的人都是 409；开抽前检查截止前、静置期内是 false，静置期一过就 true |
| 排队时换款式 | 停掉消费者，先登记 A 款，再提交 B 款 | 409 `REGISTRATION_SKU_LOCKED`；启动消费者后库里是 A 款、首次受理的时间 |
| 202 之后换款式 | 解绑主队列让 A 款被退回（202），恢复后提交 B 款，再提交 A 款 | B 款 409；A 款 200，落库的受理时间是第一次的 |
| 丢位后换款式（第一条还在排队） | 停掉消费者登记 A 款（200）；删掉这个人的去重位、首次受理记录、重发冷却，窗口的 `runId` 改成另一个（模拟切主）；提交 B 款，过了冷却再提交一次 B 款，再启动消费者 | 两次 B 都是 202、不带款式（改之前第一次 B 就回了 200「登记成功 B」）；库里是 A；之后 B 款 409、提示里是 A，A 款 200「已登记」 |
| 丢位后换款式（第一条已落库） | 同上，但等 A 落库之后再换 | 第一次 B 是 202，再提交 409、提示里是 A（改之前回 200「登记成功 B」） |
| 核对模式下的新用户 | 窗口的 `runId` 改成另一个，新用户登记 | 202「最终款式以「我的登记」为准」、不带款式（改之前 200）；落库后 `/me` 是 REGISTERED，再提交是 200「已登记」 |
| 退出核对模式 | 停掉消费者，丢位后换款式，过了 7 秒静置期再检查；启动消费者、排空后再检查 | 没排空时不退出，首次受理记录还是 B；排空后退出，记录按库改回 A，窗口认下当前进程；之后 B 款 409、提示里是 A，新用户 200 |
| 核对模式下没落库就换款式 | 窗口的 `runId` 改成另一个，停掉消费者登记 A 款（202），再提交 B 款 | 409、不点名款式、不带 `skuId` 和 `skuName`；落库以后再提交 B 款，409 点名 A |
| 重启豁免（开关开、关） | 三场发售：已截止、开放时间早于当前 Redis 进程启动（`openedBeforeRedisStart()`）、晚于启动（`openedAfterRedisStart()`），预热后把窗口的 `runId` 改成另一个 | 已截止的 409 截止、不进核对模式；早于启动的 202、进核对模式；晚于启动的开关打开时 200、不进，关掉时 202、进 |
| 我的登记列表 | 直接往库里插几行，`created_at` 依次错开；一场取消、一场改成别的外壳；用 MyBatis 拦截器（`SqlRecorder`）记下请求线程发出的 SQL | 新的在前；别的外壳不列、取消的列出来（`phase` 是 `UNAVAILABLE`）；`hasMore` 和翻页对得上；同一毫秒落库的按 id 倒序、翻页不重叠；非空页有候补 5 条、其余 4 条 SQL、没有 COUNT，空页 2 条，外壳没有发售时 1 条；`size=51`、`size=0`、`page=0` 是 400，不登录 401 |
| 窗口不在、库里有登记 | 登记一人落库后删掉登记窗口，再来一个新用户 | 预热直接进核对模式，新用户 202；落过库的人再提交 200「已登记」 |
| 退出脚本的核对 | 进核对模式后把窗口的 `runId` 再改成另一个进程 | 拿当前进程退出被拒；下一次登记把 `verifySince` 重记成更晚的时间；拿旧的 `verifySince`、或者换了进程都退不出 |
| 冷却期内重试 | 停掉消费者登记一次，冷却期内再提交 | 202，主队列只有 1 条（改之前回 200，又发了一条）；冷却过后再提交重发 1 条，200 |
| 同一用户并发 200 次（队列积压，stress） | 停掉消费者，200 个线程一起提交 | 发出的消息数不超过「这一波用时 ÷ 冷却期 + 1」（改之前 429ms 内发了 200 条，冷却期 1.5 秒） |
| 握手不回 | 先禁用代理断开连接，加 Toxiproxy `timeout` 毒性（broker 发回的数据全部扣住）再启用；5 人登记，同时调一个不碰 MQ 的接口 | 5 个都是 202，每个都在 `confirm-timeout + 1 秒` 内返回（改之前第一个响应要 10 秒多）；`/me` 1 秒内返回 |
| 重连太慢 | 断开连接，给下行加 600ms 延迟后启用，建连要好几个来回 | 202 且在 `confirm-timeout + 1 秒` 内返回（改之前 10 秒多之后回 200）；这条消息没发，排空后库里没有，重试 200 |
| broker 阻塞发消息的连接 | `rabbitmqctl set_vm_memory_high_watermark absolute 1MB` 触发内存告警 | 收到 `connection.blocked` 之后的登记 500ms 内回 202（改之前等到 HTTP 客户端 30 秒超时）；解除告警后这条消息不会冒出来，重试 200 |
| 库只读（RabbitMQ） | root 执行 `SET GLOBAL read_only = ON`，5 人登记 | 都是 200；3 秒内死信队列一条都没有、库里 0 行（改之前 5 条全进死信）；改回可写后自己落库 |
| 库只读（对照组） | 同上，走 Stream | 死信 Stream 一条都没有，改回可写后自己落库 |
| 1290 翻译成什么 | 只读时直接调 Mapper 插入 | 不是 `DataIntegrityViolationException`（实测是 `UncategorizedSQLException`） |

另外还测了：还没开放时拒收；没实名的人被拒且不占去重位；别的发售的款式被拒；换款式的 409 写款式名、带 `skuId` 和 `skuName`（三种确认模式；`SYNC_DB` 的单元测试里还测了款式名取不到时退回写 id）；请求体是 `"skuId":1.5`、`"skuId":"abc"` 或者不完整的 JSON 时 400 `INVALID_REQUEST_BODY`，不占去重位；登记要登录、开抽前检查要 ADMIN；同一批里有重复行、和库里重复时一条语句就能写进去；整批写不进时，坏行被单独挑出来，其余照样写进去；对照组「已登记」回显首次受理的款式和时间、换款式 409。写库分类的单元测试：连接池满、只读、超时、死锁轮流出现时一直整批重试，不拆开、不判坏行；逐条写时库又写不进了，那一行原地重试；每一行都是数据类错误时不判坏行、接着等；调用方不等了就放弃，什么都不确认。

「把窗口的 `runId` 改成另一个」模拟的是换了 Redis 进程。重启豁免打开以后，开放时间晚于当前进程启动的发售换了进程也不进核对模式，所以这类测试的发售都用 `openedBeforeRedisStart()` 造：`opens_at` = Redis 的时间 − `uptime_in_seconds` − 1 分钟，每次现算，不写死偏移，这样不管开关开没开都会进核对模式。

「改之前」的结果是在修复前的代码上跑同一个测试得到的（2026-11-28，本机 compose）。对照组的只读测试没有在修复前的代码上跑过：旧的写库接口签名不一样，要回退好几个文件才能跑。

## 用 Toxiproxy 干扰 RabbitMQ

下面这些命令都在本机跑通过：

```bash
# 断开：应用到 broker 的连接全部断掉，新连接建不起来
curl -s -X POST localhost:8474/proxies/rabbitmq-app -H 'Content-Type: application/json' -d '{"enabled":false}'
curl -s -X POST localhost:8474/proxies/rabbitmq-app -H 'Content-Type: application/json' -d '{"enabled":true}'

# 确认变慢：broker 发回应用的数据延迟 3000ms（测试里用这个值，测试 profile 的确认超时是 1.5 秒）
curl -s -X POST localhost:8474/proxies/rabbitmq-app/toxics -H 'Content-Type: application/json' \
  -d '{"name":"slow_confirm","type":"latency","stream":"downstream","attributes":{"latency":3000}}'
curl -s -X DELETE localhost:8474/proxies/rabbitmq-app/toxics/slow_confirm

# 握手不回：broker 发回应用的数据全部扣住（timeout 为 0 表示一直不关连接）。
# 先禁用再启用，断开现有连接，新连接 TCP 能连上，但等不到 AMQP 的 connection.start
curl -s -X POST localhost:8474/proxies/rabbitmq-app -H 'Content-Type: application/json' -d '{"enabled":false}'
curl -s -X POST localhost:8474/proxies/rabbitmq-app/toxics -H 'Content-Type: application/json' \
  -d '{"name":"hang","type":"timeout","stream":"downstream","attributes":{"timeout":0}}'
curl -s -X POST localhost:8474/proxies/rabbitmq-app -H 'Content-Type: application/json' -d '{"enabled":true}'
curl -s -X DELETE localhost:8474/proxies/rabbitmq-app/toxics/hang

# 全部恢复：所有代理重新启用，毒性全部去掉
curl -s -X POST localhost:8474/reset
```

代理禁用后，宿主机的 26381 端口照样能建 TCP 连接（Docker 的端口转发），随后连接被关掉。应用看到的是 AMQP 握手阶段的 `EOFException`，登记返回 202。

想绕过代理直连 broker，启动应用时设 `SPRING_RABBITMQ_PORT=15673`。

## CI

`.github/workflows/ci.yml` 有五个 job。前四个在推到 main 和每个 pull request 时跑，`browser-suite` 在 GitHub 的 Actions 页面手动触发时才跑：

| job | 做什么 | 什么时候跑 |
|---|---|---|
| `backend` | JDK 21（Temurin），`make unit-test`。失败时上传 Surefire 报告 | 自动 |
| `integration` | `make integration-test`，在一次性实例上跑集成测试。失败时上传 Surefire 报告 | 自动 |
| `frontend` | Node 24，`npm ci`、`npm run lint`、`npm run typecheck`、`npm test`、`npm run build` | 自动 |
| `docker` | 检查 compose 文件（默认和 full profile），用根目录 `Dockerfile` 和 `web/Dockerfile` 各构建一次镜像，不推送 | 自动 |
| `browser-suite` | 在 runner 上跑 `scripts/browser-suite.sh`，见下文[完整浏览器验收](#完整浏览器验收) | 手动 |

Maven 依赖和 npm 缓存用 `actions/setup-java`、`actions/setup-node` 自带的缓存，按 `pom.xml` 和 `web/package-lock.json` 的内容做 key。

runner 是 Linux，时区 UTC，测试类的先后顺序也和本机（macOS，Asia/Shanghai）不一样。测试只在 runner 上失败时，先查这几处：

- 时间：有没有绕开注入的 `Clock`，直接取本机时间。
- 先后顺序：排在前面的测试类有没有留下没关的 Spring 上下文、没恢复的故障注入。本机加 `-Dsurefire.runOrder=reversealphabetical` 可以换个顺序跑。
- 子进程的编码：客服进程的环境变量是清空过的，Linux 上 Java 子进程的 `System.out` 会变成 ASCII，要写明 UTF-8。macOS 上默认就是 UTF-8，看不出来。
- 子进程的命令行：Linux 上超过 4096 字节时，`ProcessHandle.info().arguments()` 是空的。带着整个测试 classpath 起的 Java 子进程都会超。

## 可复算抽签

后端测试用 FixedBeacon 和真实时间，按两秒周期等待下一轮。DrawIntegrationTest 通过数据库约束让冻结、取种、写结果和公布各失败一次，然后检查整笔回滚和重试。它用十个并发调用冻结同一场次，检查 lease 竞争，并用 Python 复算 HTTP 导出的文件。ScheduledDrawIntegrationTest 验证到期才 ready 的发售顺延，还验证扫描提前进入余量后自动使用原轮次，按信标时钟记录取种和公布。独立算法测试在 Java 和 Python 共用四条已知结果。单独运行 Python 向量检查可执行 `python3 -m unittest discover -s tools/draw-verify`。

一万条登记的窗口冒烟包含冻结前后的公开观察、逐条复算、四项独立篡改和另一场的十请求竞争。运行方法和证据目录见 [抽签用时](benchmark.md#抽签用时)。

`python3 -BI bench/test_draw_bench.py` 用手写公示文件和计时日志覆盖原轮次命中、顺延、零余裕、计时缺失和其他发售干扰。`DrawBenchFixturesIntegrationTest` 在 dev、bench、test 三个 profile 下通过管理员接口请求造数，检查用户不足时草稿、款式和已插入的登记一起回滚。

`PublishHookIntegrationTest` 验证后续钩子能在发布事务内读到固定哈希，拒绝发布会连同快照一起回滚。`DrawLayeringArchitectureTest` 用 ArchUnit 检查 draw 的七个直接或间接依赖包。快照金样分别从实体和乱序发布视图构造。`DrawIntegrationTest` 直接检查扫描的候选集合、跨模块入口对事务的要求、种子重复固定和 bench 截止失败时的状态。`ScheduledDrawIntegrationTest` 使用可控时钟检查余量起点前 1 毫秒与起点的候选差异。

## 模型网关

`make test` 包含 AiArchitectureTest、DeepSeekModelClientTest 和 GatewayIntegrationTest。HTTP 适配器用本机 HttpServer 核对报文、鉴权头、usage 和超时；守卫测试使用真实 MySQL、可控 Clock 和进程内桩，检查并发同键、预算竞争、熔断探测、逐请求结账、跨天和调用方回滚。test profile 选择 stub，各功能启用。六段端到端演练另见 [benchmark.md](benchmark.md)。

draw-api 的 Java 与 Python 测试使用本地 HTTP 中继和录制的 quicknet 数据。MyDrawIntegrationTest 对照结果 CSV、本人接口与混合登记页，并记录四条 SQL。取消测试覆盖关窗前后 1 毫秒、日志头锁等待、原文与时间核对和跨事务回滚。公告及取消文件由 Python 脚本复算。真实中继只用于手动冒烟，可对持锁运行的短窗口 dev 后端执行 `python3 tools/draw-verify/smoke_drand.py`。

## 发售公告

`make test` 包含公告字段规则、ArchUnit、网关失败映射，以及真实 MySQL、桩模型的发布测试。后者从管理接口创建版本，核对并发校验、过期接管、两位管理员放行、发布回滚和各抽签阶段的离线复算。改库后的公告也要经过复算脚本验证能被检出。

运行 `python3 -IB bench/ai/announcements/test_eval.py` 检查冻结文件再生成、配额、原文引文、重试预算、打分分母和版本比较。测试与日常冒烟使用桩。

## 审核与线索

用 `make test` 运行 moderation 的归一化和审核链单元测试、ArchUnit、RabbitMQ / MySQL 集成测试、抽签前后的一致性和离线数据校验。进程内 StubModelClient 可编排超时、熔断和 UNSURE。租约测试控制 Clock，并发判定用屏障控制投递时机。外部接口冒烟用回环地址的模型桩。

在共享环境使用 `bench/with-compose-lock.sh <命令>`。生产超时对照以 `bench/ai/eval.sh posts --stub --smoke --split dev --timeouts prod --timeout-rate 0.3` 运行。检查结果中的首次发送状态、重试后跳过的条目和退出码。

## 支付边界

`PaymentIntegrationTest` 让关单、回调与放弃竞争同一订单，核对退款与 outbox。同一名额重复投递经过测试队列；接力游标、释放记录和先到先得开卖前的共享锁都用真实 MySQL 验证。测试关闭支付定时任务，单独的 `PaymentSchedulingTest` 验证抽签和支付的线程隔离。渠道密钥在测试进程内生成。

付款边界保留 600 轮到期竞态和 200 轮放弃竞态。另一个用例固定 MySQL 会话时钟，在截止前 50 毫秒入账，再把会话时钟推进到截止以后尝试关单。行锁用例从 MySQL 的进程列表看到回调进入入账 UPDATE 后，才放行持锁的关单事务。最后一位候补的付款与关单分别验证 `releasedBySku` 返回 0 和 1，并覆盖消息重投。

`bench/test_audit_payment.py` 用独立的小账本跑同一组审计查询。定向反例包括已入账又退款、两本账都记了相同的部分退款、错退订单、同号额外流水、故障导出场次不符，以及补查先于回调。

## 抢购回归

FcfsIntegrationTest 在测试库和 Redis DB 1 上检查区间数量、建场准入、同人并发、热桶调拨、重复消费、超限事务回滚、关单和切主损失。测试队列与开发和演练隔离。FcfsArchitectureTest 检查领域依赖和适配器边界。

## 客服

`make test` 默认运行 Java 用例，使用 ACP 测试进程和本地编排服务。`make cs-agent-test` 编译插件，在隔离 MySQL 库运行锁定版本的持久化与实时写入契约、租约和预算测试。`make cs-e2e` 启动真实 dsh 和回环模型桩，通过粉丝、管理员接口观察恢复、授权、工具及卡片。`make web-test web-build` 验证终端状态、重试、SSE 分片与历史恢复。两个客服专项各自使用一次性项目。契约脚本在已核验的 MySQL 容器内建库，Node 与 Vitest 只连接同一实例的回环转发端口。显式 Surefire 运行方式为 `scripts/test-instance.py mvn -Dtest=CsE2eTest -Dgroups=cs-e2e -DexcludedGroups= test`。直接 Python 入口为 `scripts/test-instance.py python3 -B bench/ai/cs/e2e.py`，由 Maven 提供测试应用的类路径。运行前先 `make cs-agent package web-install` 并安装 Playwright 所用的 Chromium。启动器为每条命令提供完整端点，错误的端口、额外的 Spring 数据源配置或缺少实例证明会在创建临时库前使专项退出。主动触发的正式模型评测仍按原 bench 契约持有共享 Compose 锁。

### 完整浏览器验收

`scripts/browser-suite.sh` 跑全部浏览器用例，CI 的「完整 Chromium 浏览器验收」作业执行的也是它。本地运行时，在一次性 Linux 虚拟机内检出候选提交，准备空的本机 Docker daemon、Compose v2、JDK 21、Maven、Node 24、Python 3、OpenSSH、Chromium 系统依赖和中文字体。虚拟机需能下载锁定的依赖与镜像。走查会重启 Redis，不要对着正在用的开发环境跑。

入口先发现全部 `web/e2e` 用例。常规用例与完整 walkthrough 运行在固定信标、短窗口的 dev 后端上，包含慢消费和 Redis 重启。支付由 `bench/payment-web-smoke.sh` 提供三个实名账号、开发服务与生产预览，FCFS 由 `bench/fcfs-web-smoke.sh` 提供延迟消费场景。核销使用 `PickupIntegrationTest -Dpickup.browser=true` 的真实票码，客服使用 `CsE2eTest` 的真实 dsh、回环模型和隔离订单。

每条发现的用例都须执行一次并通过。漏跑、跳过、预期失败、重复执行和 `test.only` 都会使检查失败。入口打印本轮临时目录，内含提交头、发现清单、各夹具回执及最终差异所用的清单。
