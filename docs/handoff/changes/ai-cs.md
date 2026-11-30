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

预算统计未命中输入、缓存写入和输出，加上缓存读取乘 0.1，再加 tokenMeter 的当前上下文估算。每轮最多六步。Java 网关独立检查并发、当日预算和单次预留。CS:<会话号>:<Java轮次>:<步骤> 对应一次逻辑调用。协议和 七个工具 的完整列表见 [客服规格](../build/ai-cs.md)。

## 评测顺序与兼容说明

`5c8fd91` 先冻结 200 题及种子清单，`224e6f5` 随后加入提示词 v1。提示词没有使用 frozen 上的运行结果。正式真调归协调人，结果以 RUNS.md 为准。

payment 合入后的 OrderSummary 已提供 dropTitle 和 skuName，卡片与工具直接使用它。payment 的 bench 只读订单窗口接口按发售返回 MySQL 实际 createdAt 和 expireAt，便于核对完整 1440 分钟。TestStateReset 负责 Redis 和测试队列，客服的 SQL 表重建沿用 test-drop-tables.sql。构建和本地桩的所有数字均为冒烟，不上简历。
