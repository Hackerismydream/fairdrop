# 模块 dep-timeouts：依赖超时回 503 加 Retry-After

| 模块 id | 依赖（合并前必须在 main 上） | 迁移文件 | 分支 |
|---|---|---|---|
| dep-timeouts | 无 | 不改表 | `feat/dep-timeouts` |

- 不撑简历条目，撑的是压测报告的口径：压测报告里的 500 只剩真 bug，依赖超时单独计数。
- 后端由 Codex 做；前端由 Claude 照第 6 节做，Codex 不做前端。
- 流程照 `docs/handoff/build/_process.md`。改的是现有的 common、auth、registration、bench，照 `_architecture.md` 第六节：现在不搬包、不分层，就地改。
- 依赖超时怎么回，以后的模块都照 `_architecture.md` 第四节「依赖超时」那一条做。

## 先读

- `docs/handoff/changes/registration-stress-test.md`：这次的起因和证据。
- 代码：
  - `common/GlobalExceptionHandler`、`common/BizException`（已经支持 `Retry-After`）；
  - `auth/TokenRefreshInterceptor`、`auth/LoginRequiredInterceptor`、`auth/TokenStore`、`auth/AuthService`；
  - `registration/RegistrationService`（`gate.tryAccept` 在请求线程上同步执行）、`register.lua` 开头的返回值说明、`registration/broker/BrokerConfirmPublisher`；
  - 登记的压力测试（`make stress-test`）、`bench/LoadGen.java`；
  - 前端 `web/src/api/client.ts`（`ApiError` 已经有 `retryAfterSeconds`）。

## 1. 要解决的问题

一次千人登记实跑有 185 个 500。服务端日志里都是 Redis 命令超时：107 个出在鉴权拦截器的 `TokenStore.findAndRefresh`，78 个出在登记的 `RegistrationGate.run`。这些异常现在落到 `GlobalExceptionHandler.handleUnexpected`，回 500 `INTERNAL_ERROR`。问题有三个：

- 粉丝看到「服务器内部错误」，不知道该不该再点一次。其实再点一次是安全的（第 4 节）。
- 带 token 的请求都要先过鉴权拦截器。它一超时，连不用登录的发售页也回 500。
- 压测报告里，依赖超时和真 bug 都算 500，分不开。

## 2. 约定：依赖超时回什么

- HTTP 503，Problem Details，`code = SERVICE_BUSY`，`detail` 是「服务繁忙，请稍后重试」，带响应头 `Retry-After: 1`（整数秒）。
- 响应里不写是哪个依赖超时了，日志里写。
- **503 的意思**：这次请求可能没生效，也可能已经生效了一部分；可以过 `Retry-After` 秒再试。接口要做到用同样的请求重试是安全的。做不到的（比如登录，见第 5 节），在说明里写明「不能自动重试」，前端就不自动重试。
- Spring MVC 异步请求超时（`AsyncRequestTimeoutException`）本来就回 503，只是没有 `code`。这次补上 `code = ASYNC_TIMEOUT` 和 `Retry-After: 1`，**不用 `SERVICE_BUSY`**：应用启动时要求 confirm-timeout 小于 request-timeout（`RegistrationWindowWarmer`），`BrokerConfirmPublisher` 又用 `completeOnTimeout` 保证 future 到点完成，所以它只在 future 没按约定完成（bug）或者 JVM 停顿超过 7 秒时出现，不是依赖超时。归进 `SERVICE_BUSY` 的话，压测「500 是 0」照样能过，真 bug 就藏进了 503。记 error，压测和 bench 都断言它是 0（第 7、8 节）。前端照样按「503 加 `Retry-After`」重试，不看 `code`。
- 已经有的别的 503 不动：短信通道没接（`SmsGatewayConfig` 的 `SMS_NOT_CONFIGURED`，不带 `Retry-After`）；fcfs 的 `SALE_NOT_READY`（还没合，带 `Retry-After: 1`）。
- **前端怎么认**：503 带 `Retry-After` 的，是「过一会儿可以再试」；不带的（比如短信没配），当一般错误显示，不重试。前端按这个判断，不按 `code` 一个个列。

## 3. 哪些异常算「依赖暂时不可用」

`common` 加一个工具类，比如 `DependencyFailures.classify(Throwable)`，沿着 cause 链往下找（最多 10 层），碰到下面任何一种就返回对应的依赖。异常的样子以驱动和 Spring 翻译以后的为准：Redis 的经过 Spring Data Redis 的 `LettuceExceptionConverter`；MySQL 的经过 MyBatis 的 `MyBatisExceptionTranslator` 或者 Spring 的事务管理器，cause 链会多几层。第 7 节的单元测试照这些样子造，真故障的测试再核一遍。

| 依赖 | 认什么 | 什么时候出现 |
|---|---|---|
| Redis | `io.lettuce.core.RedisCommandTimeoutException` | 命令超时（`spring.data.redis.timeout`，现在 2 秒）。Spring Data Redis 把它包成 `org.springframework.dao.QueryTimeoutException`，cause 链里还在 |
| Redis | `QueryTimeoutException`，并且它的直接 cause 是 `java.util.concurrent.TimeoutException` | Lettuce 等结果超时的另一种样子。`LettuceExceptionConverter` 也把它翻成 `QueryTimeoutException`，cause 链里没有 Lettuce 的类。只认直接 cause 是 `TimeoutException` 的：JDBC 的语句超时也翻成 `QueryTimeoutException`，cause 是 `SQLException`，不能算进来 |
| Redis | `org.springframework.data.redis.RedisConnectionFailureException`、`io.lettuce.core.RedisConnectionException` | 连不上、建连超时 |
| Redis | `io.lettuce.core.RedisReadOnlyException`、`io.lettuce.core.RedisLoadingException`；或者 `io.lettuce.core.RedisCommandExecutionException` 的 message 里有 `READONLY`、以 `LOADING` 开头 | `READONLY`：切主时写到了降成从节点的旧主上。`LOADING`：Redis 重启、新主还在加载数据。Lua 脚本里的写命令碰上只读节点，Redis 可能把错误包成 `ERR Error running script …` 返回，这时 Lettuce 不抛专门的类，所以也按 message 认。真实的样子由第 7 节第 10 条的真节点测试记下来 |
| MySQL | `org.springframework.jdbc.CannotGetJdbcConnectionException`、`java.sql.SQLTransientConnectionException` | 连接池等不到连接（Hikari 的 `connection-timeout`）。在 `@Transactional` 里会被包成 `CannotCreateTransactionException`；经过 MyBatis 大概是 `MyBatisSystemException → PersistenceException → CannotGetJdbcConnectionException → SQLTransientConnectionException`（没实测，第 7 节的单元测试照这个样子造） |

不算的，照旧走现在的 500：

- MySQL 的死锁、锁等待超时（`CannotAcquireLockException`、`DeadlockLoserDataAccessException`）。它们说明事务之间有冲突，要模块自己重试或者改写法；混进 503 会把问题藏起来；
- Redis 的 `BUSY`（`io.lettuce.core.RedisBusyException`）：Lua 脚本跑太久，是脚本的 bug；
- MySQL 只读（`ConsumerDatabaseOutageIntegrationTest` 实测翻成 `UncategorizedSQLException`）：切库没切完或者配置错了，等一会儿不会好，要人处理；
- MySQL 查询中途断链：语句可能已经执行了，又不像连接池等不到连接那样肯定没执行，重试安不安全要看接口；
- RabbitMQ：登记在 broker 不确认时已经回 202，不经过这里；
- 别的异常。

## 4. 后端改哪几处

### 4.1 全局处理

`GlobalExceptionHandler.handleUnexpected` 先用 `DependencyFailures.classify` 看一下：

- 是第 3 节的异常：回第 2 节的 503，记一条 warn。一行，固定前缀「依赖暂时不可用」，不打整段堆栈，依次带上：
  - 依赖（`redis`、`mysql`）；请求的方法和路由模板；
  - 认出来的那一层异常的类名，比如 `RedisCommandTimeoutException`、`RedisConnectionFailureException`。连不上时最内层多半是 netty 或 `java.net` 的类，只记最内层的话，演练按类名数的模式会数成 0；
  - 最内层异常的类名和 message。连接池等不到连接时，Hikari 的 message 里有池子的 total、active、idle、waiting，连接泄漏、长事务占满池子能从这里看出来；
  - 第一个 `com.fairdrop` 的栈帧（`类.方法:行`）：从最外层往里，在 cause 链上每一层的栈里找，跳过 `common` 自己的类。异步那条路的最内层异常是在 netty 线程上建的，栈里没有业务代码，要往外层找。D16 要靠它分清超时出在鉴权、登记的脚本还是别的 Redis 调用。

  拼这一行的方法放在 `DependencyFailures` 里（比如 `describe`），4.2 的拦截器、以后的消费者都用它。不加 Micrometer 计数器：现在没有谁读它（actuator 只暴露了 `health`），演练数的是这条 warn（第 8 节）。
- 不是：照旧回 500 `INTERNAL_ERROR`，记 error 带堆栈，样子不变。

`BizException` 加一个带 `Retry-After` 的 503 工厂方法，后面拦截器和以后的模块要主动回 `SERVICE_BUSY` 时用同一个。

异步请求超时：覆盖父类的 `handleAsyncRequestTimeoutException`，回 503 `ASYNC_TIMEOUT` 加 `Retry-After: 1`，记 error（带请求的方法和路由模板），见第 2 节。

要覆盖到两条路，各有测试（第 7 节）：

- 控制器、服务层里同步抛的（登记的 `gate.tryAccept` 就是这条）；
- 异步接口返回的 future 异常结束的（Spring 再分派一次，异常也落到 `handleUnexpected`，cause 链里能找到）。

### 4.2 鉴权拦截器：公开页面照常看，要登录的回 503 不回 401

现在 `findAndRefresh` 的异常直接从 `TokenRefreshInterceptor` 抛出去，所有请求都 500。改成：

- `TokenRefreshInterceptor`：`findAndRefresh` 抛第 3 节的异常时不往外抛。请求按「没认出用户」往下走，同时在 request 上记一个属性（常量放 auth，比如 `AUTH_UNAVAILABLE`），记 warn（照 4.1 的格式）。别的异常照旧抛。
- `LoginRequiredInterceptor`：现在没有用户就回 401。改成：没有用户、并且有这个属性，回 503 `SERVICE_BUSY` 加 `Retry-After: 1`，不回 401。写法跟现在的 `reject` 一样直接写响应，另加 `Retry-After` 头。前端收到 401 会清掉登录态，Redis 慢一下不能把人踢下线。只做第 4.1 节、不做这一条，就会出这个问题。
- 公开接口（`@PublicApi`）照常按匿名处理。现在的公开接口都不读当前用户，按匿名处理返回的内容一样。前端判断登没登录用的是 `/api/users/me`，它要登录，Redis 超时时回 503，不会因为一次 200 把人当成没登录。以后哪个公开接口要读「可能有的当前用户」，也要看这个属性，有就回 503，不能按匿名回 200。
- `findAndRefresh` 里 `HGETALL` 成功、续期的 `EXPIRE` 超时：这次请求照样认出用户，续期失败只记 warn，token 保持原来的过期时间。
- 管理接口（`/api/admin`）也一样：没有用户、有这个属性，回 503，不回 401。

### 4.3 登记

- `gate.tryAccept` 在请求线程上同步执行，抛的异常由 4.1 接住，回 503。登记的代码不用改。
- **重试是安全的**，不用改数据：`register.lua` 超时但其实执行了的，重试时去重位已经是 1，返回「已存在」。`RegistrationService.onAlreadyMarked` 接着走：库里已有，回 200 `ALREADY_REGISTERED`；库里还没有，冷却期内回 202，冷却期外按首次受理的款式和时间重发、回 200 或 202。不会是错误，也不会多一条登记。
- **超时那次脚本执行了、消息却没发**：去重位、首次受理、重发冷却都记上了，返回时超时，`publishAndAwait` 没跑，没有消息也没有行。这个人重试时：
  - 冷却（等于 `confirm-timeout`，默认 3 秒）还没过：回 202，这时其实没有消息在路上；
  - 冷却过了：拿到重发许可，按首次受理的款式和时间发消息，回 200 或 202。

  这和现在「确认失败、消息没发出去」是同一种情况，REG-1 已经覆盖：前端收到 202 轮询「我的登记」，一直是「处理中」就提示按原来的款式再提交一次（`web/src/lib/registration.ts` 现有的文案），那次提交已经过了冷却，会重发。所以自动重试拿到 202，照现有的 202 流程走，不用另做。这条路要有测试钉住（第 7 节第 4 条）。
- `register` 在调 `gate` 之前还查了发售和用户（MySQL）。那里连不上库，也由 4.1 回 503，重试同样安全。
- 202 那条日志补上分段耗时。这次 49 个 202 是 REG-1 设计里的行为，但「其余 43 条耗时花在哪一段」答不上来。`BrokerConfirmPublisher` 在回 202（过了确认时限）时记一行 info：
  - `queueWaitMs`：受理到发送线程开始；
  - `channelMs`：拿连接和通道；
  - `publishMs`：发出；
  - `confirmWaitMs`：发出到截止；
  - 截止时卡在哪一段。

## 5. 登录：不能自动重试

`AuthService.login` 先用 `verify_login_code.lua` 核对验证码，再 `TokenStore.issue` 发 token。核对通过、发 token 时超时，回 503；可这时验证码可能已经用掉了，用同一个验证码重试会被拒。这次不改登录的流程，只约定：

- 登录接口的 503 **不能自动重试**；
- 前端登录页遇到 503，提示「服务繁忙，请稍后重新获取验证码再登录」，不自动重发登录请求。

发验证码（`sendCode`）超时回 503，重试最坏是 429 `CODE_SEND_TOO_FREQUENT`（冷却已经记上了），可以接受。

## 6. 前端（Claude 做）

后端合了以后，Claude 另开一个前端 PR，`docs/frontend.md` 在那个 PR 里改。`ApiError` 已经有 `status`、`code`、`retryAfterSeconds`。下表的「503」指带 `Retry-After` 的 503（第 2 节）：

| 接口 | 遇到 503 |
|---|---|
| 登记提交 | 按钮倒计时 `Retry-After` 秒，写「人太多，正在重试」，到点自动再提交一次；只自动一次，再 503 就让用户自己点。自动重试拿到 202，照现有的 202 流程（第 4.3 节） |
| 先到先得的抢购（fcfs 合了以后） | 同上，`build/fcfs.md` 第 24 节；`SALE_NOT_READY` 也一样 |
| 登录 | 不自动重试，见第 5 节 |
| 启动时取当前用户（`/api/users/me`） | 不当成没登录，不清 token；显示「服务繁忙，稍后再试」和「重试」按钮 |
| 查询类页面（我的登记、我的订单、发售页等） | 显示「服务繁忙，稍后再试」，带一个「重试」按钮，用户点了再请求；不清登录态 |
| 别的写操作 | 显示同一句话，不自动重试 |

401 的处理不变：只有 401 才清登录态。

## 7. 测试

**单元测试**：`DependencyFailures.classify`：
- 第 3 节表里的每一种都照翻译以后的样子包一两层（比如 `QueryTimeoutException` 包着 `RedisCommandTimeoutException`），能认出来；
- `QueryTimeoutException(new TimeoutException())` 认成 Redis；`QueryTimeoutException` 包着 `SQLTimeoutException` 认不出来；
- MyBatis 那条四层链（`MyBatisSystemException → PersistenceException → CannotGetJdbcConnectionException → SQLTransientConnectionException`）认成 MySQL；
- `RedisReadOnlyException`、`RedisLoadingException`，message 是 `ERR Error running script … READONLY You can't write against a read only replica.` 的 `RedisCommandExecutionException`，都认成 Redis；`RedisBusyException`、`UncategorizedSQLException` 认不出来；
- `CannotAcquireLockException`、`DataIntegrityViolationException`、`IllegalStateException` 认不出来；
- `describe` 拼出的那一行里有认出来的类名、最内层的类名和 message、第一个 `com.fairdrop` 栈帧。

**集成测试**（用 `@MockitoSpyBean` 之类让依赖抛异常，不加新依赖）：

1. 要登录的接口，`TokenStore.findAndRefresh` 抛 Redis 超时：回 503，`code = SERVICE_BUSY`，`Retry-After: 1`；不是 401。管理接口也是 503。
2. 公开接口，同样的情况：照常 200，按匿名返回。
3. `findAndRefresh` 读到了、续期超时：这次请求照常认出用户。
4. 登记：
   - `gate.tryAccept` 抛 Redis 超时、脚本没执行：503；再交一次照常 200；
   - 脚本执行了、返回时超时：spy 先调真的 `tryAccept`，再抛 Redis 超时，回 503。同一个人马上再交（冷却内）：202，库里没有行；过了冷却再交：200 `REGISTERED`，落库后库里一行，受理时间是第一次脚本记下的那个。fcfs 说明（#28）第 21 节第 9 条是同样的写法。
5. 服务层抛 `CannotGetJdbcConnectionException`：503。抛 `CannotAcquireLockException` 或别的运行时异常：照旧 500。
6. 异步：
   - 用 `@MockitoBean` 让 `BrokerConfirmPublisher.publish` 返回一个以 Redis 超时异常结束的 future：503 `SERVICE_BUSY`（`publishAndAwait` 只用 `thenApply`，异常会原样传出来）；
   - 让它返回一个永远不完成的 future，`spring.mvc.async.request-timeout` 调成 200ms，**同时把 `fairdrop.registration.confirm-timeout` 调成 100ms**：`RegistrationWindowWarmer` 启动时要求 confirm-timeout 小于 request-timeout，测试 profile 的 1.5 秒不跟着调，上下文起不来；publisher 已经被 `@MockitoBean` 换掉，调小不影响别的。断言 503 `ASYNC_TIMEOUT`（第 2 节），带 `Retry-After: 1`。MockMvc 不触发异步超时，这一条要走真实 HTTP（`webEnvironment = RANDOM_PORT`，仓库里已经有这样的测试）；配置不同，放一个单独的测试类。
7. 登录：`TokenStore.issue` 抛 Redis 超时：503。

**真故障的测试**：上面几条是测试自己造异常再抛，只能证明分类器认得测试作者想到的样子。下面几条让 Redis 真的慢、真的只读，走驱动和 Spring 真实的翻译。测试 profile 的 Redis 本来就经过 Toxiproxy 的 `redis-app`（`support/Toxiproxy`）；毒性和指向都在 `finally` 里去掉、改回，`TestStateReset` 在上下文启动时也会重置。

8. 鉴权：`redis-app` 加下行（Redis → 应用）2500 毫秒的 `latency` 毒性（`Toxiproxy.addDownstreamLatency`，大于 2 秒的命令超时），包住整个请求：要登录的接口回 503 `SERVICE_BUSY`，带 `Retry-After: 1`，不是 401；公开接口照常 200。
9. 登记，脚本执行了、回复晚到（第 4 条第二项的真实版本）：
   - 毒性不能包住整个请求，不然拦截器的 `HGETALL` 先超时，请求走不到 `register.lua`。用 `@MockitoSpyBean` 包 `RegistrationGate`：`tryAccept` 先加毒性，再调真的方法，`finally` 去掉毒性；
   - 断言：回 503；去重位是 1，库里没有行；
   - 这时离脚本执行已经过了 2 秒，比测试的冷却（1.5 秒）长，马上再交（用下面压力测试的重试客户端）：200 `REGISTERED`，落库后库里一行，受理时间是第一次脚本记下的那个。冷却内回 202 的那一支真故障造不出来，留在第 4 条用 spy 测。
10. 只读节点：`Toxiproxy.pointTo(REDIS_APP_PROXY, REDIS_REPLICA_UPSTREAM)`，让 `redis-app` 指到从节点，交一次登记（`register.lua` 要写），`finally` 里 `Toxiproxy.restoreRedisApp()`。断言回 503 `SERVICE_BUSY`。测试把 cause 链的样子打印出来（各层的类名、最内层 message 的开头），写进 `changes/dep-timeouts.md`：第 3 节按 message 认 `READONLY` 的那一条用不用得上，以这次看到的为准。

**登记的压力测试**（`make stress-test`，`docs/testing.md`「登记压力测试」的四个场景）：

- **重试客户端**放在 `RegistrationTestBase`，和 `register`、`concurrently` 在一起，第 9 条也用它。这样重试那条路在真故障下走过一遍，不只是在健康的压测里空过。规则：
  - 503：等 `Retry-After` 秒，再交同一个请求；
  - 503 之后拿到 202：等过冷却（`confirm-timeout` 再加 500 毫秒）再交同一个请求。脚本在 Redis 上执行的时刻没有上界，可能晚于客户端放弃的那一刻，冷却从那时算起，所以重试可能落进冷却、拿到 202，这时没有消息在路上（第 4.3 节）。不论 202 是落进冷却还是确认慢，都这样处理。做法和 LoadGen 的补登轮一样；
  - 一直重试到拿到 200，或者用完时间预算：从这个人第一次 503 算起 15 秒；
  - 没碰到 503 的 202（确认慢）不重试，照原来的断言：原来就要求全部 200。
- 每个场景都断言：500 是 0；`ASYNC_TIMEOUT` 是 0。
- 两个「不同用户登记」的场景（BROKER_CONFIRM 1000 人、SYNC_DB 200 人）断言**最后人人登记上**：
  - 每个人最后都是 200，最终 503 的人数是 0；
  - 库里行数等于人数，每一行的受理时间和这个人拿到的对得上；BROKER_CONFIRM 的去重位数等于行数；
  - 第一次提交就是 503 的人不超过 5%。超过就失败，失败信息提示去看 D16：Redis 慢到这个程度多半是真问题（比如 D16 里的 `MULTI` 每次新建连接、慢脚本、连接泄漏），不能让重试盖过去。
- 两个「同一用户」的场景：503 重试以后，原来的断言照做：库里一行，BITCOUNT 是 1；发出的消息数不超过「这一波用了几个冷却期」。用时从第一个请求发出算到最后一个重试回来，重试拉长了用时，上限跟着变大。
- 测试输出里打印每个场景第一次提交的 200、202、503 各多少，以及重试了几轮、多少人。
- 造用户阶段的 Redis 超时不经过 HTTP，不在这个模块里，见计划待定 D16。

## 8. 压测的口径

报告的数由 `bench/LoadGen.java` 写的 `summary.json` 出，`bench/summarize.py` 生成报告的表，`bench/check-run.py` 判一次运行能不能用。现在这几处 503 和 500 都混在一起：`errorRate` 把所有非 2xx 都算进去，报告的「错误率」一列用的就是它；`check-run.py` 没有一条管 500。要改这几处：

- `LoadGen.passSummary` 加 `http503`、`http5xxOther`（503 以外的 5xx）、`errorRateExcl503`（503 以外的非 2xx 占比）、`rate503`。`errorRate` 留着，旧结果只有它。
- `summary.json` 加 `still503AfterRetries`：补登轮结束以后，`latest[]` 里还是 503 的人数；加 `asyncTimeouts`：主轮和补登里 `503:ASYNC_TIMEOUT` 的次数。
- `timeline.csv` 现在只有一列 `http5xx`。改成 `second,http200,http202,http4xx,http503,http5xx,exception`，`http5xx` 只算 503 以外的。现在没有脚本读这个文件，改列不影响别处。
- `summarize.py` 的 `load_table` 把「错误率」拆成「500 等」和「503」两列。旧结果没有新字段，从 `byStatus` 算（键的开头是状态码）。
- `check-run.py` 的 `mode_checks` 和 `drill_checks` 都加两条 invariant：主轮加补登，503 以外的 5xx 是 0；`asyncTimeouts` 是 0。已提交的 13 次演练，主轮和补登都没有 500；切主时的 `READONLY`、`LOADING` 这次算成 503（第 3 节），所以演练也加。
- `bench/drill.sh` 的日志模式表加 4.1 那条 warn 的固定前缀「依赖暂时不可用」。原来按类名数的 `RedisCommandTimeoutException`、`RedisConnectionFailureException` 照样能数：warn 里带着认出来的那一层的类名。
- 重试不改：LoadGen 的补登轮本来就让没拿到 200 的人等 `retry-wait-ms`（3.5 秒，比 `Retry-After` 和冷却都长）再交，最多 3 轮，503 的人和 503 之后拿到 202 的人都在里面。
- `docs/benchmark.md` 写明：报告里的 500 只算真 bug；503 是依赖超时，单列主轮的 503 数和 `still503AfterRetries`。

## 9. 不做

- 不改 Redis 的超时（2 秒），不加 Lettuce 连接池。超时的根因现在分不清是 JVM 堆和 GC、CPU 调度，还是虚拟机里的 Redis；先让失败可重试、看得见，查根因见计划待定 D16。
- 不把 `findAndRefresh` 的 `HGETALL`、`EXPIRE` 合成一次往返。这也留给 D16。
- 不改登录流程（第 5 节）。

## 10. 包结构和对外接口

不新建模块包。改动落在：

| 位置 | 改什么 |
|---|---|
| `common` | `DependencyFailures`（新，`classify` 和拼 warn 的 `describe`）；`GlobalExceptionHandler.handleUnexpected` 先分类，再覆盖 `handleAsyncRequestTimeoutException`；`ErrorCodes` 加 `SERVICE_BUSY`、`ASYNC_TIMEOUT`；`BizException` 加带 `Retry-After` 的 503 工厂方法 |
| `auth` | `TokenRefreshInterceptor` 不抛、记 request 属性；`LoginRequiredInterceptor` 看属性回 503；`TokenStore.findAndRefresh` 续期失败不影响这次请求 |
| `registration` | `BrokerConfirmPublisher` 的 202 日志加分段耗时；登记本身不改 |
| `bench` | 第 8 节：`LoadGen` 的 `passSummary`、`summary.json`、`timeline.csv`；`summarize.py` 的表；`check-run.py` 的两条 invariant；`drill.sh` 的日志模式 |
| 测试 | 第 7 节；压力测试的重试客户端（`RegistrationTestBase`）和断言 |

别的模块以后遇到依赖超时，什么都不用写：异常往上抛，全局处理会接住。要注意的只有一条：回 503 的接口，要保证同样的请求重试是安全的（`_architecture.md` 第四节）。

## 11. 用到的模式

| 模式 | 用在哪 | 为什么 | 不用会怎样 |
|---|---|---|---|
| 异常分类集中在一处 | `DependencyFailures` 加 `GlobalExceptionHandler` | 哪些算「依赖暂时不可用」只在一处定 | 每个模块自己 catch Redis、JDBC 的异常再翻成 503，漏一处就又是 500，各处的判断也会不一样 |
| 降级 | `TokenRefreshInterceptor` 在鉴权超时时按匿名往下走 | 公开页面不需要知道你是谁也能看 | 发售页这类公开页面，Redis 慢一下就整页报错 |

考虑过但不用的：

- **服务端自动重试**（比如 Spring Retry 包住 Redis 调用）：依赖已经慢了，服务端再重试只会把负载放大，还吃掉请求的时限。重试交给客户端，由 `Retry-After` 控制节奏。
- **Redis 熔断**：根因还没查清（D16），先不加。熔断打开时回的也是 503 加 `Retry-After`，以后要加，约定不用改。

## 12. 要改的文档

- `docs/api.md`：错误码表加 `SERVICE_BUSY`，写明 `Retry-After` 和「可以重试」的意思，以及登录不能自动重试。
- `docs/design.md`：依赖超时为什么回 503、不回 500；为什么鉴权超时不能回 401。
- `docs/testing.md`：压力测试的新断言和 503 的统计。
- `docs/benchmark.md`：第 8 节的口径。
- `CHANGELOG.md`；`docs/handoff/changes/dep-timeouts.md`（写一节「用到的模式」）。
- `docs/frontend.md` 不在这个 PR 里改，Claude 做前端时改。

## 13. 验收

- `make test`、`make web-test` 全过；`make stress-test` 跑一次，两个不同用户的场景人人登记上，输出里有每个场景第一次提交的 200、202、503 条数和重试的轮数、人数，500 和 `ASYNC_TIMEOUT` 都是 0。
- 第 7 节第 8–10 条的真故障测试过；只读节点的异常样子写进 `changes/dep-timeouts.md`。
- 第 7 节每一条都有测试。
- 要登录的接口在 Redis 超时时回 503，不回 401。
- 除了 `TokenRefreshInterceptor`，没有哪个模块自己 catch 依赖异常（`git grep` 查 `RedisConnectionFailureException`、`QueryTimeoutException`、`CannotGetJdbcConnectionException`，只在 `common` 和测试里出现）。
