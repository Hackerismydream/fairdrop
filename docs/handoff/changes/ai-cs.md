# ai-cs 说明变更（PR #42）

这次交付的是粉丝客服的实现说明。现在能复现的是锁定版 dsh 的进程链、ACP 会话和本地模型桩。下表中的客服表、接口和前端行为在实现 PR 验收。

| 归属 | 实现要增加的表或接口 | 读者会看到什么 |
|---|---|---|
| cs / Java | 迁移 `0009-ai-cs.sql` 的 `fd_cs_session`、`fd_cs_message`、`fd_cs_action`。公开的 `/api/cs/**` 提供会话、SSE、转人工和待确认单，`/api/admin/cs/**` 提供记录与处理状态 | 粉丝只能看本人的记录。放弃中签需登录并点卡片，超时关闭的订单按实际关单原因显示。转人工后由工作人员按注册手机号联系。会话内容保留 30 天。 |
| cs / dsh | 同一迁移的 `fd_cs_dsh_session`、`fd_cs_dsh_event`、`fd_cs_turn_stat`。插件负责写入，Java 负责业务收尾和清理 | 一个写句柄持有租约和 fence，接手以后旧写入、旧释放均无效。启动先独占 work-dir，再核对 pid、启动时刻、槽位 home。每次挂上换 MCP 令牌。 |
| common / ai | 回环连接器提供 `POST /internal/ai/v1/messages`（模型中继）、`POST /internal/cs/mcp`（业务工具）。ai 增加本轮错误码查询，bench 增加按 evalRunId 读重放次数的接口 | 模型 key 只交给 Java 网关。网关按客服会话与 Java 轮次记账。当前轮出现 `HTTP_400`、`HTTP_422` 或 `INPUT_TOO_LONG` 就关成 `CLOSED/TOO_LONG`，保留历史，引导另开会话。 |
| drop / draw / payment | `DropQueryService.viewVisible` 提供款式名额，`get_my_draw` 组合 `MyDrawQuery.find` 与本场本人订单，确认调用 `ForfeitService.forfeit` | 候补第 N 位是抽签时的位次，已递补要同时回答订单状态。剔除原因沿用 draw-api 的中文文案，包括「关联到黄牛帖、经人工复核」。 |

## 课程需要跟进的说法

- **第 21 章「粉丝客服 Agent」**讲 Java → Node 的 ACP 进程链。锁定版的插件运行在这个 Node 里。进程间接手可以尝试恢复已提交历史；工具执行中崩溃能否继续，要看第 18.3 节对 `tool_use/tool_result` 的实测。粉丝查的是款式名额和门店列表。工具从会话令牌取用户，调用还要求当前有一轮在跑。
- **第 18 章「大模型调用网关」**讲 Messages SSE、按步骤记账、网关重试和会话关闭。真实单价取网关配置，插件的加权 token 只管准入。评测 s、t 都取计分会话，重开总成本单报。使用成绩须同时满足无 skipped、无重放、四个 token 桶对账无差异。正式结果才登记到简历指标。
- **第 20 章「黄牛帖识别与线索关联」**引用剔除原因时保留「经人工复核」。**第 16 章「先到先得与写热点」**讲连续推迟最多两个宽限期，强制补偿轮只计 `compensate_defer_capped`，之后有错误重新起算。

## 用到的模式

`CsCallContextResolver` 由 ai 定义、cs 实现，把会话号和轮次交给模型中继，避免 ai 查 cs 的表。`AgentGateway` 把 ACP 读写与认领、收尾事务分开。`CsSession`、`CsAction` 的状态迁移与条件更新一起约束并发；消息 ID 防止重复开轮，待确认单把模型发起与粉丝执行分为两步。MySQL 租约和 fence 保护跨进程的日志；`AgentPool` 用固定槽位、闲置腾位和退避重启控制进程数量。各模块自建线程和计时器，长任务从全局调度线程移交到所属模块。

## 本地验证

- 在合入 main 后的分支运行 `make test`，持仓库锁并复用现有中间件。289 项通过，失败、错误和跳过均为 0，Maven 用时 3 分 28 秒。
- **冒烟，不上简历。** Java 21、Node 26.4.0、dsh 0.2.2-rc.5。在临时 home 给 ACP profile 加探针及第 5.2 节的遥测、包管理禁用项，`initialize` 与 `session/new` 均成功。两次 `descendants()` 都为空，插件与 dsh 同 PID，父 PID 为 Java。会话探针快照有 93 个活动条目（含探针），其中没有被禁的遥测和包管理项。这是 spike 配置的观测，最终客服补丁需在实现 PR 重新取列表。
- 现有 `spikes/dsh/baseurl/run.sh` 对应的回环桩测试 8 项通过，`node --test policy.test.mjs` 1 项通过。另用同一 SSE 用例将遥测导出指向已验证可达的本地接收端，2 轮会话、3 次模型桩请求、1 次 MCP 查询；从开始对话到关闭会话、dsh 退出，接收端新增 **0 条 TCP 连接、0 个 HTTP 请求**。
- 实现 PR 回填 `make cs-agent-test`、`make cs-e2e`、dev 桩评分、迁移 0009 的结果。尤其记录中断工具时序列能否配对、恢复轮的回答或关闭结果、换槽后的实际插件轮次。现有 spike 覆盖不到业务插件的 MySQL 写入和中继收尾。

## 提交

`6ab19be` 合入 main，`3a57287` 修订 FCFS 补偿边界，`d6834c6` 修订客服和网关说明。实现与课程数字的验收位置见 [ai-cs 说明第 18 至 20 节](../build/ai-cs.md#18-测试)。

## 实现交接

## 课程中的业务入口

粉丝在 `/cs` 查询发售规则和本人的登记、抽签及付款状态。候补位次是抽签时的位置，是否收到递补订单由 payment 查询。获得后续名额和付款是两个不同事件。门店只返回地址和营业时间，各款式有独立名额。

模型可建放弃确认单。卡片金额、款式和付款截止取订单，只有粉丝在页面确认才会进入 payment 的 forfeit。模型不得付款、改抽签、查询其他账号或代替粉丝确认。重复点击按确认单和订单状态读回。工作人员在 `/admin/cs` 查看待人工会话，在站外联系粉丝，再在管理页标记已处理。

迁移 0009 的六张表见数据库文档。聊天和工具原文在会话表内按最近活跃保留 30 天，网关步骤账仅记哈希、模型、状态、用量和费用。未报告的 token 桶及未定价的费用保持可空。工具令牌每次挂载重新签发，库中只存摘要。

## 用到的模式

| 模式 | 位置 | 作用 |
|---|---|---|
| 依赖倒置 | CsCallContextResolver、CsCallContextProvider | ai 在不接触客服表的前提下取得 Java 认领的轮次和会话号，避免模块环 |
| 端口与适配器 | AgentGateway、AgentPool、AcpConnection | 轮次用例可独立测试，ACP 请求编号和进程通信留在适配器内 |
| 状态迁移 | CsSession、CsAction、JdbcCsRepository | 入口判断给出稳定错误，条件更新确保同一轮和卡片只能被认领一次 |
| 两步确认 | CsTools、CsActionService、ActionCard | 模型建卡和本人确认分开，粉丝在产生不可逆效果前能核对订单 |
| 幂等键 | CsTurnService、CsActionService | clientMessageId 关联已落库的一轮，确认单号防止重复执行 |
| 租约与 fence | mysql-persistence | 每批事件跟当前写权在同一事务内校验，租约过期后旧进程不能覆盖新进程 |
| 进程池与闲置淘汰 | AgentPool、SessionPlacement | 优先最少挂载的 UP 槽位，容量用尽时断开最久未用的闲置会话 |
| 监督和退避 | AgentPool | 握手失败和子进程退出后按上限退避重启，恢复后可再次服务 |

## 插件与模型预算

最终补丁在 [cordis.patch.yml](../../../cs-agent/cordis.patch.yml)。它关闭默认编程工具、自动模型请求、供应商重试、遥测、文件会话存储，装入 mysql-persistence、position、budget、audit 和 session-stats。运行时从每个槽位的实际 loader 采集已激活 ID 和模型接收超时。锁定版 dsh-llm-deepseek 的 streamIdleTimeoutMs 默认 300000 毫秒，网关总 deadline 为 120 秒。

预算统计未命中输入、缓存写入和输出，加上缓存读取乘 0.1，再加 tokenMeter 的当前上下文估算。每轮最多六步。Java 网关独立检查并发、当日预算和单次预留。CS:<会话号>:<Java轮次>:<步骤> 对应一次逻辑调用。协议和七个工具的完整列表见 [客服规格](../build/ai-cs.md)。

## 评测顺序与兼容说明

`5c8fd91` 先冻结 200 题及种子清单，`224e6f5` 随后加入提示词 v1。提示词没有使用 frozen 上的运行结果。正式真调归协调人，结果以 RUNS.md 为准。

payment 合入后的 OrderSummary 已提供 dropTitle 和 skuName，卡片与工具直接使用它。payment 的 bench 只读订单窗口接口按发售返回 MySQL 实际 createdAt 和 expireAt，便于核对完整 1440 分钟。TestStateReset 负责 Redis 和测试队列，客服的 SQL 表重建沿用 test-drop-tables.sql。构建和本地桩的所有数字均为冒烟，不上简历。

## 合入 payment 后的验证

**冒烟，不上简历。** payment 基线 `79babd9` 的 Java 测试 373 项全部通过，前端基线 99 项通过。客服分支前端 114 项通过，另经 ESLint、TypeScript 和生产构建。迁移检查对当前新建库执行一次，对 `79babd9` 基线库连续执行两次，最终 schema 一致。

持久化契约两套共 32 项通过。Java 直接启动的两个写入进程在暂停、接管和恢复后只留下新写入方的连续序号。真实 dsh 的回环测试中，500 仅发一次请求，遥测接收端探活清零后至退出一直为零。一次父进程退出实测中，插件 13 毫秒察觉、39 毫秒内释放写租约、55 毫秒内退出。锁定版的可选 mcp-resources 会在配置 MCP 服务时注册三项通用资源工具，客服补丁显式关闭它。

dev 桩轮 `cs-dev-20261130T195235Z-6366` 使用固定信标和全新数据库，启动环境未预置模型、内部接口或实名凭据。60 题全部计分，220 次网关实发，重放 0、跳题 0、token 对账差异 0，valid=true。桩口径为事实 33/51、确认单 6/6、隔离 9/9，仅检验打分链路。提示词 SHA-256 为 `c38daf0f6151473691f45673bbf75b4f6bc8be89aa2d0895a09d6fe1981f0d2f`。

两次隔离重建的样本为 `cs-dev-20261130T194520Z-aa0e`、`cs-dev-20261130T195235Z-6366`。实际日期均晚于 2026-05-02，抽签前通过固定信标完成登记、冻结和发布。两次在模型请求数为零时，均从登记、抽签和 payment 读回 12 人名单及位次。苍蓝鲸原中签订单为 DRAW/PENDING_PAYMENT、6800 分。该桶候补第 3 位无订单。赤尾狐的同一名额经三次真实放弃后，其候补第 3 位取得 BACKFILL/PENDING_PAYMENT、7900 分。两次均逐单核对 MySQL 建单到到期相差 1440 分钟。两份 seed.json 的 SHA-256 相同，为 `c613259fc60727f9a042a09f6b2d2e2a42bd80916fae4c54d75710b892e2fc42`。较早一次仅用于复核种子，它的模型冒烟失败记录仍保留。

## ACP 实测配置和业务回执

启动时解析的组合配置包含 mysql-persistence、position、budget、audit。启动就绪、建立会话后的两份 loader 快照一致，以下 57 个 ID 均处于激活态。模型传输配置实测为 `streamIdleTimeoutMs=300000`。

```text
include, include:acp, include:acp-app-startup, include:agent, include:agent-default-model
include:agent-loop, include:agent-team, include:approval, include:audit, include:authorization
include:bash-sandbox, include:budget, include:command-goal, include:commands, include:config-editor
include:credentials, include:deepseek-llm-api-extensions, include:fs-sandbox, include:goal, include:jobs
include:llm, include:llm-deepseek, include:mysql-persistence, include:permission, include:plan-mode
include:position, include:repeat-tool-reminder, include:sandbox, include:sandbox-policy, include:session
include:session-checkpoint-policy, include:session-projection, include:session-stats, include:session-title, include:settings
include:shell-env, include:skill, include:spill-local, include:spill-policy, include:storage
include:storage-domain, include:storage-json, include:subagent, include:subagent-fork-in-process, include:subagent-spawn-in-process
include:subprocess, include:system-prompt, include:timeout-policy, include:timer, include:token-meter
include:tool-executor-native, include:tool-result-pruner, include:tools, include:typert, include:typert-loader
include:user-questions, include:working-directory
```

首个业务模型请求携带以下七个工具。令牌随会话重新挂载而轮换，扫描会话头、事件和日志，原值命中 0。

```text
mcp__fairdrop__get_drop_rules
mcp__fairdrop__get_my_draw
mcp__fairdrop__get_my_orders
mcp__fairdrop__get_my_registration
mcp__fairdrop__list_drops
mcp__fairdrop__list_my_registrations
mcp__fairdrop__request_forfeit
```

在第 2 轮结束后强杀槽位，恢复到了另一 PID。插件三轮上报 1、2、3。第 3 轮恢复时 Java 已完成 2 轮，按规格的差值为 1，和插件的 3 不同，因此该挂载记录一次告警。账单从 Java 的轮次取值，六个步骤依次为 1:1、1:2、2:1、2:2、3:1、3:2，重放数 0。

提交 `e26c417` 的真实 dsh 验证中，裸 ACP 对 500 的请求数为 1，收到正常 close 回执后写租约已过期。父进程终止后，检测、释放、Node 退出分别为 13、45、60 毫秒。业务入口闲置关闭后重新取得写权用时 92 毫秒。暂停槽位触发 CANCELLED/TURN_TIMEOUT，原会话在新槽位恢复并成功回答。另一次在工具执行期间强杀槽位，原轮为 AGENT_CRASHED，恢复轮为 OK，严格桩按角色、连接位置、唯一 ID 和已提交的消息标记核对完整配对。独立上游 400 和 422 两例均完成 CLOSED/TOO_LONG，下一条均为 409，未增加模型调用。Playwright 经实际 HTTP 和 SSE 收到 79 元待确认单，取消后转人工，管理员结案，粉丝刷新读到已处理。

## 前端账号切换交接

已合入 #51 的 `d1dbf781`。退出、凭据过期及重新登录时，清除当前用户、本人登记、资格、管理端和 `cs` 查询缓存。正在读取的客服详情可以取消，旧账号的 401 不能使新账号退出，已经排队的消息重试不会改用新账号的凭据，旧 SSE 数据也不会显示给新账号。

#54 由支付前端维护。两单中后合入的一方需在 `clearPrivateQueries` 保留 `cs`、`payment` 和原有私人键，按账号区分当前用户查询，保留过期原因及迟到响应隔离，并跑两边的换账号回归。此次整合截至已合入的 #51。

## 网关逐步对账

在 `56daf92` 运行 `make cs-e2e`，本地结果为 `bench/results/local-cs-budget-52f974c373b8/budget-steps.json`。锁定版 dsh 的新会话没有已计价历史时，pre-step 首次估算可为 0。将会话上限设为 1 后得到以下回执。两次拒绝时，粉丝均看到「这段对话太长了，请开一个新对话」。

| Java 轮次、步骤 | 网关及实际派发 | 新增费用 |
|---|---|---|
| 1、1 | `CS:CSujhlz3eimj26dfrj:1:1` 唯一账单，OK、attempts=1、estimated=0。实发 1 次，四桶依次为未缓存输入 7、缓存读 11、缓存写 null、输出 5 | 网关账上 55 微元 |
| 1、2 | 插件记 BLOCK/SESSION_TOKENS，四桶均为 null，零派发，无此步骤账单 | 0 |
| 2、1 | 新提问再次在派发前被拒，实发和工具调用均为 0，账单集合与上一轮完全相同 | 0 |

步数上限 2 的另一会话中，1、2 两步各实发一次，各记 55 微元。第 3 步被 STEP_LIMIT 拦截，无新增账单，原始记录在 `bench/results/local-cs-e2e-4b21156d925f/budget-steps.json`。

## 最终构建回执

在已合入 #51 的 `56daf92` 上，于 2026-12-01 的同一个 Compose 窗口分别运行以下命令，三个命令的退出码均为 0。此处均为冒烟，不上简历。

| 命令 | 回执 |
|---|---|
| `make test` | Java 411 项，失败、错误、跳过均为 0，Maven 用时 6 分 48 秒。同槽位强杀的超时轮仅计错一次，同伴轮记 AGENT_CRASHED 并在真实新会话成功后作为第二次尝试计分 |
| `make cs-e2e` | 包含 `make cs-agent-test` 的 Node 9 项、两套持久化契约 32 项，全过。真实 dsh 业务用例通过，Maven 用时 2 分 28 秒。两种预算逐步结算如上，插件轮次 1/2/3，原始凭据命中 0，闲置解除后重新取得写权为 70 毫秒。父进程检测、释放租约、Node 退出分别为 23、45、63 毫秒。Playwright 通过 |
| `make web-test web-build` | ESLint、TypeScript、23 个文件 149 项 Vitest 和生产构建全部通过。Vite 报入口包压缩前 501.51 kB 的体积提示 |
