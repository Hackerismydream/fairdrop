# dep-timeouts 依赖故障与登记重试

## 表与接口

沿用现有 MySQL 表、Redis key、请求路径和请求体。HTTP 新增两种 Problem Details 响应，两者都带 `Retry-After: 1`。

| code | 触发条件 | 调用方可观察到的结果 |
|---|---|---|
| `SERVICE_BUSY` | Redis 命令超时、连接失败、只读或加载中，MySQL 取不到连接，或业务主动返回暂忙 | 503，detail 为「服务繁忙，请稍后重试」。服务端可能已经完成部分操作。 |
| `ASYNC_TIMEOUT` | MVC 异步请求到期 | 503，服务端记 ERROR，压力测试和演练均要求次数为零。 |

## 行为与公共基础

- `TokenRefreshInterceptor` 给读身份失败的请求加 `AUTH_UNAVAILABLE`。公开页可匿名使用，用户和管理接口回 503。未带 token、token 不存在时仍回 401。只在续期失败时，`TokenStore` 继续返回刚读到的身份。若只是 EXPIRE 回复超时，TTL 可能已经更新，HTTP 响应不能证明 TTL 仍是旧值。
- 登记脚本写了去重位但回复超时，服务端可能还没发消息。原款式重交若落在冷却内会收到 202。过冷却重交才按第一次受理的时间和款式发消息。窗口已关时返回 409。登录可能在签发 token 前已消费验证码，应由用户手动重试。
- `DependencyFailures.classify(Throwable)` 在前十层中返回首个匹配的 `Optional<Match>`。`Match.dependency()` 可供后台消费者选择动作。`describe(match, error, operation)` 生成一行诊断，HTTP 使用路由模板，后台可以给队列或任务名。`BizException.serviceBusy()` 供需要主动报告暂忙的业务使用。
- 登记等 broker 确认到期时，按 dropId、userId、messageId 记录排队、取通道、发送、等确认的毫秒数。正在进行的阶段记到截止，后续阶段记 `-`。根据 `stage` 查这一条消息卡在哪里。
- 压力测试逐人对照最终 200、库里的款式和受理时间，首次 503 超过 5% 会失败。报告分列主轮 503、补登后仍 503、其他错误率。模式与切主演练检查其他 5xx 和异步超时，后者也检查换款式轮。

## 用到的模式

| 模式 | 类 | 用途 |
|---|---|---|
| 集中异常分类 | `DependencyFailures`、`GlobalExceptionHandler` | 一处识别 Spring、Lettuce 和 JDBC 包装链。普通请求直接抛出异常，主动降级和后台调用方可复用相同分类。 |
| 鉴权降级 | `TokenRefreshInterceptor`、`LoginRequiredInterceptor`、`TokenStore` | 区分无法核实身份与身份无效，公开页可继续浏览，已读到的身份可以完成当前请求。 |

## 给课程的改动

第 6 章的统一错误处理补入两个 503 及重试头。第 8 章双拦截器与 token 续期区分读失败、续期失败、token 失效。第 10–12 章讲登记确认与压测时，区分首次提交、冷却内 202 和最终落库。超时后的去重位本身不能证明消息已经发出。第 12 章的错误率表要标清是否包含 503。

## 实测

真实只读副本的登记异常链为 `RedisSystemException → RedisReadOnlyException`，根因以 `READONLY You can't write against a read only replica. script:` 开头。两条 WARN 同属登记 POST 路由，匹配层均为 `RedisReadOnlyException`。续期的首个业务栈帧是 `TokenStore.findAndRefresh`，脚本的是 `RegistrationGate.run`。测试在 finally 中按 run_id 确认连回原主节点。

开工基线为 286 项后端、60 项前端。补齐本模块用例后，默认后端套件 304 项通过。同步 main 的抽签压测后，默认套件 307 项通过，耗时 3 分 53 秒，失败、错误、跳过均为 0。全套 slow 3 项通过，其中只读副本 1 项、原有的重启与提升副本 2 项。前端 60 项通过。脚手架 23 项通过，迁移检查覆盖当前 schema 和三份旧 schema。

**冒烟，不上简历。** `make stress-test` 四项通过。下表为首次请求，四组均未触发重试。首次 503 比例在两个不同用户场景分别为 0/1000、0/200，最终全部登记上。5% 门槛按原样保留，D16 在正式空闲窗口另测。

| 场景 | 200 | 202 | 503 |
|---|---:|---:|---:|
| BROKER_CONFIRM，千人 | 1000 | 0 | 0 |
| SYNC_DB，200 人 | 200 | 0 | 0 |
| BROKER_CONFIRM，同人 200 次 | 43 | 157 | 0 |
| BROKER_CONFIRM，消费者暂停，同人 200 次 | 1 | 199 | 0 |

80 人模式冒烟全部 200。4000 人切主演练丢位 541 个，主轮 3459 个 202，换款式轮 541 个 202。一轮补登后 4000 人均获确认并入库，确认后缺席、款式错配、其他 5xx、异步超时均为零。两组原始记录都在忽略目录 `bench/results/local-dep-timeouts/`。

## 提交

- `d8728f2` 统一异常分类、鉴权降级、确认计时、功能与压力测试。
- `6d44316` 按轮次核算 503，兼容历史报告，补换款式和补登的报告回归。
- `a8844ce` 修正续期故障桩。
- `dd7f1b5` 仅核实当前请求的 EXPIRE 调用。
