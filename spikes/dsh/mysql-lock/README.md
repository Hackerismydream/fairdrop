# MySQL 会话写权跨进程试验

**冒烟，不上简历。** 两个独立 Node 进程竞争同一会话，连接共享 MySQL 的专用试验库。每个进程持有一条物理连接，可同时管理多个会话。主管进程只建删 `fairdrop_spike`，建库遇到同名库即退出并保留原库。试验只实现申请写权、追加事件和故障接管。

## 实测

| 情况 | GET_LOCK 专用连接 | 3 秒租约与 fencing |
| --- | --- | --- |
| 两进程竞争同一会话并尝试写 seq 0 | 仅一方取得命名锁并写入 | 仅一方取得 token 1 并写入 |
| SIGKILL 持锁进程 | 44 ms 接手，另一进程续写 1、2 | 3,877 ms 接手；token 1 → 2，续写 1、2 |
| KILL CONNECTION，写入进程仍在 | 两个会话的旧句柄均报 SessionOwnershipLostError；47 ms 接手 | 两个旧句柄均报同一错误；3,034 ms 接手，旧句柄也不能写接管后的 seq 2 |
| SIGSTOP 后恢复原进程 | 等了 3,137 ms，竞争者仍拿不到锁；SIGCONT 后原进程能写 seq 1 | 2,960 ms 时竞争者取得 token 2 并写 seq 1；恢复的旧进程尝试空闲 seq 2 被 fencing 拒绝，竞争者成功追加 |
| 重复 seq、跳号 | 两种输入均回滚；最终序列连续 | 两种输入均回滚；最终序列连续 |

耗时从主管发出故障到竞争者取得写权，用单调时钟测量，竞争者每 25 ms 再试一次。暂停用例向写入进程发送 SIGSTOP；确认接管或拒绝后才发送 SIGCONT。租期从上一次成功写入起算，故障发生在那之后；轮询和进程调度也计入观测时间。数字来自共享机器上的一次运行。

## 为什么选择租约

建议 ai-cs 优先实现**租约行加 fencing token**。客服会话需要在原进程卡住但 TCP 连接仍存活时恢复服务。命名锁会一直等待旧连接释放；租约允许新进程在过期后接手，旧进程恢复时也无法追加。代价是 MySQL 的行更新、续租和至少一个租期的故障等待。若业务接受“先断开原连接才能接管”，命名锁实现更短。

- **GET_LOCK** 用 `fairdrop_spike/<session>` 为锁名，`GET_LOCK(name, 0)` 无等待地竞争。一条专用连接承载该进程的所有命名锁，并在同一物理连接上追加。每次更新校验 `IS_USED_LOCK(name) = CONNECTION_ID()`。连接失效要作废其全部句柄。若另外借池连接写，先查锁、再插入是两次操作，中间丢锁时会产生旧写入方继续提交的窗口；本例把检查、游标和事件写在持锁连接的事务里。
- **租约** 将 fence 和微秒级 expires_at 留在会话行。以 MySQL 的 `NOW(6)` 判过期，竞争者条件更新并递增 fence；续租沿用当前值。每次 append 先锁定会话行，再用新的 SQL 语句检查 `fence = ? AND expires_at > NOW(6)`，让等行锁的时间不会延长写权。试验租期 3 秒，成功 append 同时续租。真实后端还要安排空闲时的主动续租；旧句柄一旦失权只能关闭、重新打开。
- **断线语义**：租约本身只依赖数据库里的时间和 token。为了覆盖要求的连接失权路径，试验中的句柄绑定当前连接生命周期，致命错误或 end 让它永久抛上游 `SessionOwnershipLostError`。切断连接不会立即清空数据库中的租约，竞争者仍须等过期。未来把 append 搬到连接池时，不能让重连隐式恢复已经失权的句柄。
- **追加** 从 seq 0 开始，`(session_id, seq)` 主键防重复；`next_seq`、所有权校验和插入共用一个 InnoDB 事务。重复 seq 0 或跳到 seq 2，都要回滚游标更新。旧写入方在接管后尝试下一个合法且空闲的 seq，以区分 fencing 拒绝和主键冲突。脚本最后按 seq 检查每行的 writer PID 和 fence。

最小实现见 [writer.mjs](writer.mjs)，进程屏障、信号、数据库断言和清理见 [smoke.mjs](smoke.mjs)。上游约定见[写句柄错误类型](https://github.com/deepseek-ai/deepseek-harness/blob/dsh-v0.2.2-rc.5/packages/session/session-persistence/src/errors.ts)。

## DSH_HOME 插件依赖

**可以 import。** 锁定 `mysql2@3.26.0`，将本子目录按 lockfile 安装的依赖复制到全新的 `DSH_HOME/node_modules`。临时 home 外没有祖先 node_modules。真正的 `dsh --profile acp` 初始化时，通过 Cordis patch 加载 home 下的 [probe.mjs](probe.mjs)；插件执行 `import mysql from 'mysql2/promise'`，用 `mysql.format` 生成 `SELECT 7 AS probe`。主管核对 ACP v1 响应、插件执行标记，以及解析出的真实包路径位于该 home 内。这个插件验证模块加载，不执行 SQL。

## 复现和输出

从仓库根目录运行。需要已有的 FairDrop MySQL、Node 24.9+ 和 `spikes/dsh` 的锁定 dsh 依赖。运行器从指定容器取得映射到回环的端口和连接凭据，连接串及密码均不输出。每个用例只向自己的子进程发信号，`KILL CONNECTION` 的 ID 由该用例自己的子进程通过 IPC 返回。

```sh
npm ci --prefix spikes/dsh/mysql-lock --registry=https://registry.npmjs.org --ignore-scripts --no-audit --no-fund
bench/with-compose-lock.sh spikes/dsh/mysql-lock/run.sh
```

2026-11-30 本地输出：

```text
DSH_HOME import mysql2/promise: ACP v1; plugin formatted SELECT 7 AS probe
named kill oneWinner=true observedMs=44 token=0->0 seq=0,1,2 final=successor
named socket oneWinner=true observedMs=47 token=0->0 seq=0,1,2 final=successor
named pause oneWinner=true observedMs=3137 token=0->0 seq=0,1 final=original
lease kill oneWinner=true observedMs=3877 token=1->2 seq=0,1,2 final=successor
lease socket oneWinner=true observedMs=3034 token=1->2 seq=0,1,2 final=successor
lease pause oneWinner=true observedMs=2960 token=1->2 seq=0,1,2 final=successor
cleanup: fairdrop_spike absent
```
