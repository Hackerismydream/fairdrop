# 登记并发测试拆分与故障定位

## 为什么同一个千人用例会报不同的错

| 发生在哪一步 | 已有运行证据 | 对用户和测试的含义 |
| --- | --- | --- |
| 准备已实名用户 | `RegistrationTestBase.verifiedUsers(1000)` 串行插入用户并调 `TokenStore.issue`。一次全量回归在 `MULTI` 申请 Lettuce 专用连接时抛出 `RedisConnectionFailureException`，最内层是 `Connection initialization timed out after 2 second(s)`。50 并发的 SYNC_DB 多用户用例也在造用户时遇过 Redis 命令超时。 | 这个阶段还没创建并发登记的线程池，也没有发 HTTP。测试沿用 `spring.data.redis.timeout=2s`；堆栈是 `StandaloneConnectionProvider` 建连，测试 classpath 没有 Commons Pool 2。这里没有等 MySQL 连接池或 RabbitMQ 确认的证据。 |
| 登记发出后，等 broker 确认 | 一次实跑为 951 个 200、49 个 202。同一发售有 49 个不同用户的日志写明“受理后 1500ms 内没等到确认”，没有发送队列已满的日志。其中 6 个用户另有记录，发送线程拿到连接和通道时已过截止，消息未发出。 | `RegistrationGate.Result.answeredAtNanos` 是 Lua 返回的时间。排入 8 线程发送池、取 Rabbit 连接和通道、发送、等回执共享 1.5 秒预算。队列容量为 2000。到期返回 `202 PROCESSING` 符合 REG-1；客户端要能查询和重试。其余 43 条耗时花在哪一段、最终是否落库，现有日志无法逐条确定。 |
| 登记发出后，访问 Redis | 另一次千人实跑有 803 个 200、12 个 202、185 个 500。对应的 185 份服务端 Redis 命令超时栈中，107 份经过鉴权的 `TokenStore.findAndRefresh`，78 份经过登记的 `RegistrationGate.run`。 | 这一组 500 是真实 HTTP 失败。业务目前会将这些未处理异常映射为 500；压力分组只改变测试入口，线上依赖超时的处理由登记模块评估。 |
| 同一用户的重发冷却 | 另有一轮 200 个重复请求，测试端计时 1100ms、冷却 1500ms、队列新增 2 条。Lua 以 Redis 的 TTL 控制重发；测试以 JVM 的经过时间计算条数上限。 | 已保留原断言和负载。该轮缺少 Redis 两次发放许可的时间，暂不能判定第二条是否发生在 Redis 的同一冷却期内。 |

千人用例准备好 1000 个用户后，才让 200 个平台线程通过同一个起跑门发真实 HTTP 请求。对这类用例，“全部 200”同时要求登记逻辑正确和共享环境在固定时限内完成工作。已有同提交记录显示，限制测试 JVM 为 768 MiB、4 个可见处理器时通过。两项限制同时变化，现有数据分不出堆、GC、CPU 调度和中间件负载各占多少。[PR #11 的三次运行](https://github.com/Hackerismydream/fairdrop/pull/11)

登记确认时限在测试环境为 1.5 秒，应用默认值为 3 秒。代码和配置见 [RegistrationService](../../../src/main/java/com/fairdrop/registration/RegistrationService.java)、[BrokerConfirmPublisher](../../../src/main/java/com/fairdrop/registration/broker/BrokerConfirmPublisher.java)、[应用配置](../../../src/main/resources/application.yml) 和 [test profile](../../../src/test/resources/application-test.yml)。

另一次基线的开抽就绪用例在提交 20 人时拿到 409。原测试先开 4 秒窗口，再造用户、停消费者、等主队列消费者变为 0。现在先做完这些准备再开窗，保留 4 秒窗口和截止前、积压、排空三个阶段的原断言。

## 表、接口、行为

业务表、接口、确认时限和线程池配置均沿用原值。默认的 `make test` 运行小规模并发功能场景；`make unit-test` 排除集成、slow 和 stress；`make stress-test` 单独运行 4 个压力场景。两档调用同一组断言。起跑门的就位等待超时会直接失败，防止 200 个线程没有到齐却按满并发报通过。不同用户的 BROKER_CONFIRM 压力场景仍要求 1000 个请求全部返回 200 REGISTERED、1000 条数据库记录、1000 个去重位，以及相符的受理时间。

## 给课程的改动

第 10–12 章讲登记并发、重发冷却与三种确认模式时，演示千人提交时改用 `make stress-test`。日常功能验证继续用 `make test`。规模对照见[测试说明](../../testing.md#登记压力测试)。一次执行只能作为冒烟，不上简历。

## 用到的模式

同一条断言路径接收两组请求规模；通过 JUnit 标签选择。业务分层没有调整。

## 本地验证

测试在同一把 compose 锁下依次执行，复用已启动的中间件。两轮默认套件分别在压力套件之前、之后运行。测试 JVM 均未指定堆上限或可见处理器数。

| 命令 | 通过 / 失败 / 错误 / 跳过 | 用时 |
| --- | ---: | ---: |
| `make unit-test` | 53 / 0 / 0 / 0 | 5.385 秒 |
| `make test`（第一轮） | 226 / 0 / 0 / 0 | 2 分 20 秒 |
| `make stress-test`（冒烟，不上简历） | 4 / 0 / 0 / 0 | 30.907 秒 |
| `make test`（第二轮） | 226 / 0 / 0 / 0 | 2 分 08 秒 |

对照 Surefire 的用例明细，默认两轮的 226 项相同，含全部四个小规模用例；与压力套件的四个方法交集为空。`make web-test` 的 lint、类型检查和 60 个 Vitest 测试通过。`bench/check-migrations.sh` 的新库及旧库重复迁移比对均通过。

## 提交

`208bcce` 将登记压力场景移到独立的测试入口。
