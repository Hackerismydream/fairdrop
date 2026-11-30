# ai-gateway 模型调用网关

## 表与接口

迁移 `0006-ai-gateway.sql` 新增两张表。其他模块通过 application 层接口调用网关。

| 表 | 第 20 章要对应的字段和行为 |
|---|---|
| `fd_ai_call` | `call_key` 全局唯一。按 feature、业务引用、评测批次、模型、提示词 id 和版本查账；存提示词和首轮 messages 的 SHA-256。一次调用一行，按 HTTP 请求逐次累加 attempts、未命中输入、缓存读、缓存写和输出 token、微元费用。供应商未报的桶为 NULL。 |
| `fd_ai_budget` | 主键为 feature 与上海时区的日期；每次请求预留一次。预算预留、调整金额都落在预留日，同一笔结账同时累加调用记录。 |

- `LlmGateway.call(LlmRequest)` 供规则检查、帖子审核接入。失败状态返回调用方，由业务决定能否发布、是否转人工。
- `LlmGuard.open(CallMeta)` 供自带请求流程的调用方使用。先检查 settled；每次请求前 beginAttempt，结束后 endAttempt，整次调用 finish，最后 close 释放名额。超过总期限停止发送，半开探测只发一次。熔断拦住再次发送时，票据的 lastOutcome 提供上次传输结果。上次是 2xx 但调用方仍需要更多输出时，默认以 ERROR/INCOMPLETE_OUTPUT 结束；结构化层改用上一次具体的解析错误。
- 管理员只读路径为 `/api/admin/ai/features`、`/calls`、`/calls/{id}`、`/summary`（后三条同一前缀）。bench 管理探针为 `POST /api/admin/bench/ai/probe`。参数和字段见 [API 文档](../../api.md)。

首次插入 `fd_ai_call` 时，唯一索引检查可能因并发回滚发生死锁。MySQL 明确回滚该事务后，`GuardService.open` 最多共尝试三次占位，每次使用独立事务。同键请求复用胜出者的行，预算和模型调用仍只执行一次。课程里讲幂等时，需同时说明唯一键冲突与数据库已回滚死锁事务这两条路径。

## 行为与课程

第 20 章应按两层接口讲解网关。旧设计的 purpose、数值 ref_id 和两栏 token 已由 feature、字符串 ref_key 和四个互斥 token 桶取代。同键查到 PENDING 时返回 IN_FLIGHT，已完成的调用直接复用，过期记录写 ABANDONED。重试前熔断打开时保留最后一次结果；2xx 内容未通过校验，再问被挡住时返回 PARSE_FAILED。

四个桶里有三种输入和一种输出。审查确认输入估价用未命中输入、缓存读、缓存写中已配置的最高价。每次取配置额和公式额的较大值，调用方还可按请求提高预留；配置额小于公式值时启动告警。DeepSeek 价格分时段，当前单组费率按高峰价核算。已锁定的提示词和 Schema 一起升版，改版前的冻结集对比由相应业务模块执行。

管理响应由 interfaces.AiAdminResponse 输出金额和带偏移的时间；application 查询服务返回调用行及原始统计。第 20 章的超时示例使用共享建连上限 1 秒，帖子审核的一次请求上限为 3 秒。建连上限大于或等于任一功能的请求上限时，启动日志会指出该功能。断连是否退款取决于请求是否确定未送达，收过 2xx 响应头后断开且缺 usage 按预留额结算。402 退款并计入熔断，只有输入总数时按最高输入价记入未命中桶并标记估算。

公共网关与探针已实现。规则检查、黄牛帖识别、粉丝客服和 客服的内部模型入口分别由后续模块接入。当前课程可以引用桩演练和守卫行为；业务效果与简历数字留待统一测量。

## 用到的模式

| 模式 | 类 | 使用原因及省掉后的影响 |
|---|---|---|
| 准入责任链 | `AdmissionCheck`、`AvailabilityCheck`、`CircuitBreakerCheck`、`ConcurrencyCheck`，由 `GuardService` 顺序执行 | 先检查可用性，再取探测与并发名额；每一环登记释放动作，拒绝时逆序释放。分支各自清理容易漏还名额。 |
| 适配器 | `DeepSeekModelClient` 实现 `ModelClient` | 把 HTTP、usage 字段与 Retry-After 转为统一的请求结果，避免把供应商格式写进熔断和结账。 |
| 策略 | `DeepSeekModelClient` 和 `StubModelClient` | 按 provider 切换；测试可编排超时、坏 JSON 和重试，无需连接供应商。 |
| 状态机 | `CircuitBreaker`、`AiCall` | 半开探测名额与对应一代请求绑定；迟到结果不能改变新一代状态。调用只允许从 PENDING 结束，数据库条件更新防止并发覆盖。 |
| 仓储 | `AiCallRepository`、`BudgetRepository` 与 MyBatis 实现 | 把持久化条件和 SQL 留在 infrastructure，用例保持预留、发送、结算的顺序；拆成先读余额再写会超支。 |

## 公共基础与测试隔离

提示词锁文件位于 `src/main/resources/ai/prompts/LOCK.json`。两张新表登记在 `test-drop-tables.sql`，由已有的建删表顺序测试校验。网关没有 Redis 状态，`TestStateReset` 的 Redis 前缀表继续只管理已有前缀。ArchUnit 检查 domain 依赖白名单、JDK HTTP 与数据库依赖禁令、基础设施包的完整包名边界。调度在 config/SchedulingConfiguration 全局启用，StalePendingJob 使用默认调度器。

## 六段演练（冒烟，不上简历）

`bench/ai/gateway-drill.sh` 通过。PR 附各段的桩请求数、调用状态和四项对账结果，当时的原始 JSON 保存在本地 `bench/results/local-*/drill-summary.json`。本轮修订后的本机桩收到 153 次请求，调用行记录 153 次，恢复只放行 1 次探测，四项对账为 0。本次跟进将六段演练登记为窗口第 3 段的 ai 块。用 `--only ai` 运行后，四项对账从 `ai/gateway-drill-<轮次>/drill-summary.json` 进入窗口 INDEX；并发只登记正向超额，原始差值保留。各段清桩计数时保留熔断窗口，故障段开始时窗口仍可能含上一段的 500。正式数字留待统一压测。

## 本地验证

起点 `d266e4c` 的后端基线共有 226 条，第一次有 1 条登记用例返回 409；单独复跑通过。前端基线首次通过 59/60，重新执行 `make web-test` 通过 60/60。

PR #25 的 `make test` 通过 259 条，失败、错误和跳过均为 0。其中网关集成 20 条、HTTP 客户端与提示词锁 10 条、架构约束 3 条。初版的 `make web-test` 的 lint、类型检查和 60 条测试通过；`npm run e2e` 的浏览器走查通过 1 条。迁移脚本验证当前库空操作和两个旧库各重复迁移两遍，结果一致。

建连超时小修的 `make test` 通过 261 条，失败、错误和跳过均为 0。新增回归使用只接收 TLS 握手的本机桩，核对帖子审核的账本和预算都退至 0 微元，并检查等于或超过单次请求上限时的启动告警。

窗口接入新增两个真实 MySQL 集成场景，分别在同键、相邻键的并发 INSERT 已到达数据库后撤回占位。原实现两例都报 1213；修复后分别核对一条、两条调用及对应预算。离线脚手架共 17 个用例，新增用例确认三轮均进入 INDEX，失败归档中的非零值会使索引核对失败。

## 提交

- `c497b5b` 占位插入遇到 MySQL 死锁后用新事务重试，覆盖同键和相邻键两个交错。

- `d3797d3` 网关、配置、迁移、管理查询和自动化测试。
- `3ef1eda` 本机桩模型、六段演练、接口与设计文档。
- `3a86e37` 直接读取已提交的预算验证跨日结账，补充守卫接口的使用契约。
- `fbc2fa6` 审查修订，按断连阶段和四桶用量计费，分开守卫、原始查询与 HTTP 表达。
- `eee3962` 建连超时误扣预算的回归测试及启动告警边界。
