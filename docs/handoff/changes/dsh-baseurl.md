# dsh-baseurl 改了什么

| 项目 | 交接 |
| --- | --- |
| 表、迁移、业务行为 | 无。Java 桩只在本机随机端口提供合成模型响应。 |
| 接口 | 模型侧收到 `POST /internal/ai/v1/messages`。服务端返回 Messages SSE 即可驱动 ACP 和一次真实的本地 MCP 工具调用。 |
| 给课程 | 第 20 章写客服模型网关时，使用 Messages 协议和四个 usage 桶。描述调用幂等时要纳入轮次，同一会话的 step 会从头计。熔断可单次报错，也可向 ACP 正常返回固定降级文案。 |
| 测试 | 8 个本地桩场景；[试验报告](../../../spikes/dsh/baseurl/README.md)含命令、请求摘录和故障表。冒烟，不上简历。 |
| 提交 | `a198e7d`（分支 `spike/dsh-baseurl`）。 |

## 用到的模式

Java 桩替代远端模型服务，使协议交互可重复；会话标识由 dsh 扩展写入。业务网关的准入、熔断和记账仍由 ai-gateway / ai-cs 实现。
