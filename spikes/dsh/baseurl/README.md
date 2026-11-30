# dsh 模型请求经过本地网关

**冒烟，不上简历。** 在固定的 npm 版本 `0.2.2-rc.5` 上，ACP 的 `deepseek-official` 能把模型请求转到 Java 回环服务。内部接口应实现 **Anthropic Messages 的流式协议**。试验沿用 [PR #8 的驱动和 MCP 工具](../README.md)，模型端只运行本地桩。Java 只给子进程一个无效占位值，满足 provider 的凭据存在性检查。

| 问题 | 观察与网关约定 |
| --- | --- |
| 在哪里配、请求哪个路径 | ACP profile 的 Cordis 补丁可按 `id: llm-deepseek` 设置 `config.baseURL`；省略时读启动环境 `DEEPSEEK_BASE_URL`，再回退到官方地址。用环境变量传 `http://127.0.0.1:<port>/internal/ai`、用补丁传结尾带 `/v1` 的根，两者都收到 `POST /internal/ai/v1/messages`。两者同时配置时补丁优先。自定义回环 origin 没收到模型列表请求。 |
| 流式和非流式 | 原生适配器固定发 `stream: true`。HTTP 200 的普通 Messages JSON 触发 `STREAM_CLOSED`。只提供 SSE 即可跑完一轮，桩先发 `tool_use`，再从下一步请求的 `tool_result` 中取出 Java MCP 随机回执，原样答回。结束事件为 `message_delta` 带 `stop_reason`，随后 `message_stop`。 |
| 模型、工具和头 | 见下方抓包摘录。工具是 `{name,description,input_schema}`，结果放在 user 消息的 `tool_result` 块。网关要接收 `system`、`thinking`、`output_config` 和 `max_tokens`。此文本/工具用例只用到了 Messages 路由；上传文件、图片、压缩会话要另验。 |
| 会话与幂等 | 适配器自带 `x-deepseek-harness-session-id`。插件在 `agent/request` 按 sessionId 暂存 turn 和 step，通过 `deepseekLlmApiExtensions.register` 加顶层 JSON 字段 `fairdrop_position`。第一轮两步为 `(1,1) (1,2)`，同会话第二轮从 `(2,1)` 开始；在同一步重试时两个值保持一致。建议将网关说明中的 `CS:<sessionId>:<step>` 改为 `CS:<sessionId>:<turn>:<step>`，否则第二轮会复用第一轮的键。网关应先验证内部身份及必填元数据，转发前剥离扩展字段。辅助模型请求带 purpose，此插件只处理主对话。 |
| usage 与记账 | Messages 在 `message_start.message.usage` 和 `message_delta.usage` 返回累计值。同一请求内同名字段后值覆盖前值；跨请求相加。映射见下表。 |
| 重试与 ACP | 见故障表。ACP 的失败响应是 JSON-RPC error，结果里没有 stopReason。若熔断后允许前端显示固定降级文案，网关可返回合法 SSE 文本并正常结束，让 ACP 返回 `end_turn`；网关自己仍应按 `CIRCUIT_OPEN` 记录，并跳过供应商调用。 |

实现可对照 [baseURL 解析](https://github.com/deepseek-ai/deepseek-harness/blob/dsh-v0.2.2-rc.5/packages/llm/llm-deepseek/src/config.ts)、[HTTP 适配器](https://github.com/deepseek-ai/deepseek-harness/blob/dsh-v0.2.2-rc.5/packages/llm/llm-deepseek/src/adapter.ts)、[usage 解析](https://github.com/deepseek-ai/deepseek-harness/blob/dsh-v0.2.2-rc.5/packages/llm/llm-deepseek/src/translate.ts) 和[试验插件](metadata.mjs)。

## 请求样例

首步实际请求共 28 个工具。下例保留选中的 MCP 工具，省略长系统提示、其他 27 个工具，以及首包里包含的 `dsh_session_log` 和 `dsh_plugin_packages` 扩展。后两项可能带会话日志和插件清单，网关应限定透传和日志字段。随机 ID 用占位符替换。此 provider 发送的认证头是 `x-api-key`；抓包器也对收到的 Authorization 打码。

```http
POST /internal/ai/v1/messages HTTP/1.1
Accept: text/event-stream
Content-Type: application/json
Anthropic-Version: 2023-06-01
User-Agent: deepseek-harness/0.2.2-rc.5 (+https://github.com/deepseek-ai/deepseek-harness) dsh-profile/acp
X-Api-Key: ***
X-Deepseek-Harness-User-Id: <user>
X-Deepseek-Harness-Session-Id: <session>
```

```json
{
  "model": "deepseek-v4-flash",
  "stream": true,
  "max_tokens": 256000,
  "thinking": {"type": "enabled"},
  "output_config": {"effort": "high"},
  "system": "<节略>",
  "messages": [{"role": "user", "content": [{"type": "text", "text": "<节略>"}]}],
  "tools": [{
    "name": "mcp__fairdrop__get_drop_status",
    "description": "Look up a drop by its dropId and return its status and receipt.",
    "input_schema": {
      "type": "object",
      "properties": {"dropId": {"type": "string"}},
      "required": ["dropId"],
      "additionalProperties": false
    }
  }],
  "fairdrop_position": {"turn": 1, "step": 1}
}
```

## usage 对照

| Messages usage | dsh 会话投影 | fd_ai_call | 第一步 / 第二步 / dsh 合计 |
| --- | --- | --- | --- |
| input_tokens | uncachedInputTokens | uncached_input_tokens | 7 / 7 / 14 |
| cache_read_input_tokens | cacheReadTokens | cache_read_tokens | 11 / 11 / 22 |
| cache_creation_input_tokens | cacheWriteTokens | cache_write_tokens | 3 / 缺失 / 3 |
| output_tokens | outputTokens | output_tokens | 5 / 5 / 10 |

`input_tokens` 已经是未命中缓存的输入。两步各自的 output 从 1 更新到 5。dsh 会话投影会把缺失的缓存桶当 0；网关应在读原始 HTTP usage 时保留字段是否存在，供应商整次未报的桶按说明记 SQL NULL。若网关上游改用 Chat Completions，要先将 `prompt_cache_miss_tokens` 和 `prompt_cache_hit_tokens` 转为 Messages 字段，再回给 dsh，避免重复计算总输入。

## 故障注入

每行在独立 ACP 会话中执行。一轮内持续注入同一故障。保留 profile 的 llm-retry、默认可重试错误集合和 5 次重试上限；为了缩短试验，退避初值从 500 ms 改为 10 ms、抖动置零，只在超时用例将空闲超时从 300 s 调成 500 ms。退避上限保留默认 10 s。

| 桩行为 | HTTP 请求数（含首次） | dsh 结果 | ACP session/prompt |
| --- | ---: | --- | --- |
| 200 普通 JSON | 1 | STREAM_CLOSED | RPC -32603 |
| 429 | 6 | RATE_LIMIT | RPC -32603 |
| 500 | 6 | SERVER | RPC -32603 |
| 接到请求后一直不回头或数据 | 6 | TIMEOUT | RPC -32603 |
| 收完请求后关闭连接，未发响应头 | 6 | TRANSPORT | RPC -32603 |
| 熔断时 503，Retry-After 为 60 秒 | 1 | SERVER，等待时间超过本策略的上限 | RPC -32603 |
| 熔断时 200 SSE，固定降级文案 | 1 | 收到文案，无工具调用 | end_turn |

断连试验覆盖响应头之前的故障。收到部分 SSE 后正常 EOF 可能归入 STREAM_CLOSED。网关若也启用供应商重试，应确定谁负责重试和结账，避免把 6 次网关请求分别扩展为多次供应商请求。

## 复现

从仓库根目录运行，使用 Node 24+、JDK 17+、Maven 及上层 spike 已安装的锁定 npm 依赖。脚本将每次试验的 HTTP 方法、路径、各头及完整请求体写到独立的 `bench/results/local-dsh-baseurl-*`，发送凭据的头在落盘前打码。请求体包含合成的对话、工具定义和临时工作目录，仅用于本地验收。

```sh
spikes/dsh/baseurl/run.sh -s "<settings 文件>"
```

本地输出摘要（2026-11-30），Maven 总用时 2 分 54 秒。

```text
two-step tokenUsage={"uncachedInputTokens":14,"outputTokens":10,"cacheReadTokens":22,"cacheWriteTokens":3}
SSE requests=3 MCP=1
JSON requests=1 MCP=0
RATE_LIMIT requests=6 MCP=0
SERVER requests=6 MCP=0
TIMEOUT requests=6 MCP=0
DISCONNECT requests=6 MCP=0
CIRCUIT requests=1 MCP=0
FALLBACK requests=1 MCP=0
[INFO] Tests run: 8, Failures: 0, Errors: 0, Skipped: 0
```
