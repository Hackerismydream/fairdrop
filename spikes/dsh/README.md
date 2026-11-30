# 用 Spring Boot 驱动 dsh 客服会话

**能走通，锁 `@deepseek-ai/dsh@0.2.2-rc.5`。** Java 通过 ACP 把本地 MCP 服务挂到会话，DeepSeek 调用工具，Java 批准这次调用，最终回答带回服务端生成的随机回执。

本目录独立编译。Java 启动一个仅绑定回环地址、随机端口的 MCP servlet，再用 `ProcessBuilder` 启动 dsh。Spring Boot 3.5.16 和 FairDrop 对齐，MCP 使用官方 Java SDK 1.1.5 的 `HttpServletStreamableServerTransportProvider`。工具服务只注册 `get_drop_status(dropId)`。[Java SDK 源码](https://github.com/modelcontextprotocol/java-sdk/tree/v1.1.5/mcp-core)

## 版本选择（2026-11-30）

| npm 包 | latest | next | alpha | 本次安装 |
| --- | --- | --- | --- | --- |
| `@deepseek-ai/dsh` | 0.2.2-rc.5 | 0.2.2-rc.5 | 0.2.3-alpha.3 | 0.2.2-rc.5 |
| `@deepseek-ai/dsh-acp` | **0.0.1-rc.1** | 0.2.2-rc.5 | 0.2.3-alpha.3 | 0.2.2-rc.5（随 CLI 引入） |

锁 CLI **0.2.2-rc.5** 和 `package-lock.json`。它是开发者预览版。安装完整 CLI 会带上同版 ACP 和默认 profile。单独安装 ACP 的 latest 会拿到旧包。表中标签可用 `npm view <包名> dist-tags --registry=https://registry.npmjs.org` 复查。

上游默认分支名为 `master`。检查时 HEAD 是 `841f76d3c5`（正好为 0.2.3-alpha.3），从 RC 的 `9c2670d3bc` 向前 3,498 个提交（`git rev-list --count dsh-v0.2.2-rc.5..dsh-v0.2.3-alpha.3`）。ACP 的 HTTP 挂载和审批代码两端相同，alpha 把新会话 cwd 规范化。持久化增加 SQLite 后端和 `create(..., {parentSource})` 分叉历史契约。这个试验需要的四处扩展在 RC 已有，无需承担 alpha 的迁移成本。[版本差异](https://github.com/deepseek-ai/deepseek-harness/compare/dsh-v0.2.2-rc.5...dsh-v0.2.3-alpha.3)

## 复现

从仓库根目录执行。需要 Node **>=24.9.0**、JDK 17+、Maven；RSS 脚本使用 Python 3 和支持 `ps -axo` 的宿主。下面的 Maven 私有配置路径用环境变量传入。

```sh
(cd spikes/dsh && npm ci --registry=https://registry.npmjs.org --no-audit --no-fund)
bench/with-compose-lock.sh make -C spikes/dsh test
mvn -s "$FAIRDROP_MAVEN_SETTINGS" -f spikes/dsh/pom.xml -DskipTests package
DEEPSEEK_API_KEY="$(sed -n 's/^DEEPSEEK_API_KEY=//p' ~/code/personal-agent/.env)" bench/with-compose-lock.sh spikes/dsh/run.sh
bench/with-compose-lock.sh python3 spikes/dsh/rss.py
```

本机命令中 `FAIRDROP_MAVEN_SETTINGS` 取交接说明指定的 Maven settings。每次运行分配独立的 dsh home、工作目录和会话文件，结束时清理；dsh 的 stdout 专供换行分隔的 JSON-RPC。客户端在等待同号响应期间继续处理通知和反向请求。验收条件包含同一会话的指定工具、单次批准、Java 端实际调用一次、ACP 完成事件、`end_turn` 及最终回答中的随机回执。

## 二次开发接点

| 需求 | RC 结论 | 示例与源码 |
| --- | --- | --- |
| 替换 SessionPersistence | **确认存在**。默认服务写 JSONL；内建 MySQL 后端 **没有**。SQLite 后端在这两个版本中 **只在主干**。 | RC 抽象类和句柄分别在 [session-persistence/src/index.ts](https://github.com/deepseek-ai/deepseek-harness/blob/dsh-v0.2.2-rc.5/packages/session/session-persistence/src/index.ts) 和 [handle.ts](https://github.com/deepseek-ai/deepseek-harness/blob/dsh-v0.2.2-rc.5/packages/session/session-persistence/src/handle.ts)。[alpha 的 SQLite](https://github.com/deepseek-ai/deepseek-harness/tree/dsh-v0.2.3-alpha.3/packages/session/session-persistence-sqlite) |
| 每会话步数和 token 预算 | **确认存在**。`agent/pre-step` 返回 `{kind:'reject'}` 可拒绝下一步。步数取该会话完整日志的 `sessionStats.steps`，token 取 `tokenUsage` 的四个互斥桶，加上 `ctx.tokenMeter.measure(session).totalTokens` 估算下一次输入。 | [可运行的 policy.mjs](policy.mjs)、[pre-step 契约](https://github.com/deepseek-ai/deepseek-harness/blob/dsh-v0.2.2-rc.5/packages/core/agent/src/runtime-types.ts)、[TokenMeter](https://github.com/deepseek-ai/deepseek-harness/blob/dsh-v0.2.2-rc.5/packages/llm/token-meter/src/index.ts)、[累计用量](https://github.com/deepseek-ai/deepseek-harness/blob/dsh-v0.2.2-rc.5/packages/llm/token-meter/src/usage-projection.ts) |
| 工具和模型审计 | **确认存在**。`tools/result(exec,result)` 给出工具名、调用 ID 和成功/失败；`agent/assistant-stream` 区分每次模型尝试。工具结果本身没有价格和模型 token。 | [工具事件](https://github.com/deepseek-ai/deepseek-harness/blob/dsh-v0.2.2-rc.5/packages/core/tools/src/events.ts)、[模型流事件](https://github.com/deepseek-ai/deepseek-harness/blob/dsh-v0.2.2-rc.5/packages/core/agent/src/runtime-types.ts)、[会话耗时口径](https://github.com/deepseek-ai/deepseek-harness/blob/dsh-v0.2.2-rc.5/packages/session/session-stats/src/types.ts) |
| 需要确认的操作 | **确认存在**。`tools/pre-execute` 可返回 `{kind:'ask'}`。ACP 向 Java 反向发送 `session/request_permission`，只给这次调用的 ID 和选项。 | [Java 的 receive 方法](src/main/java/fairdrop/spike/AcpClient.java)、[ACP 桥](https://github.com/deepseek-ai/deepseek-harness/blob/dsh-v0.2.2-rc.5/packages/acp/acp/src/index.ts)、[更新事件](https://github.com/deepseek-ai/deepseek-harness/blob/dsh-v0.2.2-rc.5/packages/acp/acp/src/updates.ts) |

**替换存储的最小挂载示例。** 在 Cordis patch 里禁用默认行，并插入自研 provider。下面的 `mysql-persistence.mjs` 是要实现的适配器，试验没有连接 MySQL。

```yaml
- id: session-persistence-jsonl
  disabled: true
- insert:
    - id: mysql-persistence
      name: './mysql-persistence.mjs'
```

插件的入口可写作 `export function apply(ctx) { new MysqlSessionPersistence(ctx) }`。类继承 `SessionPersistence` 并实现 `create/open/flush/stat/list`，返回的句柄实现 `read/append/flush/close` 和异步释放。在 MySQL 里，写句柄需要跨进程互斥，按会话和连续 seq 追加，已有事件不可覆写。提交成功才能确认 flush。单纯按 sessionId 覆盖一列 JSON 会丢失这些保证。[默认 provider 注册入口](https://github.com/deepseek-ai/deepseek-harness/blob/dsh-v0.2.2-rc.5/packages/session/session-persistence-jsonl/src/index.ts)

**预算和审计的口径。** 本例把 3 个完成步骤或 100,000 token 设为拒绝下一步的阈值，禁用模型失败重试。下一次输出长度、实际输入用量和提供方漏报会影响最终计费，pre-step 只能做准入。生产若需硬上限，还要限制输出并给在途请求预留额度。`sessionStats.llmMs` 累计 step 开始到助手消息落入日志的耗时，`toolMs` 累计匹配的工具调用到结果的耗时。脚本打印会话累计数，每条记录不能再相加。[预算和审计实现](policy.mjs)

需要逐次模型审计时可在插件里监听如下事件。这里的 `audit` 代表业务方的审计写入函数。

```js
const attempts = new Map()
ctx.on('agent/assistant-stream', ({ agent, frame }) => {
  if (frame.type === 'start') {
    attempts.set(frame.attemptId, { start: performance.now(), session: agent.session.id })
  }
  const call = attempts.get(frame.attemptId)
  if (!call) return
  if (frame.type === 'chunk' && frame.chunk.type === 'usage') call.usage = frame.chunk.usage
  if (frame.type === 'end') {
    attempts.delete(frame.attemptId)
    audit({ session: call.session, attempt: frame.attemptId, outcome: frame.outcome.kind,
            ms: performance.now() - call.start, usage: call.usage })
  }
})
```

成本另算。按 provider、模型、币种和价目生效时间取费率，将未缓存输入、缓存读、缓存写、输出的 token 数分别乘以相应每百万 token 单价，再除以一百万；推理 token 已计入输出。缺少 usage 或费率时记为未知，供应商账单用于对账。[TokenUsage 字段](https://github.com/deepseek-ai/deepseek-harness/blob/dsh-v0.2.2-rc.5/packages/llm/llm/src/types.ts)

**审批回包。** Java 用 `sessionId + toolCallId` 关联先到的 `tool_call`（包含工具名和参数）。试验只批准假工具对 D-42 的这次查询，从请求提供的选项里选 `kind=allow_once`，原样回送 RPC 请求 ID 和 optionId。其他请求选 `reject_once`，无合适选项回 `{"outcome":{"outcome":"cancelled"}}`。例如反向请求的 id 为 7、选项 ID 为 allow-once，回复如下。接真人审批时，Java 可以等待用户选择后发同样的回包。[ACP 一次性许可实现](https://github.com/deepseek-ai/deepseek-harness/blob/dsh-v0.2.2-rc.5/packages/acp/acp/src/index.ts)

```json
{"jsonrpc":"2.0","id":7,"result":{"outcome":{"outcome":"selected","optionId":"allow-once"}}}
```

**认证边界。** RC 的 `initialize` 声明 `authMethods: []`，`authenticate` 实现直接成功。持有这条 stdio 管道的一端被视作可信；用户身份、会话归属、MCP 工具鉴权须由宿主实现。DeepSeek 模型访问单独使用 API key。这个试验只给可信本地进程使用，业务系统没有新增客服入口。[ACP 源码](https://github.com/deepseek-ai/deepseek-harness/blob/dsh-v0.2.2-rc.5/packages/acp/acp/src/index.ts)

## 实测（冒烟，不上简历）

2026-11-30，macOS arm64，Node 26.4.0、npm 11.17.0、JDK 21.0.11。Java MCP 工具在本机运行，提示发送给真正的 DeepSeek。一次完整往返的控制台摘要如下，回执按示例缩短。

```text
ACP initialize OK (v1, MCP HTTP)
ACP session/new model: ["deepseek-official","deepseek-v4-flash"]
ACP tool_call mcp__fairdrop__get_drop_status
ACP permission: selected allow_once
MCP get_drop_status(D-42) -> REGISTRATION_OPEN
ACP tool_call_update completed
ACP end_turn, verified answer fields: D-42 REGISTRATION_OPEN b0545513…7bdf
```

最终版本完整退出（退出码 0）。两步合计模型耗时 2,097 ms、工具耗时 53 ms；未缓存输入 588、缓存读 12,288、缓存写 0、输出 83，共 12,959 token。成本未与账单对账。退出时仍观察到 Spring 等待 HTTP 优雅停机约 30 秒，SDK 随后提示一次异步 HTTP 请求已完成；该告警出现在最终回答和会话关闭之后。

| 测量 | 结果及口径 |
| --- | --- |
| npm 安装 | 在空项目目录首次 `npm install`，使用本机现有 npm 缓存，674 个包、188.18 秒；在独立目录按 lock 运行 `npm ci`，674 个包、92.81 秒，`du -sk node_modules` 为 1,431,028 KiB（约 1.36 GiB）。缓存、平台可选包和共享机器负载会影响结果。 |
| 三个并存进程 | 每个 dsh 用独立 home。全部完成 ACP initialize 后一次 `ps` 采样，进程树 RSS 分别为 51,280、111,184、257,984 KiB，合计 **410.6 MiB**。样本包含父子进程，RSS 相加可能重复计算共享页。此时三个进程均空闲，活跃推理时的峰值和可承载会话数待测。[复现脚本](rss.py) |
| ACP 认证 | 上述三个进程均返回 `authMethods=[]`，传入任意测试 methodId `spike-unknown` 都得到 `{}`。 |
| MCP SDK 生命周期 | 首次真实回合已成功；关闭 servlet 后，JVM 线程栈仍有非 daemon 的 `streamable-http-server-transport-session-sweeper-1`。本例限定单次会话，显式关闭会话，并用 `sessionSweepInterval(null)` 关闭后台扫描。长期服务需要自己的过期回收策略。[SDK 实现](https://github.com/modelcontextprotocol/java-sdk/blob/v1.1.5/mcp-core/src/main/java/io/modelcontextprotocol/server/transport/HttpServletStreamableServerTransportProvider.java) |

## 说明里的缺口

- 当前基线没有单独的 dsh 构建说明。交接中的 ai-rule、ai-post 明确把客服列在范围外，因此交付独立试验；业务接入、用户隔离、人工审批 UI、MySQL 和费率来源仍待定。
- 根目录 `make test` 会执行 compose `up`。按本次独立运行约束，本地验证为根目录 `make unit-test`（53/53）、本目录 `make test`（MCP HTTP 1/1，预算边界 1/1）及以上真实链路。根目录全量集成测试未执行。
- 上游版本、SDK 版本、3 步和 100,000 token 阈值是本次复现条件。正式容量、并发中的会话归属和生产预算口径仍需业务方确认。
