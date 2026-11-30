# dsh-spike 改了什么

独立试验在 `spikes/dsh/`。Spring Boot 从 stdio 驱动 dsh 的 ACP 会话，官方 Java MCP SDK 通过回环 HTTP 提供一个查询假发售状态的工具。环境、运行命令、版本比较和插件接点见[试验报告](../../../spikes/dsh/README.md)。

| 交接项 | 对课程的影响 |
| --- | --- |
| 表和迁移 | 试验用假数据，FairDrop 表结构与迁移均无改动。MySQL 会话存储只有接点说明。 |
| 接口 | `/mcp` 在独立进程的随机本地端口提供 `get_drop_status(dropId)`；FairDrop 对外 HTTP 接口无改动。 |
| 行为 | `spikes/dsh/run.sh` 建一个临时会话，Java 审批指定读操作并检查最终回执。登录、登记、抽签等业务流程无改动。 |
| 课程代码、文档标题 | 现有摘录和标题可继续使用。想写客服 Agent 时，应表述为独立集成试验；实际客服入口、业务工具权限、MySQL 后端和账单核对均待开发。 |
| 测试和状态 | 独立 MCP HTTP 测试、预算边界用例、真实模型冒烟和内存采样见[验证记录](../../../spikes/dsh/README.md)。提交在试验 PR，合入提交待维护者合并后填写。 |
