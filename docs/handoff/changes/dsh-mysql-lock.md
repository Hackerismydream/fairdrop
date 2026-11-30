# dsh-mysql-lock 改了什么

| 项目 | 交接 |
| --- | --- |
| 表与迁移 | 仅在新建的 fairdrop_spike 库创建 spike_session、spike_event，结束后删库。业务表和迁移无改动。 |
| 接口与行为 | 独立 Node 子进程，用真实 MySQL 对照命名锁与租约。dsh 插件的第三方依赖单独验证。 |
| 给课程 | 第 20 章若讲持久化，需要区分进程死亡、连接死亡、进程暂停。会话事件用连续 seq 追加；租约须在数据库中校验 fencing token，失权后原句柄永久失效。 |
| 测试 | [运行命令、结果表与限制](../../../spikes/dsh/mysql-lock/README.md)。冒烟，不上简历。 |

## 用到的模式

同一事件表上比较两种互斥做法。命名锁与物理连接绑定，租约由存储端执行条件更新。完整 SessionPersistence 的 flush 屏障、事件缓冲和故障重试仍由 ai-cs 实现。

## 提交

`df12a88`（分支 `spike/dsh-mysql-lock`）。六种故障组合与插件加载均已本地验证，退出前复查试验库已删除。
