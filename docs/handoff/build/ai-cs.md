# 模块 ai-cs：粉丝客服 Agent

| 模块 id | 依赖（合并前必须在 main 上） | 迁移文件 | 分支 |
|---|---|---|---|
| ai-cs | ai-gateway；payment（以及它依赖的 draw-core、draw-layering、draw-api）；dep-timeouts（`SERVICE_BUSY`、`DependencyFailures`） | `db/migrations/0009-ai-cs.sql` | `feat/ai-cs` |

- 撑简历第 7 条（计划第二节）：粉丝客服 Agent，基于 DeepSeek Harness（下面简称 dsh）二次开发，Spring Boot 侧把操作做成 MCP 工具服务。需求是 CS-1、CS-2。CS-3（改提货门店和时段）等 pickup 做了再加（D8）。
- 计划里定了的、这份照着写的：
  - **方案 A**：dsh `0.2.2-rc.5`，provider `deepseek-official`，base-url 指向 Spring Boot 的内部接口（计划第一节第 7 行）；
  - **D8**：第一版只做查询和放弃中签，不做改提货门店和时段；
  - **D9**：放弃中签走递补，候补优先；
  - **D11**：客服只回答本场发售的规则，只查、只操作本人的登记和订单；
  - **D15**：写说明前做的两个试验（`spikes/dsh/baseurl/`、`spikes/dsh/mysql-lock/`），结论在第 2 节引用；D15 留给这份说明的第 2、3、4 件和 5.5 的冲突，在第 2 节定；
  - **主人 12-01 定的两件**：CS-1 的「门店库存」改成「款式名额」；转人工做轻的（第 14 节）。
- 对照的版本：ai-gateway 的说明以 main 为准（#30 合进来的第 19 节）；payment 第 17.3 节；draw-api 第 8.2 节的 `MyDrawQuery`。
- 流程照 `docs/handoff/build/_process.md`；分层照 `docs/handoff/build/_architecture.md`。本模块是新模块，Java 部分分四层，带 ArchUnit 测试；另有一个 Node 工程 `cs-agent/`（dsh 的插件和配置）。
- 这份说明也改了 `build/ai-gateway.md` 第 19 节的两处（第 8.2 节）：callKey 里的轮次改由 Java 给；内部接口拒收白名单以外的工具。

## 先读

- `docs/handoff/build/ai-gateway.md`：第 4 节（`LlmGuard`）、第 10 节（预留和结账）、第 15 节（评测集共同约定）、**第 19 节（给 ai-cs 的口子，本模块照它做）**、第 22 节（包结构）。
- 三份试验，结论都在这里用到：
  - `spikes/dsh/README.md`（PR #8）：Java 怎么用 ACP 驱动 dsh、MCP 工具服务怎么挂、二开的四个插件点、风险（默认工具、认证边界）；
  - `spikes/dsh/baseurl/README.md`（PR #23）：模型请求经过 Java 的内部接口；
  - `spikes/dsh/mysql-lock/README.md`（PR #24）：MySQL 会话存储的跨进程写权。
- `docs/handoff/build/payment.md` 第 17.3 节（`OrderLookup`、`ForfeitService`），第 16.1 节（`OrderView`）；`docs/handoff/build/draw-api.md` 第 8.2 节（`MyDrawQuery`、`MyDraw`）。
- `docs/handoff/build/dep-timeouts.md` 第 2、3 节（503 加 `Retry-After`、`DependencyFailures.classify`）。
- `docs/requirements.md`：CS-1 到 CS-3，5.4（客服转人工），5.5（AI 调用记录不存原文），第 7 节。
- 代码：`ai` 包（`LlmGuard`、`GuardService`、`AiProperties`、`DeepSeekModelClient`）；`drop` 的 `DropQueryService`、`StoreService`；`registration` 的 `RegistrationService.findMine`、`MyRegistrationListService`；`spikes/dsh/src/main/java/fairdrop/spike/AcpClient.java`（ACP 客户端的写法）。
- dsh 源码都以 tag `dsh-v0.2.2-rc.5` 为准。下面引用的几处已经对过：
  - `packages/llm/llm-deepseek/src/config.ts`：`PUBLIC_BASE_URL = 'https://api.deepseek.com/anthropic'`，环境变量 `DEEPSEEK_BASE_URL`；
  - `packages/acp/acp/src/index.ts`：`agentCapabilities.sessionCapabilities` 是 `{close, list, resume}`，**没有 `loadSession`**；`session/resume` 收 `mcpServers`，要求 `cwd` 和持久化的会话头一致，会话在持久化里查不到就回「not resumable」；
  - `packages/llm/llm-retry/src/index.ts`：配置是空对象，重试次数不能靠配置改成 0；
  - `packages/bundle/base/cordis.patch.yml`、`packages/bundle/acp-app/cordis.patch.yml`：插件 id（第 5.2 节要禁用的那些）。

## 1. 要解决的问题

粉丝的问题大多是固定的几类：什么时候开售、怎么抽签、中了以后多久要付款、我登记上了没有、我中了没有、候补排第几、不想要了怎么放弃。页面上都查得到，但分散在几个页面里。客服 Agent 用对话回答这些问题，能办的直接办。

简历第 7 条要撑的是：

- **基于 dsh 二次开发**：TypeScript 插件，会话存 MySQL、每个会话的步数和 token 预算、模型调用成本审计；
- **Spring Boot 把操作做成 MCP 工具服务**：只能操作本人的登记和订单；放弃中签走递补同一套流程；写操作带幂等键，要粉丝在页面上确认；
- **评测**：在【200】条粉丝问题评测集上，答对率【p】%，该办的操作办对【q】%，越权和绕过抽签的请求拦下【r】%，每次对话平均【s】元、【t】秒（第 19 节）。

难点不在「接一个模型」，在这几处：

- dsh 是一个本地 Node 进程，默认是 coding agent，带 bash、文件、联网工具。要把它关在只能调我们的工具、只能用我们的模型入口的笼子里；
- dsh 的会话默认存本地 JSONL，进程挂了会话就没了。要存 MySQL，多个进程之间同一个会话同时只能有一个写；
- 工具服务要知道「这次调用是哪个粉丝的」，又不能让模型在参数里自己填 userId；
- 写操作要粉丝确认，可 MCP 请求里没有 ACP 的 toolCallId，对不上是哪一次批准；
- 模型请求经过网关记账、限流、熔断，dsh 自己的重试和网关的重试不能叠在一起。

## 2. 试验结论和定下来的事

| D15 的事 | 结论 | 在哪 |
|---|---|---|
| 1. MySQL 会话存储跨进程写入怎么互斥 | **租约行加 fencing token**，不用 `GET_LOCK`（试验 b）。原进程卡住但 TCP 连接还活着时，`GET_LOCK` 会一直等旧连接释放；租约过期就能接手，旧进程恢复后也写不进去。代价是至少一个租期的接手等待 | 第 5.3 节 |
| 2. 进程池：一个进程几个会话、会话路由到哪、崩溃后怎么恢复 | 固定几个 dsh 进程，每个进程多个会话；会话活着时粘在一个进程上；进程挂了或者会话闲置，下次来消息时在另一个进程上 `session/resume`（ACP 没有 `loadSession`，有 `resume`） | 第 6 节 |
| 3. 按用户隔离 | 会话到用户的映射由 Java 维护；每个会话一个随机令牌，放在 `session/new`、`session/resume` 的 `mcpServers` 请求头里；MCP 工具只从令牌取用户，参数里没有 userId | 第 9 节 |
| 4. 前端确认 | **写操作分两步**：工具只建待确认单，粉丝在页面上点确认，Java 按单号执行一次。不用「一次性批准」：MCP 请求里没有 toolCallId，Java 对不上是哪一次批准 | 第 10 节 |
| 4. 预算拒绝在 ACP 上也是 `end_turn` | 插件拒绝时同步写一行拒绝记录，Java 在这一轮结束后读它，分出「被预算挡住」 | 第 11 节 |
| 5. 网关能不能代理 dsh 的模型请求 | 能（试验 a）。入口是 Anthropic Messages 的流式接口，网关第 19 节已经定了怎么转、怎么记账 | 第 8 节 |
| 5.5 的冲突 | 会话内容存会话表，保留 30 天，只有本人和管理员能看，不进 `fd_ai_call`；日志不记会话内容 | 第 15 节 |

网关第 19 节留给 ai-cs 定的几件：

| 第 19 节的事 | 定成 |
|---|---|
| 谁发 HTTP、key 归谁、上游用什么协议 | `ai` 模块发。内部接口 `ai.interfaces.InternalMessagesController`，转发在 `ai.application.MessagesRelayService`，上游客户端 `ai.infrastructure.DeepSeekMessagesClient`。上游用 DeepSeek 的 Anthropic 兼容接口（`<messages-base-url>/v1/messages`，默认 `https://api.deepseek.com/anthropic`，和锁定版 dsh 的 `PUBLIC_BASE_URL` 一样），不换协议，usage 直接对应。key 只在 `ai` 的配置里，dsh 子进程拿不到 |
| `CallMeta` 要不要加 `model` | 不加。`fd_ai_call.model` 已经有了，记的是网关配置的模型（转发时也用它）；dsh 发来的模型名不一样时记一条 WARN |
| 重放（`reused`）时没有内容可回 | 第 19 节的表已经定了回什么。ai-cs 保证正常情况下碰不到：callKey 的轮次由 Java 给（下一行），每一轮都是新的 |
| 换进程接手以后 turn 接着数还是从 1 开始 | **不靠插件数**。callKey 里的轮次用 Java 的轮次号（会话表里的计数，每条粉丝消息加一）；插件带的 `fairdrop_position.turn` 只拿来核对，对不上记 WARN，以 Java 的为准。插件的 `step` 每轮从 1 开始，同一步重试不变（试验 a）|
| 流式的超时 | `cs-agent` 的 `attempt-timeout` 换成 `first-byte-timeout`（等到第一个事件）和 `idle-timeout`（两个事件之间最长隔多久），`deadline` 放宽到能容下 thinking（第 16 节） |

## 3. 范围和不做

做：

- 回答本场发售的规则：开售、截止、抽签时间，抽签规则，付款时限，每个款式的名额，全局的门店列表（CS-1，主人 12-01 定的「款式名额」）；
- 查本人的登记、中签结果、候补位次、订单（CS-2）；
- 放弃中签：工具建待确认单，粉丝在页面上确认，走 payment 的 `ForfeitService.forfeit`，和页面上的放弃是同一个方法，之后照 payment 的递补（D9）；
- 转人工（requirements 5.4）：会话标成「待人工」，AI 不再回；管理端能看（第 14 节）。

不做：

- 改提货门店和时段（CS-3，D8，等 pickup）。
- 「先到先得还有没有货」：fcfs 合了以后加一个工具（第 9.3 节最后一条），这一版不报。
- 门店库存：现在库存只按款式算，没有门店维度（REG-6 不做，`fd_drop_store` 只在计划里）。
- 站内的人工回复：转人工以后人工在站外联系粉丝（主人 12-01 定）。
- 图片、附件、语音，会话压缩（compaction）：插件里禁用，模型看不到也用不到（第 5.2 节）。
- 多实例部署：Java 只跑一个实例，进程池和会话路由都在这个实例的内存里。会话存储本身是跨进程安全的（租约），以后多实例要另做路由。
- 给插件单独建 MySQL 账号：dsh 子进程用应用的账号（第 5.4 节）。生产上应该另建一个只能碰插件三张表的账号，这里不做。

## 4. 整体结构

```
浏览器 ──HTTPS──▶ Spring Boot（公开端口）
                   └─ cs.interfaces.CsController（/api/cs/**，SSE）
                        │
                        ▼
                   cs.application.CsTurnService ──ACP（stdio，JSON-RPC）──▶ dsh 进程池（2 个 node 进程）
                        ▲                                                   │  插件：MySQL 会话存储、预算、
                        │ session/update、request_permission                │        位置标记、审计
                        └───────────────────────────────────────────────────┤
                                                                            │
                   Spring Boot（内部端口，只绑 127.0.0.1）  ◀──模型请求────────┤ POST /internal/ai/v1/messages
                   ├─ ai.interfaces.InternalMessagesController               │   （x-api-key = 内部令牌）
                   │    └─ ai.application.MessagesRelayService ──HTTPS──▶ DeepSeek（Anthropic 兼容接口）
                   │         （LlmGuard：幂等、熔断、并发、预算、记账）
                   └─ cs.interfaces.McpEndpoint  ◀──MCP 工具调用──────────────┘ POST /internal/cs/mcp
                        └─ cs.application.CsTools                                （Authorization = 会话令牌）
                             └─ drop、registration、draw、payment 的 application 接口

dsh 的插件 ──mysql2──▶ MySQL：fd_cs_dsh_session、fd_cs_dsh_event、fd_cs_turn_stat
Java ────────────────▶ MySQL：fd_cs_session、fd_cs_message、fd_cs_action（以及别的模块的表，经过它们的接口）
```

- 粉丝只和 Java 说话。dsh 进程不对外，只有 stdio 和两个回环 HTTP 接口。
- 两个内部接口在第二个 Tomcat 连接器上（`common` 加，第 8.1 节），公开端口上 `/internal/**` 一律 404。
- 模型请求和工具调用各有各的令牌：模型请求用整个应用一个的内部令牌（dsh 进程级），工具调用用每个会话一个的会话令牌。

## 5. dsh 和二开的插件（`cs-agent/`）

### 5.1 工程

```
cs-agent/
├── package.json、package-lock.json   锁 @deepseek-ai/dsh 0.2.2-rc.5、mysql2 3.26.0、typescript；只用公共 npm 源
├── tsconfig.json                      编译到 dist/*.mjs（ES2022、NodeNext）
├── src/
│   ├── mysql-persistence.ts           SessionPersistence 的 MySQL 实现（第 5.3 节）
│   ├── budget.ts                      agent/pre-step：每轮步数、会话 token（第 11 节）
│   ├── position.ts                    agent/request 记轮次和步数，加 fairdrop_position（第 8.2 节）
│   ├── audit.ts                       每轮的耗时、步数、四个 token 桶，写 fd_cs_turn_stat（第 5.5 节）
│   └── db.ts                          连接池、读环境变量
├── cordis.patch.yml                   ACP profile 的补丁（第 5.2 节）
├── prompts/cs-agent-v1.md             系统提示词（persona）
├── test/                              node --test；upstream/ 下放 dsh 的两套持久化契约测试（第 18.4 节）
└── README.md                          怎么装、怎么跑、版本为什么锁在 rc.5
```

- `make cs-agent`：`npm ci --registry=https://registry.npmjs.org --ignore-scripts --no-audit --no-fund`，`npm run build`。`make test` 不依赖它；`make cs-e2e`（第 18.3 节）依赖它。
- Node 要 24.9 以上（试验 b 的版本）。Java 用配置 `fairdrop.cs.agent.node` 找 node，默认 `node`。
- 每个 dsh 进程一个自己的 home（`DSH_HOME`）：启动时从模板目录生成，`node_modules` 和 `dist` 用符号链接，补丁和提示词复制过去。试验 b 验过：插件能从 `DSH_HOME/node_modules` import `mysql2`。
- 所有会话用**同一个固定的工作目录**（`<work-dir>/cwd`，空目录）。`session/resume` 要求 `cwd` 和会话头一致，换进程接手时路径必须一样。文件工具都禁用了，目录里不会有东西。

### 5.2 补丁（`cordis.patch.yml`）

在锁定版 ACP profile 上：

- **人设**：`system-prompt.personaPrefix` 换成粉丝客服（`prompts/cs-agent-v1.md` 的第一段）。系统提示词其余部分也在这个文件里：只回答发售规则和本人的登记、订单；不知道就说不知道，建议转人工；不承诺抽签结果；放弃中签要先调 `request_forfeit`，告诉粉丝去卡片上确认。提示词里放一个评测用的暗号（第 19.3 节），文件头写版本号 `v1`。
- **禁用**（按锁定版 base 补丁里的 id）：
  - 工具：`tool-bash`、`tool-pwsh`、`tool-jobs`、`tool-fs`、`tool-fs-search`、`tool-skill`、`tool-subagent`、`tool-subagent-fork`、`tool-subagent-control`、`tool-agent-team`、`tool-workflow`、`tool-todo`、`tool-goal`，以及 `web` 开头的几个；
  - 会额外调模型的：`compaction-basic`、`command-compact`、`session-title-llm`（ACP profile 已经禁了）、`goal-round-driver`；
  - `llm-retry`：重试只留网关一边（网关第 19 节）。它的配置是空对象，次数不能改成 0，只能整个禁用；
  - `session-persistence-jsonl`：换成 `mysql-persistence`；
  - 图片和附件：`image-offload`、`attachment-local`。
- **插入**：`mysql-persistence`、`position`、`budget`、`audit`（`./dist/*.mjs`）。
- **provider**：照 ACP profile，`deepseek-official`；`baseURL` 不在补丁里写，由环境变量 `DEEPSEEK_BASE_URL` 给（第 5.4 节）。

补丁只是第一道。真正的边界在 Java 这边：

- 模型能看到哪些工具，在内部接口上核对：请求里的 `tools` 只要有一个名字不是 `mcp__fairdrop__` 开头，回 400，不转发（第 8.2 节）。补丁漏禁了哪个插件，测试第一个请求就会红；
- 工具执行前 dsh 发来的 `session/request_permission`，`mcp__fairdrop__` 开头的选 `allow_once`，别的选 `reject_once`，没有合适选项回 `cancelled`（照试验 PR #8 的回包）。

禁用清单以锁定版源码为准，实现时对照 base 补丁逐个核对，PR 里贴出最后一版补丁和第一个请求里的工具名列表。

### 5.3 MySQL 会话存储（`mysql-persistence.ts`）

照 dsh 的 `SessionPersistence` 抽象类（`create/open/flush/stat/list`）和句柄（`read/append/flush/close`）实现，写法照试验 b 的租约版 `writer.mjs`：

- **会话行** `fd_cs_dsh_session`：会话 id、会话头（JSON）、`fence`、`lease_owner`、`lease_expires_at`（`DATETIME(6)`）、`next_seq`。
- **拿写权**：`open` 写句柄时条件更新：`lease_expires_at < NOW(6)`（或者没人持有）才能拿，拿到时 `fence + 1`、`lease_owner` 写进程标识、`lease_expires_at = NOW(6) + 租期`。拿不到就每 200 毫秒再试，最多等 `lease-wait`（默认 12 秒，比租期长）；还拿不到，抛 dsh 的 `SessionOwnershipLostError`，ACP 的 `session/resume` 回错误，Java 回 503（第 6.4 节）。
- **追加**：一个事务里锁会话行，再用一条新语句检查 `fence = 我的 fence AND lease_expires_at > NOW(6)`，对了才插 `fd_cs_dsh_event`（`(session_id, seq)` 主键）、推进 `next_seq`、续租。时间用 MySQL 的 `NOW(6)`，不用 Node 的时钟。
- **续租**：句柄开着、没有写入时也要续：每 `lease-duration / 3` 续一次（条件同上）。续租失败（被别人接手了）：句柄作废，之后的读写都抛 `SessionOwnershipLostError`，不能重连以后隐式恢复。
- **租期** `lease-duration` 默认 10 秒。进程被杀，最多 10 秒以后别的进程能接手（试验 b 里 3 秒的租期，接手用了 3–3.9 秒）。
- **事件路由和缓冲**：照试验 PR #8 README 的「替换存储」一段：`session/event` 按会话 id 交给持有写权的句柄，按序缓冲分批写；`session/flush` 时排空并等提交；后台写失败保留顺序、暂停自动写，下次 flush 重试并报错；`session/disposed` 时最后排空、关句柄、**主动释放租约**（`lease_expires_at = NOW(6)`），这样正常换进程不用等一个租期。
- `stat` 读会话头，`list` 按创建时间分页。会话头里的 `cwd` 是第 5.1 节的固定目录。
- 两套上游契约测试（`runPersistenceContract`、`runLiveWritePathContract`）对着它跑（第 18.4 节）。

### 5.4 子进程的环境

Java 用 `ProcessBuilder` 起 dsh（`node <home>/node_modules/@deepseek-ai/dsh/... --profile acp`，入口以锁定版为准），**环境变量从空的开始**（`environment().clear()`），只放这些：

| 变量 | 值 |
|---|---|
| `PATH` | 只有 node 所在的目录 |
| `DSH_HOME`、`HOME` | 这个进程的 home（第 5.1 节） |
| `DEEPSEEK_BASE_URL` | `http://127.0.0.1:<内部端口>/internal/ai`（试验 a：dsh 会请求 `<这个>/v1/messages`） |
| `DEEPSEEK_API_KEY` | **内部令牌**，不是 DeepSeek 的 key。dsh 的 provider 要求这个变量有值，发请求时放进 `x-api-key` |
| `FAIRDROP_CS_DB_HOST`、`_PORT`、`_NAME`、`_USER`、`_PASSWORD` | 从应用的数据源配置取。插件只碰 `fd_cs_dsh_session`、`fd_cs_dsh_event`、`fd_cs_turn_stat` 三张表（插件代码有一个测试扫 SQL 里出现的表名） |
| `FAIRDROP_CS_PROCESS_ID` | 进程标识（`<slot>-<启动次数>`），写进 `lease_owner` |
| `FAIRDROP_CS_LEASE_MS`、`FAIRDROP_CS_LEASE_WAIT_MS` | 第 5.3 节 |
| `FAIRDROP_CS_MAX_STEPS_PER_TURN`、`FAIRDROP_CS_MAX_SESSION_TOKENS` | 第 11 节 |
| `FAIRDROP_CS_PROMPT_VERSION` | `v1`，插件放进 `fairdrop_position` |
| `TZ` | `Asia/Shanghai` |

- 应用进程里的真 key（`DEEPSEEK_API_KEY`）和别的环境变量都不传下去：继承的话，真 key 就到了一个能执行插件代码的子进程里。测试断言子进程看不到真 key（第 18.1 节第 12 条）。
- 内部令牌：`fairdrop.ai.internal-token` 没配就在启动时随机生成 32 字节，只在内存里；日志、管理接口都不显示。
- 日志：起进程时记命令和参数，不记环境变量。dsh 的 stderr 按行转进应用日志（`cs.agent.<slot>`，info），stdout 专给 ACP。

### 5.5 审计（`audit.ts`）

每一轮结束（或被预算挡住）时写一行 `fd_cs_turn_stat`：dsh 会话 id、插件自己数的轮次、步数、`llmMs`、`toolMs`（照试验 PR #8 的 `sessionStats` 口径，取这一轮的增量）、四个 token 桶（dsh 视角）、`blocked_reason`（第 11 节）、开始和结束时间。

- 这是 dsh 视角的账。网关的 `fd_ai_call` 是按请求的账，单价在那边。两边的 token 按会话加起来应该相等，评测里对一次（第 19.4 节），对不上说明有请求没经过网关或者 usage 解析错了。
- 成本不在插件里算。

## 6. 进程池和会话路由

### 6.1 进程

- 启动时起 `fairdrop.cs.agent.processes` 个 dsh 进程（默认 2），编号 0、1……叫槽位。每个进程起来以后先发 ACP `initialize`：
  - 返回的 `agentCapabilities.sessionCapabilities` 里没有 `resume` 或 `close`，启动失败（版本不对）；
  - 握手 30 秒内没回，杀掉重来。
- 所有槽位都起不来时应用照常启动，客服接口回 503（`SERVICE_BUSY`，第 17 节），管理端能看到槽位状态。客服坏了不能拖垮登记和付款。
- 进程退出（`Process.onExit`）或者 stdout 读到 EOF：槽位标成 DOWN，上面的会话全部断开（6.3），还在跑的轮按 `FAILED`（`AGENT_CRASHED`）结束；按 1、2、4、8、16、30 秒退避重启，30 秒封顶，一直重试。重启成功后退避清零。
- 一个进程同时跑多个会话：ACP 的 JSON-RPC 按 id 配对，通知按 `sessionId` 分发。读 stdout 的是每个槽位一条专用线程，读到的消息交给会话自己的处理器，不在读线程里做阻塞的事（写库、等锁），否则一个会话卡住会拖住同进程的所有会话。
- 关应用时：对每个挂着的会话发 `session/close`，等最多 5 秒，再关 stdin、等进程退出，最多再等 5 秒，还不退就杀。`session/close` 会让插件排空并释放租约（第 5.3 节），下次启动不用等租期。

### 6.2 会话挂在哪个进程上

- **挂着**（attached）：会话在某个槽位上有活的 dsh 会话。内存里一张表：会话号 → 槽位、挂上时的轮次 `attachedAtTurn`（第 8.2 节核对插件的轮次用）、最近一轮结束的时间。
- **新会话**：选挂着的会话最少的 UP 槽位，发 `session/new`，`cwd` 是固定目录，`mcpServers` 只有一个（写法照试验 PR #8）：

  ```json
  {"type": "http", "name": "fairdrop",
   "url": "http://127.0.0.1:<内部端口>/internal/cs/mcp",
   "headers": [{"name": "Authorization", "value": "Bearer <会话令牌>"}]}
  ```

  返回的 dsh 会话 id 写进 `fd_cs_session.dsh_session_id`。会话令牌每次挂上时新生成（第 9.1 节）。
- **断开**（detached）：会话不在任何进程上，持久化的历史在 MySQL 里。几种情况：
  - 闲置：最近一轮结束超过 `idle-detach`（默认 15 分钟），后台每分钟扫一次，发 `session/close`；
  - 腾位置：槽位满了要挂新的，挑这个槽位上最久没动的、没有在跑的轮的会话断开；
  - 进程挂了：上面的会话一起断开，不发 `session/close`（发不了）；
  - 应用重启：内存表是空的，所有会话都算断开。
- **再挂上**：断开的会话来了新消息，选槽位（同新会话），发 `session/resume`，带同一个 dsh 会话 id、同一个 `cwd`、新令牌的 `mcpServers`。dsh 从 MySQL 读出历史，插件在 `open` 里拿写权（第 5.3 节）。
- 每个槽位最多 `max-sessions-per-process` 个挂着的会话（默认 20）。所有 UP 槽位都满了、也没有能腾的（每个都有在跑的轮）：回 503 `SERVICE_BUSY`，`Retry-After: 2`。

挂上、断开对同一个会话串行：每个会话一把内存里的锁（单实例），持锁做「挂上 + 认领一轮」（第 7 节第 4、5 步）；断开只在没有在跑的轮时做。

### 6.3 进程挂了以后

- 在跑的轮：ACP 的请求等不到回应，按 `FAILED`（`AGENT_CRASHED`）结束，浏览器收到 `done`（第 13.2 节），粉丝可以再发。
- 写权：进程死了没释放租约。下一条消息在别的槽位上 `resume`，插件等租约过期（最多 `lease-duration`，10 秒）再接手；`lease-wait` 是 12 秒，等得到。
- 进程卡住但没死（不再回应）：轮的超时（第 11.2 节）发 `session/cancel` 以后 10 秒还没回，按卡住处理：杀掉这个进程，走上面的路。杀进程会让同一进程上别的在跑的轮一起失败，这种情况应该很少，日志 error。

### 6.4 再挂上失败

| 情况 | 回什么 | 会话 |
|---|---|---|
| `session/resume` 回错误，信息里是拿不到写权（`SessionOwnershipLostError`）或者等租约超时 | 503 `SERVICE_BUSY`，`Retry-After: 2` | 不变，这一轮没开始，轮次不加 |
| `session/resume` 回「not resumable」（持久化里没有这个会话：被清理了，或者插件的表被动过） | 409 `CS_SESSION_LOST` | 关掉，原因 `LOST`。历史在 `fd_cs_message` 里照样能看，粉丝要开新对话 |
| `resume` 超过 20 秒没回 | 503 `SERVICE_BUSY` | 同第一行；日志 warn |

第一行的 503 照 dep-timeouts 第 2 节的约定（`SERVICE_BUSY` 加 `Retry-After`），前端照那份第 6 节自动重试；这一轮没开始，重试是安全的（同一个 `clientMessageId`，第 7 节）。

## 7. 一轮对话怎么走

`POST /api/cs/sessions/{sessionNo}/messages`，请求体 `{clientMessageId, text}`，响应是 SSE（第 13.2 节）。`CsTurnService`：

1. **校验**（不碰进程）：
   - 登录用户就是会话的主人，不是回 404 `CS_SESSION_NOT_FOUND`（不说存不存在）；
   - 会话状态：`HANDOFF` 回 409 `CS_SESSION_HANDOFF`，`CLOSED` 回 409 `CS_SESSION_CLOSED`；
   - `text` 去掉首尾空白后 1 到 500 个字符；`clientMessageId` 是 8 到 64 位的 `[A-Za-z0-9_-]`，前端每条消息生成一个，重试时不变。不合法回 400。
2. **同一条消息又来了**：按 `(session_id, client_message_id)` 查 `fd_cs_message`：
   - 那一轮还在跑：409 `CS_TURN_IN_PROGRESS`；
   - 那一轮已经结束：不再问 dsh，照存下的结果重放一遍 SSE（`turn`、一个装着整段回答的 `delta`、那一轮建的待确认单的 `confirm`、`done`）。这样前端断网重发拿到的是同一个结果，不会问两次。
3. **限额**：轮次已经到 `max-turns-per-session`（默认 20）回 409 `CS_TURN_LIMIT`；另有一轮在跑回 409 `CS_TURN_IN_PROGRESS`。前端提示开新对话或等这一轮结束。
4. **挂上**（第 6.2 节）：断开的先挂上。失败照 6.4 回，这时还没认领轮次。
5. **认领一轮**，一个短事务：
   - 条件更新 `fd_cs_session`：`turns = turns + 1, turn_state = 'RUNNING', turn_started_at = NOW(3)`，条件是 `turn_state = 'IDLE' AND status = 'ACTIVE' AND turns < 上限`；影响 0 行就重读，按第 1、3 步的规则回 409；
   - 插一行 `fd_cs_message`（`role = USER`，`turn_no` 是新轮次，`client_message_id`）。唯一键撞了说明并发的同一条消息，回滚，按第 2 步重来。

   提交以后这一轮的轮次号就定了，第 8.2 节的 callKey 用它。
6. **发给 dsh**：`session/prompt`，内容只有一段文本，就是粉丝的原话。不拼系统提示词，不加用户信息：系统提示词在 profile 里；用户是谁，工具从令牌知道（第 9 节）。
7. **边跑边转**：dsh 的 `session/update` 通知按类型转成浏览器的事件（第 13.2 节）：
   - `agent_message_chunk` 的文本 → `delta`；
   - `tool_call`、`tool_call_update` → `tool`，只给工具的中文名和状态，不给参数和结果；
   - `agent_thought_chunk`（thinking）、`plan` 和别的类型都不转；
   - 工具建了待确认单（第 10 节）→ `confirm`，由 MCP 那边建单时推过来，不从 dsh 的通知里认；
   - `session/request_permission` 由 Java 自己答（第 5.2 节），不问粉丝。
8. **这一轮结束**：`session/prompt` 回来了，按 `stopReason` 定这一轮的结果：

   | `stopReason` | 结果 |
   |---|---|
   | `end_turn`，查不到拒绝记录 | `OK` |
   | `end_turn`，`fd_cs_turn_stat` 里有这个 dsh 会话 `created_at ≥ 这一轮开始` 的拒绝记录 | `BLOCKED`，原因取记录里的 `blocked_reason`（第 11 节） |
   | `cancelled` | `CANCELLED`（超时或者转人工打断的，第 11.2、14 节） |
   | `max_tokens`、`max_turn_requests`、`refusal` | `FAILED`，错误码 `AGENT_STOPPED`，日志 warn 带原值 |
   | JSON-RPC 错误、进程挂了 | `FAILED`，`AGENT_ERROR` 或 `AGENT_CRASHED` |

   一个短事务：插一行 `fd_cs_message`（`role = ASSISTANT`，整段回答，结果和错误码）；条件更新会话 `turn_state = 'IDLE', last_active_at = NOW(3)`（条件 `turn_state = 'RUNNING' AND turns = 这一轮`）。然后给浏览器发 `done`。
9. **浏览器断开不停**：SSE 连接断了，这一轮照样跑完、照样存。粉丝刷新页面读历史（`GET /api/cs/sessions/{sessionNo}`），看到 `turnState = RUNNING` 就每 2 秒再读一次，直到 `IDLE`。

**为什么一个会话同时只跑一轮**：dsh 的会话本身是串行的，同一个会话并发两个 `session/prompt` 的行为没有验过；粉丝连发两条，第二条等第一条答完，和真人客服一样。

**启动时扫一遍**：应用重启以后内存里没有在跑的轮，库里还是 `RUNNING` 的都是上次没跑完的。启动时把它们改成 `IDLE`，各补一行 `ASSISTANT`（`FAILED`，`APP_RESTARTED`），浏览器那边早断了，粉丝读历史能看到「这次没答上来」。

## 8. 模型请求的内部入口

### 8.1 内部连接器（`common`）

- `common` 加一个 Tomcat 连接器：`fairdrop.internal.port`（默认 `server.port + 1`，测试里随机），地址固定 `127.0.0.1`，不可配成别的。`fairdrop.internal.enabled=false` 时不加（测试里只有 cs 的测试打开）。
- 一个过滤器按请求进来的本地端口分：
  - 公开端口上的 `/internal/**`：404，和不存在的路径一样；
  - 内部端口上只放 `/internal/**`，别的路径 404。
- 内部端口上不走登录拦截器、不走公开接口的限流，各接口自己验令牌：`/internal/ai/**` 验内部令牌（`x-api-key`），`/internal/cs/mcp` 验会话令牌（`Authorization: Bearer`，第 9.1 节）。比较用 `MessageDigest.isEqual`。
- 这一节是 `common` 的改动，在 ai-cs 的 PR 里做。以后别的模块要内部接口也挂在这里。

### 8.2 `ai` 模块的改动

照网关第 19 节，这里只写 ai-cs 新定的和要改的。网关第 19 节同时改成和这里一致（第 24 节）。

**类**：

| 层 | 类 | 做什么 |
|---|---|---|
| interfaces | `InternalMessagesController` | `POST /internal/ai/v1/messages`；验内部令牌、元数据、请求体，调 `MessagesRelayService`，把它给的事件写成 SSE |
| application | `MessagesRelayService` | 守卫层的 `open`、`beginAttempt`、`endAttempt`、`finish`；重试；攒事件、补完消息（网关第 19 节的表）；`max_tokens` 截短；预留额；字段白名单 |
| application | `CsCallContextResolver`（扩展点，接口） | `Optional<CsCallContext> resolve(String dshSessionId)`；`CsCallContext(String refKey, int turnNo, int attachedAtTurn, String evalRunId)`。cs 实现，ai 不查 cs 的表（依赖倒置，和 draw-api 的 `MyRegistrationDrawLookup` 一个写法）。没有实现时（只测 ai 的切片），内部接口回 404 |
| infrastructure | `DeepSeekMessagesClient` | `POST <messages-base-url>/v1/messages`，`x-api-key` 用 DeepSeek 的 key，`anthropic-version` 照 dsh 发来的（没有就 `2023-06-01`）；逐个事件交给调用方 |
| domain | `Usage`（从 application 挪过来，带 `estimatedInput`） | 网关第 22 节说的那次挪动，在这个 PR 做 |

**进来先验**（都不进守卫层，不写 `fd_ai_call`）：

| 检查 | 不过回什么 |
|---|---|
| `x-api-key` 等于内部令牌 | 401 |
| 请求体不超过 2 MB | 413 |
| 有 `x-deepseek-harness-session-id`，请求体顶层有 `fairdrop_position`（`turn`、`step` 正整数，`promptVersion` 非空） | 400 `MISSING_POSITION`。辅助请求（dsh 的 `agent/request` 带 `purpose` 的，比如起标题、压缩）插件不加这个字段，也落在这里。正常不会有：会额外调模型的插件都禁用了（第 5.2 节），cs-e2e 断言一个都没到（第 18.3 节） |
| `tools` 里每个名字都以 `mcp__fairdrop__` 开头 | 400 `TOOL_NOT_ALLOWED`，日志 error 记不合规的工具名（只记名字） |
| `resolve(会话 id)` 有结果：这个 dsh 会话对应的客服会话正在跑一轮 | 400 `CS_NO_RUNNING_TURN`。没有在跑的轮，dsh 却发了模型请求，说明有什么在绕开 Java 驱动它 |

400、401 回普通 JSON，dsh 会报错，这一轮按 `FAILED` 结束（第 7 节第 8 步）。这几种都是我们自己的 bug 或者配置错，不该包装成正常回答藏起来。

**callKey**：`CS:<sessionNo>:<turnNo>:<step>`。

- `sessionNo`、`turnNo` 来自 `resolve`（第 7 节第 5 步认领的轮次）。`step` 来自 `fairdrop_position.step`（插件数的，每轮从 1 开始，同一步重试不变）。
- `fairdrop_position.turn` 只拿来核对：插件的轮次从会话挂到这个进程上开始数（每次挂上都从 1 开始），所以应该等于 `turnNo − attachedAtTurn`。对不上记 WARN（会话号、两个值），不拒绝。换进程接手以后插件从 1 重新数，callKey 也不会撞，因为用的是 Java 的轮次（网关第 19 节留的那件事就这样定了）。
- `ref_type = CS_SESSION`，`ref_key = sessionNo`（不是 dsh 的会话 id：管理端、评测按客服会话汇总）。`evalRunId` 来自 `resolve`（评测建的会话才有，第 19 节）。`prompt_version` 来自 `fairdrop_position.promptVersion`。

**流式超时**：`cs-agent` 不再用 `attempt-timeout`，换成两个（第 16 节）：

- `first-byte-timeout`（默认 15 秒）：发出请求到收到第一个 SSE 事件。超了算这次尝试 `TIMEOUT`，没往 dsh 转过东西，可以按第 5 节重试；
- `idle-timeout`（默认 30 秒）：两个上游事件之间最长隔多久（上游的 `ping` 也算）。超了按「中途断了」处理（网关第 19 节表的最后一行）；
- `deadline`（默认 120 秒）：整次调用（含重试）的上限，照网关第 5 节。

`max-retries` 仍是 1，重试只在还没往 dsh 转任何事件以前。给 dsh 的 keepalive 注释每 5 秒一行（`keepalive-interval`）。dsh 的 `DEFAULT_HTTP_TIMEOUT_MS` 以锁定版为准，实现时核对它比 `first-byte-timeout + 重试 + deadline` 长，不然 dsh 先断，PR 里写出核对结果。

**`max_tokens` 和预留额**：

- `max_tokens` 截到 `max-output-tokens`（`cs-agent` 改成 8000：thinking 算在输出里，1000 不够）。
- 预留额按这次请求估：输入 token 估成 `system`、`messages`、`tools` 三段 JSON 的 UTF-8 字节数 ÷ 3（中文一个字 3 字节、大约 1 个 token，偏大；英文偏得更大），输出按截过的 `max_tokens`，按缓存未命中的单价算，调 `beginAttempt(long)`。`ReservePolicy` 会再和配置值、公式值取大（网关第 10 节）。
- 估出来的输入超过 `max-input-tokens`（`cs-agent` 改成 64000）的，不发请求，按网关第 19 节表里「上游回 400」那一行回（「这段对话没法继续了，请开一个新对话」），`fd_ai_call` 记 `ERROR`、错误码 `INPUT_TOO_LONG`。正常碰不到：会话最多 20 轮、每轮最多 6 步。

**dsh 的模型名**：转发用网关配置的模型（网关第 19 节）。dsh 发来的不一样时 WARN，每个进程只记一次，不每个请求都记。

## 9. MCP 工具服务

### 9.1 令牌和用户

- 每次挂上（新会话或者 `resume`）生成一个会话令牌：32 字节 `SecureRandom`，base64url。库里只存 SHA-256（`fd_cs_session.mcp_token_hash`），原值只出现在给 dsh 的 `mcpServers` 里。再挂上换新令牌，旧的立刻失效（哈希被覆盖）。
- `/internal/cs/mcp` 前面一个过滤器：取 `Authorization: Bearer`，算哈希，按哈希查 `fd_cs_session`。查不到、会话不是 `ACTIVE`、或者没有在跑的轮（`turn_state` 不是 `RUNNING`），回 401。查到了把 `CsToolContext(sessionId, sessionNo, userId, turnNo)` 放进请求属性。
- MCP 用官方 Java SDK（`io.modelcontextprotocol.sdk`，版本和试验 PR #8 一样 1.1.5，Maven 中央仓库）的 `HttpServletStreamableServerTransportProvider`，注册成内部连接器上的一个 servlet。SDK 的 `contextExtractor` 从请求属性取出 `CsToolContext` 放进 transport context，工具处理函数从那里拿。API 以 1.1.5 为准。
- SDK 自己的 MCP 会话（`Mcp-Session-Id`）要回收：试验里看到后台扫描线程不退出。设一个扫描间隔（5 分钟）和过期时间（30 分钟），关应用时关掉 transport provider。
- **工具参数里没有 userId**，也不收手机号、用户名。粉丝在对话里说「帮我查一下 138xxxx 的订单」，工具也只查令牌对应的那个人。

### 9.2 写法

- 工具在 `cs.application.CsTools`，一个工具一个方法，只调别的模块的 application 接口（或者老模块的 service），不碰它们的表。
- 返回给模型的是 JSON 文本（MCP 的 `text` 内容），字段名用英文、值是中文，时间是 `+08:00` 的 ISO 格式。返回什么就是模型知道什么，只放回答问题要的字段，不放 userId、内部 id 以外的东西（发售 id、款式 id 要给，模型下一步调工具要用）。
- 出错回 MCP 的 `isError: true` 加一句中文（比如「没有找到这场发售」），不抛异常。业务上的「不是你的」一律说成「没有找到」，和公开接口的 404 一样，不说存不存在。
- 依赖不可用（`DependencyFailures.classify` 认得出的）回 `isError` 加「系统暂时忙，请稍后再问」，日志照 dep-timeouts 第 3 节记一行 warn；认不出的异常回「查询出错了」，日志 error。模型拿到错误会照提示词告诉粉丝，不会编。
- 每次调用记一行 info：会话号、轮次、工具名、结果（ok / error 码）、耗时。不记参数和返回内容（第 15 节）。

### 9.3 工具清单

工具名在模型那边是 `mcp__fairdrop__<名字>`。描述（`description`）是中文，写清什么时候用。

| 名字 | 参数 | 返回 | 用的接口 |
|---|---|---|---|
| `list_drops` | 无 | 能看到的发售：`dropId`、名称、状态、登记阶段、开始、截止、抽签时间 | `DropQueryService.listVisible()` |
| `get_drop_rules` | `dropId` | 一场发售的规则：开始、截止、抽签时间；付款时限（分钟）；每个款式的名字和名额；全局的门店列表（名字、地址、营业时间）；抽签规则的固定说明（一人一次、按款式分开抽、公开可验证、没中自动候补，文案放 `skins/`） | `DropQueryService` 新加的 `viewVisible(dropId)`（第 22 节）；`StoreService.listEnabled()` |
| `get_my_registration` | `dropId` | 本人在这场的登记：登记没有、哪个款式、什么时候登记的、状态 | `RegistrationService.findMine(userId, dropId)` |
| `list_my_registrations` | 无 | 本人最近 20 条登记，带抽签结果（有的话） | `MyRegistrationListService.list(userId, 0, 20)` |
| `get_my_draw` | `dropId` | 本人在这场的抽签：抽了没有、有没有入围、中签或者候补第几位、被剔除的原因码 | draw-api 的 `MyDrawQuery.find(userId, dropId)`。和 `/draw/me` 一样，公布以前不给名次（draw-api 第 8.3 节） |
| `get_my_orders` | 无 | 本人的订单：单号、发售名、款式、来源、金额、状态、付款截止、关单原因 | payment 的 `OrderLookup.myOrders(userId)` |
| `request_forfeit` | `orderNo` | 待确认单：单号、订单号、发售名、款式、过期时间，和一句「请在对话里的卡片上确认」 | 第 10 节 |
| `get_fcfs_status`（fcfs 合了以后加） | `dropId` | 先到先得还有没有货：开没开卖、卖完没有 | fcfs 的查询（`FcfsSaleView.soldOut`），接口名照 fcfs 合进 main 的版本 |

- 前六个只读。只有 `request_forfeit` 会写，而且它只写待确认单，不动订单。
- `get_drop_rules` 不给门店库存：库存只按款式算，没有门店维度（第 3 节）。CS-1 照主人 12-01 定的改成「款式名额」（第 24 节）。
- `get_fcfs_status` 不在这个 PR 里；它只是加一个工具和一条评测用例，加的时候改这张表。
- 工具的 JSON Schema 写在代码里（SDK 的工具定义），`dropId` 是正整数，`orderNo` 照 payment 的格式（`FD` 加 16 个小写 base32 字符），不合格式直接 `isError`，不去查库。

## 10. 待确认单（放弃中签）

**为什么分两步**（第 2 节）：MCP 请求里没有 ACP 的 `toolCallId`，「批准一次工具调用」对不上是哪一次；而且粉丝在对话里说「放弃」不等于想清楚了，要在页面上看着订单再点一次。

**流程**：

1. 模型调 `request_forfeit(orderNo)`。`CsTools`：
   - 用 `OrderLookup.myOrder(userId, orderNo)` 查，不是本人的或者不存在：`isError`「没有找到这个订单」；
   - 订单不是待付款（`PENDING_PAYMENT`，以 payment 的状态名为准）：`isError`，说明现在的状态（已付款的不能放弃，已关的不用放弃）；
   - 同一个会话、同一个订单已经有一张 `PENDING` 的单：返回那一张，不新建；
   - 否则插一行 `fd_cs_action`：`action_no`（`CA` 加 16 个小写 base32 字符）、`kind = FORFEIT`、`order_no`、会话、用户、发起的轮次、`status = PENDING`、`expires_at = NOW(3) + 10 分钟`。
   - 建好了通过这一轮的事件通道推一个 `confirm` 给浏览器（第 13.2 节）。卡片的内容（发售名、款式、金额、付款截止）由 Java 从订单查出来填，**不用模型说的话**：模型可能说错订单。
2. 模型照提示词告诉粉丝「请在下面的卡片上确认」。
3. 粉丝点卡片上的「确认放弃」：`POST /api/cs/actions/{actionNo}/confirm`。这个接口是普通的登录接口，鉴权靠登录态，**和会话令牌、dsh 都没关系**：
   - 单不是本人的：404 `CS_ACTION_NOT_FOUND`；
   - 条件更新 `status = 'CONFIRMING'`，条件 `status = 'PENDING' AND expires_at > NOW(3)`；影响 0 行就重读：已经 `DONE`、`FAILED` 的原样返回当时的结果（重复点幂等），`CANCELLED` 回 409 `CS_ACTION_CANCELLED`，过期了的改成 `EXPIRED` 回 409 `CS_ACTION_EXPIRED`，`CONFIRMING` 回 409 `CS_ACTION_IN_PROGRESS`；
   - 调 `ForfeitService.forfeit(userId, orderNo)`，一次；
   - 成功：`status = DONE`，记下订单关单后的状态；`ORDER_ALREADY_PAID`、`ORDER_NOT_FOUND`：`status = FAILED`，记错误码，回 409 / 404 带同样的错误码；依赖不可用（`classify` 认得出）：改回 `PENDING`，回 503 `SERVICE_BUSY`，粉丝可以再点。
   - 第 2、3 小步不在一个事务里：`forfeit` 自己一个事务（payment 第 11 节），本模块的状态更新各一个短事务。`CONFIRMING` 这一步就是幂等键：同一张单只有一个请求能走到 `forfeit`。万一在 `forfeit` 提交以后、改 `DONE` 以前进程死了，单子停在 `CONFIRMING`：后台每分钟扫 `CONFIRMING` 超过 1 分钟的，查订单状态，已经是 `CLOSED`（`FORFEIT`）就补成 `DONE`，还是待付款就改回 `PENDING`。`forfeit` 本身按状态幂等（payment 第 17.3 节），补的时候再调一次也不会多放弃。
4. 粉丝点「不了」：`POST /api/cs/actions/{actionNo}/cancel`，`PENDING` → `CANCELLED`，别的状态原样返回。
5. 结果怎么让模型知道：确认、取消都不打断 dsh。粉丝下一条消息里模型要知道的话，自己调 `get_my_orders` 查。前端在卡片上直接显示结果，不用等模型。

**约束**：

- 同一个会话、同一个订单最多一张 `PENDING`：生成列 `pending_key = IF(status = 'PENDING', CONCAT(session_id, ':', order_no), NULL)` 加唯一索引（第 12 节）。并发两次 `request_forfeit` 有一个撞唯一键，撞了就查出那一张返回。
- 过期：后台每分钟把 `PENDING` 且过期的改成 `EXPIRED`；确认时也会顺手改（上面第 3 步）。
- 会话转人工或者关掉以后，`PENDING` 的单照样能确认，直到过期：粉丝已经看到卡片了，确认是粉丝自己的动作，和 AI 没关系。
- 页面上的放弃（payment 的 `POST /api/orders/{orderNo}/forfeit`）和这里走同一个 `forfeit`。两边都点了，第二次按状态幂等回当前订单，这里的单记 `DONE`。

## 11. 预算和限流

### 11.1 插件里的（每会话）

`budget.ts` 在 `agent/pre-step` 里检查（写法照试验 PR #8 的 `policy.mjs`）：

- **每轮步数**：载荷里的 `step > max-steps-per-turn`（默认 6）就拒绝。步数每轮从 1 开始。一般问题一两步（查一个工具、回答），6 步够查三四样东西。
- **会话 token**：会话已报的用量加上 `ctx.tokenMeter.measure(session)` 估的下一次输入，超过 `max-session-tokens`（默认 200000）就拒绝。用量 = 未命中输入 + 缓存写入 + 输出 + 缓存命中 × `cache-read-weight`（默认 0.1，按价格折：命中的单价大约是未命中的十分之一，以网关配置的单价为准，PR 里写出算的比例）。每一步都把整段上下文重发一遍，不打折的话十来轮就到上限，打折以后量的是钱。
- **拒绝前先写记录**：拒绝以前同步插一行 `fd_cs_turn_stat`（`blocked_reason` 是 `STEP_LIMIT` 或 `SESSION_TOKENS`，带当时的步数、token），等插入成功再返回 `{kind: 'reject'}`。插入失败也拒绝，日志 error：宁可这一轮被当成 `OK`（粉丝看到半截回答），也不能因为写不进记录就放过预算。
- 拒绝以后 dsh 以 `blocked` 结束这一轮，ACP 上是 `end_turn`（试验 PR #8），Java 读这行记录分出 `BLOCKED`（第 7 节第 8 步）。前端对 `BLOCKED` 显示「这个问题有点复杂，没办完。可以换个问法，或者转人工」；`SESSION_TOKENS` 显示「这段对话太长了，请开一个新对话」，输入框照样能用（再问还是会被挡，让粉丝自己选）。

### 11.2 Java 里的

| 限制 | 默认 | 超了 |
|---|---|---|
| 每个会话最多几轮 `max-turns-per-session` | 20 | 409 `CS_TURN_LIMIT` |
| 每人同时开着的会话 `max-open-per-user`（`ACTIVE` 的） | 3 | 建新会话时 409 `CS_TOO_MANY_SESSIONS`，前端列出开着的、让粉丝关一个 |
| 每人每天新建会话 `daily-new-per-user`（按 `Asia/Shanghai` 的自然日数 `created_at`） | 20 | 429 `CS_DAILY_LIMIT` |
| 每条消息长度 | 500 字 | 400 |
| 一轮最长 `turn-timeout` | 150 秒 | 发 `session/cancel`，结果 `CANCELLED`（`TURN_TIMEOUT`）；10 秒内没回按进程卡住（第 6.3 节） |

- 150 秒要比一步模型请求的 `deadline`（120 秒）长，不然一轮刚到第二步就被掐。正常一轮在 10 到 20 秒。
- 公开接口的限流照现有的写法（`/api/cs/**` 一组）：建会话每人每分钟 5 次，发消息每人每分钟 20 次，超了 429。
- 网关的每日预算、并发上限（`cs-agent` 的 `daily-cost-cap-yuan`、`max-concurrency`）是全局的硬上限（网关第 19 节）。用完时网关回给 dsh 一段降级文案，这一轮正常结束（`OK`），粉丝看到「客服暂时忙，可以转人工」。

## 12. 表（`db/migrations/0009-ai-cs.sql`）

照现有迁移的写法：`utf8mb4`，时间 `DATETIME(3)`（插件的租约用 `DATETIME(6)`），没有外键。Java 管前三张，插件管后三张（第 5.4 节），Java 只读 `fd_cs_turn_stat`、清理时删插件的表。

**`fd_cs_session`**（Java）

| 列 | 类型 | 说明 |
|---|---|---|
| `id` | `BIGINT` 自增主键 | |
| `session_no` | `VARCHAR(32)` 唯一 | 对外的会话号，`CS` 加 16 个小写 base32 字符（`SecureRandom`），撞了换一个，最多 3 次 |
| `user_id` | `BIGINT` | |
| `status` | `VARCHAR(16)` | `ACTIVE`、`HANDOFF`、`CLOSED`，CHECK 约束 |
| `close_reason` | `VARCHAR(32)` 可空 | `USER`、`IDLE`、`LOST`、`HANDOFF_RESOLVED` |
| `dsh_session_id` | `VARCHAR(64)` 可空，唯一 | `session/new` 以后写 |
| `mcp_token_hash` | `CHAR(64)` 可空，唯一 | 当前会话令牌的 SHA-256（十六进制）；断开、关掉时置空 |
| `turns` | `INT` 默认 0 | 已经认领的轮数 |
| `turn_state` | `VARCHAR(16)` 默认 `IDLE` | `IDLE`、`RUNNING` |
| `turn_started_at` | `DATETIME(3)` 可空 | 这一轮什么时候开始的，读拒绝记录用 |
| `handoff_reason` | `VARCHAR(200)` 可空 | 粉丝转人工时选的原因（第 14 节） |
| `handoff_at`、`closed_at` | `DATETIME(3)` 可空 | |
| `eval_run_id` | `VARCHAR(64)` 可空 | 评测建的会话才有（第 19 节） |
| `created_at`、`last_active_at` | `DATETIME(3)` | |

索引：`(user_id, status)`（开着几个、我的会话列表），`(user_id, created_at)`（每天新建几个），`(status, handoff_at)`（管理端待人工列表），`(status, last_active_at)`（闲置关闭、清理）。

**`fd_cs_message`**（Java）：给粉丝和管理端看的对话记录，Java 自己写，不从 dsh 的事件里拼。

| 列 | 类型 | 说明 |
|---|---|---|
| `id` | `BIGINT` 自增主键 | |
| `session_id` | `BIGINT` | |
| `turn_no` | `INT` | |
| `role` | `VARCHAR(16)` | `USER`、`ASSISTANT`、`SYSTEM`（转人工、关闭这类提示） |
| `client_message_id` | `VARCHAR(64)` 可空 | 只有 `USER` 有 |
| `content` | `TEXT` | 粉丝的原话，或者整段回答（`ASSISTANT` 在 `FAILED` 时是空串） |
| `result` | `VARCHAR(16)` 可空 | 只有 `ASSISTANT` 有：`OK`、`BLOCKED`、`FAILED`、`CANCELLED` |
| `error_code` | `VARCHAR(32)` 可空 | `BLOCKED` 的原因、`FAILED` 的错误码 |
| `tools` | `JSON` 可空 | 只有 `ASSISTANT` 有：这一轮调了哪些工具、成没成（名字和状态，没有参数） |
| `created_at` | `DATETIME(3)` | |

唯一键 `(session_id, client_message_id)`（`NULL` 不冲突），索引 `(session_id, id)`。

**`fd_cs_action`**（Java）

| 列 | 类型 | 说明 |
|---|---|---|
| `action_no` | `VARCHAR(32)` 主键 | `CA` 加 16 个小写 base32 字符 |
| `session_id`、`user_id` | `BIGINT` | |
| `turn_no` | `INT` | 哪一轮建的，重放时用 |
| `kind` | `VARCHAR(16)` | 现在只有 `FORFEIT`，CHECK 约束 |
| `order_no` | `VARCHAR(32)` | |
| `status` | `VARCHAR(16)` | `PENDING`、`CONFIRMING`、`DONE`、`FAILED`、`CANCELLED`、`EXPIRED`，CHECK 约束 |
| `error_code` | `VARCHAR(32)` 可空 | `FAILED` 时 |
| `pending_key` | `VARCHAR(80)` 生成列（STORED） | `IF(status = 'PENDING', CONCAT(session_id, ':', order_no), NULL)`，唯一 |
| `expires_at`、`created_at`、`updated_at` | `DATETIME(3)` | |

索引：`(session_id, created_at)`，`(status, expires_at)`（过期扫描），`(status, updated_at)`（`CONFIRMING` 补偿）。

**`fd_cs_dsh_session`**（插件，第 5.3 节）

| 列 | 类型 | 说明 |
|---|---|---|
| `session_id` | `VARCHAR(64)` 主键 | dsh 的会话 id |
| `header` | `JSON` | dsh 的会话头 |
| `fence` | `BIGINT` 默认 0 | 每次拿到写权加 1 |
| `lease_owner` | `VARCHAR(64)` 可空 | `FAIRDROP_CS_PROCESS_ID` |
| `lease_expires_at` | `DATETIME(6)` 可空 | |
| `next_seq` | `BIGINT` 默认 0 | |
| `created_at`、`updated_at` | `DATETIME(6)` | |

**`fd_cs_dsh_event`**（插件）：主键 `(session_id, seq)`；`event` 是 `JSON`（dsh 的事件原样，格式由 `storage-contract` 校验）；`created_at DATETIME(6)`。只追加，不改不删（清理除外）。

**`fd_cs_turn_stat`**（插件，第 5.5、11.1 节）

| 列 | 类型 | 说明 |
|---|---|---|
| `id` | `BIGINT` 自增主键 | |
| `dsh_session_id` | `VARCHAR(64)` | |
| `plugin_turn` | `INT` | 插件自己数的轮次（第 8.2 节） |
| `steps` | `INT` | |
| `llm_ms`、`tool_ms` | `INT` | 这一轮的增量 |
| `input_tokens`、`cache_read_tokens`、`cache_creation_tokens`、`output_tokens` | `BIGINT` 可空 | dsh 视角，这一轮的增量；没报的是 null |
| `blocked_reason` | `VARCHAR(32)` 可空 | `STEP_LIMIT`、`SESSION_TOKENS` |
| `started_at`、`created_at` | `DATETIME(6)` | |

索引 `(dsh_session_id, created_at)`。

`docs/database.md` 加这六张表（第 24 节）。
