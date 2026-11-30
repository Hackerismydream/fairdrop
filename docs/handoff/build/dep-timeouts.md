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
  - `registration/RegistrationWindowWarmer`（启动时检查 confirm-timeout 小于 request-timeout）；
  - 登记的压力测试（`make stress-test`）和 `RegistrationTestBase`（`register`、`concurrently`）、`IntegrationTestBase`（`RANDOM_PORT`）、`support/Toxiproxy`、`support/TestStateReset`；
  - `bench/LoadGen.java`、`bench/summarize.py`、`bench/check-run.py`、`bench/drill.sh`；
  - 前端 `web/src/api/client.ts`（`ApiError` 已经有 `retryAfterSeconds`）。

## 1. 要解决的问题

一次千人登记实跑有 185 个 500。服务端日志里都是 Redis 命令超时：107 个出在鉴权拦截器的 `TokenStore.findAndRefresh`，78 个出在登记的 `RegistrationGate.run`。这些异常现在落到 `GlobalExceptionHandler.handleUnexpected`，回 500 `INTERNAL_ERROR`。问题有三个：

- 粉丝看到「服务器内部错误」，不知道该不该再点一次。其实再点一次是安全的（第 4 节）。
- 带 token 的请求都要先过鉴权拦截器。它一超时，连不用登录的发售页也回 500。
- 压测报告里，依赖超时和真 bug 都算 500，分不开。

## 2. 约定：依赖超时回什么

- HTTP 503，Problem Details，`code = SERVICE_BUSY`，`detail` 是「服务繁忙，请稍后重试」，带响应头 `Retry-After: 1`（整数秒）。
- 响应里不写是哪个依赖超时了，日志里写。
- **503 的意思**：这次请求可能没生效，也可能已经生效了一部分；可以过 `Retry-After` 秒再试。默认不保证用同样的请求重试是安全的，前端对写操作不自动重试；要前端自动重试的接口，在说明里写明它为什么重试安全（登记，第 4.3 节；fcfs 的抢购）。重试会拿到误导人的结果的，也写明（登录，第 5 节；第 4.4 节的几个）。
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
| Redis | `io.lettuce.core.RedisReadOnlyException`、`io.lettuce.core.RedisLoadingException`；或者 `io.lettuce.core.RedisCommandExecutionException` 的 message 里有 `READONLY You can't write`、以 `LOADING` 开头 | `READONLY`：切主时写到了降成从节点的旧主上。`LOADING`：Redis 重启、新主还在加载数据。Redis 7.4 碰上只读节点直接回 `READONLY` 开头的错误，Lua 脚本里的写命令也一样（审查者用 `redis:7.4.12` 的从节点实测：`EVAL`、`EVALSHA` 执行带 `SET` 的脚本，回 `READONLY You can't write against a read only replica. script: …`），Lettuce 抛 `RedisReadOnlyException`。按 message 认是给旧版本留的后路：旧版本可能把它包成 `ERR Error running script …` 返回，Lettuce 就不抛专门的类。只认 `READONLY You can't write` 这一句，不认单独一个 `READONLY` 词。第 7 节第 10 条的真节点测试再记一遍真实的样子 |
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

`BizException` 加一个带 `Retry-After` 的 503 工厂方法，以后的模块要主动回 `SERVICE_BUSY` 时用。拦截器照现在 `reject` 的写法直接写响应（第 4.2 节），不用它。

异步请求超时：覆盖父类的 `handleAsyncRequestTimeoutException`，回 503 `ASYNC_TIMEOUT` 加 `Retry-After: 1`，记 error（带请求的方法和路由模板），见第 2 节。

要覆盖到两条路，各有测试（第 7 节）：

- 控制器、服务层里同步抛的（登记的 `gate.tryAccept` 就是这条）；
- 异步接口返回的 future 异常结束的（Spring 再分派一次，异常也落到 `handleUnexpected`，cause 链里能找到）。

### 4.2 鉴权拦截器：公开页面照常看，要登录的回 503 不回 401

现在 `findAndRefresh` 的异常直接从 `TokenRefreshInterceptor` 抛出去，所有请求都 500。改成：

- `TokenRefreshInterceptor`：`findAndRefresh` 抛第 3 节的异常时不往外抛。请求按「没认出用户」往下走，同时在 request 上记一个属性（常量放 auth，比如 `AUTH_UNAVAILABLE`），记 warn（照 4.1 的格式）。别的异常照旧抛。
- `LoginRequiredInterceptor`：现在没有用户就回 401。改成：没有用户、并且有这个属性，回 503 `SERVICE_BUSY` 加 `Retry-After: 1`，不回 401。写法跟现在的 `reject` 一样直接写响应，另加 `Retry-After` 头。前端收到 401 会清掉登录态，Redis 慢一下不能把人踢下线。只做第 4.1 节、不做这一条，就会出这个问题。
- 公开接口（`@PublicApi`）照常按匿名处理。现在的公开接口都不读当前用户，按匿名处理返回的内容一样。前端的登录态是本地有没有 token（`useSession`），只有 401 才清 token，所以 503 不会把人踢下线。`/api/users/me` 只提供用户信息和角色；它要登录，Redis 超时时回 503，前端要把这个错误当成「服务繁忙」，不能当成「不是管理员」「没实名」（第 6 节）。以后哪个公开接口要读「可能有的当前用户」，也要看这个属性，有就回 503，不能按匿名回 200。
- `findAndRefresh` 里 `HGETALL` 成功、续期的 `EXPIRE` 超时：这次请求继续使用已读身份。Redis 可能已执行续期，只是回复晚到，客户端无法据此判断实际过期时间。`TokenStore` 接住续期的异常，用 `DependencyFailures.classify` 判断：是依赖暂时不可用就记 warn（照 4.1 的格式），别的照旧抛。
- 管理接口（`/api/admin`）也一样：没有用户、有这个属性，回 503，不回 401。

### 4.3 登记

- `gate.tryAccept` 在请求线程上同步执行，抛的异常由 4.1 接住，回 503。登记的代码不用改。
- **重试是安全的**，不用改数据：`register.lua` 超时但其实执行了的，重试时去重位已经是 1，返回「已存在」。`RegistrationService.onAlreadyMarked` 接着走：库里已有，回 200 `ALREADY_REGISTERED`；库里还没有，冷却期内回 202，冷却期外按首次受理的款式和时间重发、回 200 或 202。不会是错误，也不会多一条登记。
- **超时那次脚本执行了、消息却没发**：去重位、首次受理、重发冷却都记上了，返回时超时，`publishAndAwait` 没跑，没有消息也没有行。这个人重试时：
  - 冷却（等于 `confirm-timeout`，默认 3 秒）还没过：回 202，这时其实没有消息在路上；
  - 冷却过了：拿到重发许可，按首次受理的款式和时间发消息，回 200 或 202。

  这和现在「确认失败、消息没发出去」是同一种情况，REG-1 已经覆盖：前端收到 202 轮询「我的登记」，一直是「处理中」就提示按原来的款式再提交一次（`web/src/lib/registration.ts` 现有的文案），那次提交已经过了冷却，会重发。这条路要有测试钉住（第 7 节第 4、9 条）。
- **生产上，503 之后的自动重试几乎一定落在冷却里。** 冷却 3 秒从脚本执行的时刻算；客户端 2 秒放弃，再等 `Retry-After` 1 秒，在第 3 秒左右重试。脚本只要比请求发出晚一点执行，重试就回 202，而且没有消息在路上。不会多一条登记，但对这批人自动重试没有用，要靠再交一次。所以前端在「503 之后的自动重试拿到 202」时，过了冷却（3 秒）还是「处理中」，就马上显示重交提示，不等现在的 20 秒（第 6 节）。
  - 不加长登记的 `Retry-After`：脚本执行的时刻没有上界，加多长都只能减少、不能消除这种情况，还让所有人多等。
- **截止前最后几秒的 503。** 脚本执行了、回复超时，重试时已经过了截止：`register.lua` 先判窗口，回 409 `REGISTRATION_CLOSED`。这个人有去重位、有首次受理记录，但没发过消息，不在名单里。「我的登记」会一直显示「处理中……截止前一直没变成已登记的话，请按原来的款式重新提交登记」，可截止后已经交不了。
  - 和现在截止前拿到 202、没来得及重交是同一类，这次不补。
  - 前端在「503 之后的自动重试拿到 409 `REGISTRATION_CLOSED`」时换一句话：「刚才那次没有确认成功，登记已截止」，不用普通的「已截止，不能补交」（第 6 节）。
- `register` 在调 `gate` 之前还查了发售和用户（MySQL）。那里连不上库，也由 4.1 回 503，重试同样安全。
- 202 那条日志补上分段耗时。这次 49 个 202 是 REG-1 设计里的行为，但「其余 43 条耗时花在哪一段」答不上来。`BrokerConfirmPublisher` 在回 202（过了确认时限）时记一行 info：
  - 记在哪：确认超时是在 `completeOnTimeout` 的线程上触发的，那一刻发送线程可能停在任何一段。所以各段的时间戳放在一个两边都能读的对象里（受理时建，发送任务和 `completeOnTimeout` 的回调都拿着它，`GuardedCorrelationData` 也可以拿着它；字段用 `volatile`），日志在 `completeOnTimeout` 的回调里记；
  - 边界：受理（交给发送线程池之前）、发送线程开始、拿到通道（发送前检查 `abortReason` 那一刻）、`basicPublish` 返回、截止；
  - 字段：`queueWaitMs`（受理到发送线程开始）、`channelMs`（到拿到通道）、`publishMs`（到 `basicPublish` 返回）、`confirmWaitMs`（发出到截止），没走到的段写 `-`；再写截止时卡在哪一段；
  - 带上 `dropId`、`userId`、`messageId`，好和「最后有没有落库」对上。

### 4.4 别的接口

这次只审了登记和登录。别的写操作前端不自动重试（第 2 节），用户手动再点。已知手动再点会拿到误导人的结果的，前端显示服务端的原话，不另做：

| 接口 | 怎么会这样 | 再点拿到什么 |
|---|---|---|
| `AdminDropService.publish` | 提交以后再调 `detail()` 查库，第二次拿不到连接就回 503 | 409 `DROP_NOT_DRAFT` |
| `AdminDropService.cancel` | 先 `UPDATE` 再调 `detail()` | 409 `DROP_NOT_CANCELLABLE` |
| `UserController.bindRealName` | 绑定以后调 `require()` | 409 `REAL_NAME_ALREADY_VERIFIED` |
| 登出 | 删 token 时超时，回 503 | 前端照样清掉本地的 token；服务端的 token 没删，最多还能用 30 分钟 |

## 5. 登录：不能自动重试

`AuthService.login` 先用 `verify_login_code.lua` 核对验证码（核对通过就删掉），再 `TokenStore.issue` 发 token。发 token 时超时，回 503；这时验证码多半已经删了。这次不改登录的流程，只约定：

- 登录接口的 503 **不自动重试**。不是安全问题：自动重试多半拿到 400 `CODE_EXPIRED`，让人以为自己输错了；
- 前端登录页遇到 503，提示「服务繁忙，请稍后再点登录；提示验证码失效的话，再重新获取验证码」，登录按钮保持可点。核对脚本没执行就超时的（比如连不上），原来的验证码还能用；这时马上去重新获取，会撞上第一次发送留下的 60 秒冷却，拿到 429。

发验证码（`sendCode`）超时回 503：`SET NX` 执行了、后面的命令超时的话，用户没收到短信，却要等发送冷却过了（最多 60 秒）才能再发，这期间重试拿到 429 `CODE_SEND_TOO_FREQUENT`。可以接受，前端照 429 现有的文案显示。

## 6. 前端（Claude 做）

后端合了以后，Claude 另开一个前端 PR，`docs/frontend.md` 在那个 PR 里改。`ApiError` 已经有 `status`、`code`、`retryAfterSeconds`。下表的「503」指带 `Retry-After` 的 503（第 2 节）：

| 接口 | 遇到 503 |
|---|---|
| 登记提交 | 按钮倒计时 `Retry-After` 秒（上限 10 秒），写「人太多，正在重试」，到点自动再交一次。用第一次提交的款式，不读倒计时期间单选框的值；从首次点击到自动重试结束都锁住款式选择和按钮，离开这场发售就取消尚未发出的重试。只自动一次，按用户的每次点击算，再 503 就让用户自己点。自动重试拿到 202：照现有的 202 流程轮询，从前端收到这次 202 起等 3 秒（取后端默认冷却时间，配置变更时需同步评估），仍未查到终态，马上显示重交提示（第 4.3 节）。自动重试拿到 409 `REGISTRATION_CLOSED`：写「刚才那次没有确认成功，登记已截止」 |
| 202 之后轮询「我的登记」 | `/registrations/me` 回 503：照常接着轮询，不把错误盖在「处理中」上 |
| 先到先得的抢购（fcfs 合了以后） | 同登记提交，`build/fcfs.md` 第 24 节（以 #28 合并后的为准）；`SALE_NOT_READY` 也一样 |
| 登录 | 不自动重试，见第 5 节 |
| 启动时取当前用户（`/api/users/me`） | 不当成没登录，不清 token。`useSession` 把 `/me` 的错误暴露出来：`RequireAdmin`、`UserLayout`、`RealNamePage` 在 `/me` 出错时显示「服务繁忙，稍后再试」和「重试」按钮，不当成「不是管理员」（不显示「需要管理员权限」），不当成「没实名」（不显示「去实名」和绑定表单）。已有缓存时刷新失败也按此处理，菜单、账号卡、表单暂时隐藏角色和实名结论及相应操作，可保留昵称等资料。 |
| 查询类页面（我的登记、我的订单、发售页等） | 用现有的 `ErrorState`（`components/PageStates.tsx`，带 `onRetry`，显示服务端的 `detail`），不另写；不清登录态 |
| 别的写操作 | 显示服务端的原话，不自动重试；手动再点可能拿到 409（第 4.4 节） |

401 的处理不变：只有 401 才清登录态。

另外几处：

- react-query 的自动重试（`web/src/queryClient.ts`）现在对所有非 4xx 的查询重试两次，退避不看 `Retry-After`，500 和不带头的 503 也重试，和第 2 节「只认 503 加 `Retry-After`」不一致。改成：「503 加 `Retry-After`」和网络错误（没收到响应）才重试，最多两次；间隔用 `Retry-After`（上限 10 秒），网络错误照现在的退避；500、不带 `Retry-After` 的 503 不重试。
- `web/src/lib/registration.ts` 加一个 `BUSY` 结果类型和文案。
- Vitest 至少这几条：带 `Retry-After` 的 503，登记倒计时以后自动重试一次，用的是第一次的款式；不带 `Retry-After` 的 503 不重试；503 不清 token，401 清 token；`/me` 出错时 `RequireAdmin` 不显示「需要管理员权限」；登录页遇到 503 不自动重发；自动重试拿到 202 以后，过了冷却显示重交提示；202 之后轮询遇到 503 接着轮询。

## 7. 测试

**单元测试**：`DependencyFailures.classify`：
- 第 3 节表里的每一种都照翻译以后的样子包一两层（比如 `QueryTimeoutException` 包着 `RedisCommandTimeoutException`），能认出来；
- `QueryTimeoutException(new TimeoutException())` 认成 Redis；`QueryTimeoutException` 包着 `SQLTimeoutException` 认不出来；
- MyBatis 那条四层链（`MyBatisSystemException → PersistenceException → CannotGetJdbcConnectionException → SQLTransientConnectionException`）认成 MySQL；
- `RedisReadOnlyException`、`RedisLoadingException`，message 是 `ERR Error running script … READONLY You can't write against a read only replica.` 的 `RedisCommandExecutionException`，都认成 Redis；`RedisBusyException`、`UncategorizedSQLException` 认不出来；message 里只有 `READONLY` 一个词、没有 `You can't write` 的 `RedisCommandExecutionException`（比如 `ERR user_script:1: READONLY …`）认不出来；
- `CannotAcquireLockException`、`DataIntegrityViolationException`、`IllegalStateException` 认不出来；
- `describe` 拼出的那一行里有认出来的类名、最内层的类名和 message、第一个 `com.fairdrop` 栈帧。

**集成测试**（用 `@MockitoSpyBean` 之类让依赖抛异常，不加新依赖）：

1. 鉴权（现有的 `TokenRefreshInterceptorTest` 跟着改）：
   - 要登录的接口，`TokenStore.findAndRefresh` 抛 Redis 超时：回 503，`code = SERVICE_BUSY`，`Retry-After: 1`；不是 401。管理接口也是 503。抛的是 Spring 翻译以后的样子（`QueryTimeoutException` 包着 `RedisCommandTimeoutException`），不直接抛 Lettuce 的类；
   - `findAndRefresh` 抛不是依赖超时的异常（`RedisSystemException` 包着 `WRONGTYPE`）：照旧 500。降级不吞真 bug；
   - Redis 超时期间，不带 token 访问要登录的接口：照旧 401（不碰 Redis，request 上没有那个属性）。
2. 公开接口，同样的情况：照常 200，按匿名返回。
3. `findAndRefresh` 读到了、续期超时：这次请求照常认出用户。
4. 登记：
   - `gate.tryAccept` 抛 Redis 超时、脚本没执行：503；再交一次照常 200；
   - 脚本执行了、返回时超时：spy 只在第一次调用时先调真的 `tryAccept`、再抛 Redis 超时，之后照常调真的方法。用重试客户端（下面压力测试的那个）交，它记下每次拿到的状态。断言依次是：503；202（等 `Retry-After` 1 秒重交，还在测试的冷却 1.5 秒里，这时库里没有行）；200 `REGISTERED`（重试客户端等过冷却再交）。落库后库里一行，受理时间是第一次脚本记下的那个。这样 503 → 202 → 等冷却 → 200 这条路至少在 spy 下走过一遍。fcfs 说明第 21 节第 9 条是同样的写法。
5. 服务层抛 `CannotGetJdbcConnectionException`：503。抛 `CannotAcquireLockException` 或别的运行时异常：照旧 500。
6. 异步：
   - 用 `@MockitoBean` 让 `BrokerConfirmPublisher.publish` 返回一个以 Redis 超时异常结束的 future：503 `SERVICE_BUSY`（`publishAndAwait` 只用 `thenApply`，异常会原样传出来）；
   - 让它返回一个永远不完成的 future，`spring.mvc.async.request-timeout` 调成 200ms，**同时把 `fairdrop.registration.confirm-timeout` 调成 100ms**：`RegistrationWindowWarmer` 启动时要求 confirm-timeout 小于 request-timeout，测试 profile 的 1.5 秒不跟着调，上下文起不来；publisher 已经被 `@MockitoBean` 换掉，调小不影响别的。断言 503 `ASYNC_TIMEOUT`（第 2 节），带 `Retry-After: 1`。MockMvc 不触发异步超时，这一条要走真实 HTTP（`webEnvironment = RANDOM_PORT`，仓库里已经有这样的测试）；配置不同，放一个单独的测试类。
7. 登录：`TokenStore.issue` 抛 Redis 超时：503。

**真故障的测试**：上面几条是测试自己造异常再抛，只能证明分类器认得测试作者想到的样子。下面几条让 Redis 真的慢、真的只读，走驱动和 Spring 真实的翻译。测试 profile 的 Redis 本来就经过 Toxiproxy 的 `redis-app`（`support/Toxiproxy`）；毒性和指向都在 `finally` 里去掉、改回，`TestStateReset` 在上下文启动时也会重置。

8. 鉴权：`redis-app` 加下行（Redis → 应用）2500 毫秒的 `latency` 毒性（`Toxiproxy.addDownstreamLatency`，大于 2 秒的命令超时），包住整个请求：要登录的接口回 503 `SERVICE_BUSY`，带 `Retry-After: 1`，不是 401；公开接口照常 200。
9. 登记，脚本执行了、回复晚到（第 4 条第二项的真实版本）：
   - 毒性不能包住整个请求，不然拦截器的 `HGETALL` 先超时，请求走不到 `register.lua`。用 `@MockitoSpyBean` 包 `RegistrationGate`：`tryAccept` 第一次调用时先加毒性，再调真的方法，`finally` 去掉毒性；之后的调用不加毒性，直接调真的方法，不然重交时又是 503；
   - 断言：回 503；去重位是 1，库里没有行；
   - 用重试客户端交：503 以后等 `Retry-After`（1 秒）重交，这时离脚本执行已经过了 3 秒，比测试的冷却（1.5 秒）长，拿到 200 `REGISTERED`；落库后库里一行，受理时间是第一次脚本记下的那个。
   - **变体：冷却内回 202 那一支也走一遍真故障。** 只加下行延迟时，冷却从脚本执行（t0）算，1.5 秒就过了，重交在 t0+3 秒，碰不到冷却；把冷却调长就碰得到。单放一个测试类，`fairdrop.registration.confirm-timeout` 调成 4 秒（冷却等于它；它要小于 `spring.mvc.async.request-timeout`，main 上是 10 秒，测试 profile 没改），其余同上。重试客户端拿到的依次是：503（约 t0+2 秒）；202（约 t0+3 秒重交，还在冷却里，库里没有行，也没有消息在路上）；200 `REGISTERED`（等过冷却，`confirm-timeout` 加 500 毫秒，约 t0+7.5 秒）。断言这串状态、库里一行、受理时间是第一次的、去重位是 1。重试客户端的冷却时长从当前上下文的配置读，不写死。代价是多起一个 Spring 上下文。
10. 只读节点：让 `redis-app` 指到从节点，交一次登记（`register.lua` 要写）。照 main 上 `RestartExemptionRealRedisSlowTest` 的做法（那个类的第 30、90、99、111 行）：
    - 标 `@Tag("slow")`，用 `make test-slow` 跑（拿着 compose 锁）：它改的是 compose 共用的 `redis-app` 的指向；
    - 开始前等从节点连着主节点（那个类的 `awaitReplicaLinked`）。`pointTo` 之前，等这个用户的 token key 和这场的登记窗口 key 都复制到从节点（`docker exec` 从节点跑 `redis-cli EXISTS`，等到 1，最多 30 秒）。没复制过去的话，拦截器读不到 token 回 401，`register.lua` 读不到窗口回 409，测试不稳；
    - `Toxiproxy.pointTo(REDIS_APP_PROXY, REDIS_REPLICA_UPSTREAM)` 以后，按 run_id 等应用连上从节点（应用这边读到的 `run_id` 等于从节点的），再交登记。`pointTo` 会断开代理上已有的连接（`support/Toxiproxy.java` 的注释），不等的话 Lettuce 还在重连，命令超时或者连不上，同样回 503；
    - 拦截器那边：`HGETALL` 在从节点上照常读到；续期的 `EXPIRE` 碰上只读，`TokenStore` 照第 4 节接住、记一条 warn，这次请求照样认出用户；
    - 断言回 503 `SERVICE_BUSY`，**并且认出来的是只读那一行**：抓 4.1 那条 warn（登记路由的那一条，不是 `TokenStore` 续期的那一条），里面认出来的类名是 `RedisReadOnlyException`；或者在测试里直接对 cause 链断言。只看 503 不够：连接异常、命令超时也回 503；
    - `finally` 里 `Toxiproxy.restoreRedisApp()`，再按 run_id 等应用连回主节点，免得影响后面的测试；
    - `runIdOrNull`、`runIdOf`、`awaitReplicaLinked` 现在是那个类的私有方法，挪到 `RegistrationTestBase` 共用；
    - 测试把 cause 链的样子打印出来（各层的类名、最内层 message 的开头），写进 `changes/dep-timeouts.md`。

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
  - 这道 5% 的门槛在正式的空闲窗口里看（拿着 compose 锁，机器上没有别的压测）。超了算 D16 的已知问题，单独跟，**不挡 dep-timeouts 的验收**：dep-timeouts 的验收看第 7 节的功能测试（协调人定的，第 13 节）。引出这份说明的那次压测，第一次就 503 的是 18.5%，D16 修好以前这一条多半是红的。
- 两个「同一用户」的场景：503 重试以后，原来的断言照做：库里一行，BITCOUNT 是 1；发出的消息数不超过「这一波用了几个冷却期」。用时从第一个请求发出算到最后一个重试回来，重试拉长了用时，上限跟着变大。
- 测试输出里打印每个场景第一次提交的 200、202、503 各多少，以及重试了几轮、多少人。
- 造用户阶段的 Redis 超时不经过 HTTP，不在这个模块里，见计划待定 D16。

## 8. 压测的口径

报告的数由 `bench/LoadGen.java` 写的 `summary.json` 出，`bench/summarize.py` 生成报告的表，`bench/check-run.py` 判一次运行能不能用。现在这几处 503 和 500 都混在一起：`errorRate` 把所有非 2xx 都算进去，报告的「错误率」一列用的就是它；`check-run.py` 没有一条管 500。要改这几处：

- `LoadGen.passSummary` 加 `http503`、`http5xxOther`（503 以外的 5xx）、`errorRateExcl503`（503 以外的非 2xx 请求数除以全部请求数，含 4xx 和未收到响应的客户端异常）、`rate503`。`errorRate` 留着，旧结果只有它。
- `summary.json` 加 `still503AfterRetries`：补登轮结束以后，`latest[]` 里还是 503 的人数；加 `asyncTimeouts`：主轮和补登里 `503:ASYNC_TIMEOUT` 的次数。
- `timeline.csv` 现在只有一列 `http5xx`。改成 `second,http200,http202,http4xx,http503,http5xx,exception`，`http5xx` 只算 503 以外的。现在没有脚本读这个文件，改列不影响别处。
- `summarize.py` 的 `load_table` 把「错误率」拆成「其他错误率（除 503）」和「503（主轮）」两列。旧结果没有新字段，从 `byStatus` 算（键的开头是状态码）。
- `check-run.py` 的 `mode_checks` 和 `drill_checks` 都加两条 invariant：503 以外的 5xx 是 0；`asyncTimeouts` 是 0。`mode_checks` 算主轮加补登。`drill_checks` 还要算上切主演练里换款式的那一轮（LoadGen 的 `switchSkuForLostUsers`）：它就在切主前后，最可能碰上 `READONLY`，它的 `byStatus` 记在 `failover.json` 的 `skuSwitch` 里，不在 `summary.json` 的主轮和补登里。`byStatus` 的键开头是状态码，后面可能带 `:code`，`ASYNC_TIMEOUT` 按 `503:ASYNC_TIMEOUT` 数；没开换款式的演练没有这一段，只算主轮加补登。已提交的 13 次演练，主轮和补登都没有 500；切主时的 `READONLY`、`LOADING` 这次算成 503（第 3 节），所以演练也加。
- `bench/drill.sh` 的日志模式表加 4.1 那条 warn 的固定前缀「依赖暂时不可用」。原来按类名数的 `RedisCommandTimeoutException`、`RedisConnectionFailureException` 照样能数：warn 里带着认出来的那一层的类名。
- 重试不改：LoadGen 的补登轮本来就让没拿到 200 的人等 `retry-wait-ms`（3.5 秒，比 `Retry-After` 和冷却都长）再交，最多 3 轮，503 的人和 503 之后拿到 202 的人都在里面。
- `docs/benchmark.md` 写明：报告里的 500 只算真 bug；503 是 `SERVICE_BUSY`：依赖暂时不可用，或者模块主动回的暂时忙（比如 fcfs 等调拨锁等满，`fcfs.md` 第 11 节）；单列主轮的 503 数和 `still503AfterRetries`。以后 fcfs 压测里的 503 不全是依赖超时。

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

别的模块以后遇到依赖超时，HTTP 请求链路上什么都不用写：异常往上抛，全局处理会接住。后台消费者、定时任务要分辨依赖超时的（比如 fcfs 的消费者碰到 Redis 出错放回队列），调 `DependencyFailures.classify`。要前端自动重试的接口，说明里写明为什么重试安全（`_architecture.md` 第四节）。

## 11. 用到的模式

| 模式 | 用在哪 | 为什么 | 不用会怎样 |
|---|---|---|---|
| 异常分类集中在一处 | `DependencyFailures` 加 `GlobalExceptionHandler` | 哪些算「依赖暂时不可用」只在一处定 | 每个模块自己 catch Redis、JDBC 的异常再翻成 503，漏一处就又是 500，各处的判断也会不一样 |
| 降级 | `TokenRefreshInterceptor` 在鉴权超时时按匿名往下走 | 公开页面不需要知道你是谁也能看 | 发售页这类公开页面，Redis 慢一下就整页报错 |

考虑过但不用的：

- **服务端自动重试**（比如 Spring Retry 包住 Redis 调用）：依赖已经慢了，服务端再重试只会把负载放大，还吃掉请求的时限。重试交给客户端，由 `Retry-After` 控制节奏。
- **Redis 熔断**：根因还没查清（D16），先不加。熔断打开时回的也是 503 加 `Retry-After`，以后要加，约定不用改。

## 12. 要改的文档

- `docs/api.md`：错误码表加 `SERVICE_BUSY`、`ASYNC_TIMEOUT`，写明 `Retry-After` 和「可以再试」的意思：默认不保证重试安全，登记可以自动重试，登录不自动重试。
- `docs/design.md`：依赖超时为什么回 503、不回 500；为什么鉴权超时不能回 401。
- `docs/testing.md`：压力测试的新断言和 503 的统计。
- `docs/benchmark.md`：第 8 节的口径。
- `CHANGELOG.md`；`docs/handoff/changes/dep-timeouts.md`（写一节「用到的模式」）。
- `docs/frontend.md` 不在这个 PR 里改，Claude 做前端时改。

## 13. 验收

- `make test`、`make web-test` 全过；`make stress-test` 跑一次，两个不同用户的场景人人登记上，输出里有每个场景第一次提交的 200、202、503 条数和重试的轮数、人数，500 和 `ASYNC_TIMEOUT` 都是 0。「第一次就 503 不超过 5%」那条不算进验收（协调人定的）：超了记进 `changes/dep-timeouts.md`，算 D16 的已知问题单独跟（第 7 节）。
- 第 7 节第 8–10 条的真故障测试过（第 10 条用 `make test-slow`）；只读节点的异常样子写进 `changes/dep-timeouts.md`。
- 第 7 节每一条都有测试。
- 要登录的接口在 Redis 超时时回 503，不回 401。
- 除了 `TokenRefreshInterceptor` 和 `TokenStore`（续期失败），HTTP 请求链路上没有哪处为了翻成 503 去 catch；这两处也是调 `DependencyFailures.classify`，不按类名判断（`git grep` 查 `RedisConnectionFailureException`、`QueryTimeoutException`、`CannotGetJdbcConnectionException`、`RedisReadOnlyException`，只在 `common` 和测试里出现）。
