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
