# 第 3 章压测和 Redis 切主演练报告

测试日期 2026-11-28；4.5 节「丢位后换款式」是 2026-11-29 补测的。

本文的数字都来自 `bench/results/<结果目录>/` 下的原始结果（`summary.json`、`failover.json`、`lost-users.csv`、`monitor.csv`、`app-log-counts.tsv`、`leak-check/result.txt`；4.5 节还有 `build.txt`、`windows.json`、`sku-mismatch.csv`、`verify-mode.log`、`info-cost/result.txt`）。`python3 -I bench/summarize.py` 可以重新生成第 3、4 节的表。延迟单位是 ms；QPS 只算主轮。少数几个数字的原始记录不在 git 里，就地注明了出处。

## 1. 测试环境

**宿主机**
- Apple M1 Pro，10 核（8 性能核 + 2 能效核），16GB 内存，macOS 26.4.1。
- 应用和压测客户端都跑在宿主机上。

**容器虚拟机**
- Colima 0.10.3（Lima 2.1.4），4 vCPU、6GiB（`docker info` 显示 5.77GiB）。
- Ubuntu 24.04.4，内核 6.8.0，Docker Engine 29.5.2。
- 端口转发经过 limactl 和 ssh。
- 同一台虚拟机里还有 4 个无关的容器在跑。

**软件版本**

| 组件 | 版本 |
|---|---|
| JDK | OpenJDK 21.0.11（Homebrew） |
| Maven | 3.9.16 |
| Spring Boot | 3.5.16（spring-core 6.2.19，Tomcat 10.1.55） |
| Redis 客户端 | Lettuce 6.6.0，Spring Data Redis 3.5.13 |
| RabbitMQ 客户端 | Spring AMQP / spring-rabbit 3.2.12，amqp-client 5.25.0 |
| 持久层 | MyBatis-Plus 3.5.18.1，MyBatis 3.5.19，mybatis-spring 3.0.6 |
| 连接池和驱动 | HikariCP 6.3.3，MySQL Connector/J 9.7.0 |
| MySQL | 8.4.13 |
| Redis | 7.4.12，一主一从，复制走 Toxiproxy |
| RabbitMQ | 4.3.6-management（Erlang/OTP 27），单节点 classic 队列 |
| Toxiproxy | 2.13.0 |

**中间件设置**
- MySQL：`innodb_flush_log_at_trx_commit=1`，`sync_binlog=1`，开 binlog，buffer pool 256MB。
- Redis：AOF，`appendfsync everysec`。

**应用**
- `java -Xms2g -Xmx2g -jar target/fairdrop-0.1.0-SNAPSHOT.jar --spring.profiles.active=dev,bench`。
- 除了 bench profile 里的库名、Redis db 和队列名，应用配置都用默认值，其中截止后的静置期 `settle-after-close` 是 15 秒。
- 应用经 Toxiproxy 连 Redis 和 RabbitMQ。

**压测客户端**
- `bench/LoadGen.java`，只用 JDK，`java --source 17` 直接运行。
- 闭环压测：N 个并发 worker，每个收到响应后马上发下一个请求。

## 2. 压测数据准备（只用于压测）

- `bench` profile 必须和 `dev` 一起开，单独开会启动失败。
- 启动时 `BenchSeeder` 批量插入 10 万个已实名的用户（手机号 `170%08d`，实名哈希是假的），并用 Redis pipeline 给每人签一个 token，写到 `bench/out/tokens.csv`（不进 git）。
- 14 次启动，每次准备 10 万人加 token 用时 5.8–6.7 秒。出处是 `bench/out/app-*.log` 里 `BenchSeeder` 的「压测初始化完成」那一行，这些日志不进 git。
- 管理员 token 写到 `bench/out/admin.token`，压测客户端用它调 `/api/admin/bench/drops` 建发售、提前截止。
- 数据和开发环境分开：库 `fairdrop_bench`、Redis db 2、名字带 `.bench` 的队列。
- `bench/prepare.sh` 会重建 `fairdrop_bench`、清空 Redis db 2、删掉 `.bench` 队列，只能在本机开发环境上跑。

## 3. 登记压测

### 3.1 测试方法

每档并发跑一轮，每轮按下面的顺序：

1. 建一场新发售（登记窗口现在开、2 小时后关，两个款式）。
2. 10 万个不同用户各提交一次登记。
3. 有 202 的话，等 3.5 秒后重试，最多 3 轮（实际一次都没用上）。
4. 调接口把截止时间设成「Redis 现在 + 1 秒」。
5. 每 250ms 查一次开抽前检查，直到 ready。
6. 用 `docker exec` 直接查 MySQL 对账。

主轮期间每秒记一次库里行数、XLEN 和队列深度。每套压测之前先跑冒烟（1000 人、并发 50，要求全部 200、库里正好 1000 行）和预热（2 万人、并发 200），这两次不计入结果。

### 3.2 主轮结果（每轮 10 万人）

| 模式 | 并发 | 用时 s | QPS | P50 | P95 | P99 | 最大 | 错误率 | 202 |
|---|---|---|---|---|---|---|---|---|---|
| BROKER_CONFIRM | 50 | 62.2 | 1608 | 27.8 | 53.6 | 86.8 | 212.8 | 0.00% | 0 |
| BROKER_CONFIRM | 200 | 68.4 | 1462 | 110.6 | 332.2 | 489.5 | 1137.6 | 0.00% | 0 |
| BROKER_CONFIRM | 500 | 66.44 | 1505 | 303.5 | 566.2 | 830.5 | 1977.4 | 0.00% | 0 |
| REDIS_STREAM | 50 | 53.73 | 1861 | 23.2 | 52.3 | 83.2 | 233.3 | 0.00% | 0 |
| REDIS_STREAM | 200 | 53.74 | 1861 | 89.3 | 254.7 | 366.1 | 918.1 | 0.00% | 0 |
| REDIS_STREAM | 500 | 53.08 | 1884 | 246.4 | 418.4 | 542.1 | 1091.3 | 0.00% | 0 |

BROKER_CONFIRM 和对照组相比（由上表算出）：

| 并发 | 吞吐 | P99 |
|---|---|---|
| 50 | 低 13.6% | 多 3.6ms |
| 200 | 低 21.4% | 多 123.4ms |
| 500 | 低 20.1% | 多 288.4ms |

结果目录：
- BROKER_CONFIRM：`broker-confirm-low-c50`、`broker-confirm-c200`、`broker-confirm-c500`。
- REDIS_STREAM：`redis-stream-low-c50`、`redis-stream-c200`、`redis-stream-c500`。

### 3.3 截止后

| 模式 | 并发 | 主轮期间「已回 200 − 库里行数」峰值 | 主轮期间 XLEN 峰值 | 调截止接口后第一次查询时库里行数 | 最后一个响应到这次查询 | ready（距截止，Redis 时钟） | 最终行数 |
|---|---|---|---|---|---|---|---|
| BROKER_CONFIRM | 50 | 449 | — | 100000 | 159ms | 15306ms | 100000 |
| BROKER_CONFIRM | 200 | 598 | — | 100000 | 164ms | 15277ms | 100000 |
| BROKER_CONFIRM | 500 | 300 | — | 100000 | 180ms | 15317ms | 100000 |
| REDIS_STREAM | 50 | 82 | 141 | 100000 | 192ms | 15097ms | 100000 |
| REDIS_STREAM | 200 | 373 | 681 | 100000 | 182ms | 15146ms | 100000 |
| REDIS_STREAM | 500 | 218 | 700 | 100000 | 201ms | 15230ms | 100000 |

- 6 轮最终都正好 100000 行，和收到 200 的人一一对上。
- 调截止接口后的第一次查询，离最后一个响应 159–201ms。这时按 Redis 时钟离截止还有 974–979ms（`afterClose.dbFinalReachedRedisMsAfterClosesAt`），库里已经是 100000 行。
- BROKER_CONFIRM 的队列统计在截止后 0.6–1.9 秒归零（`afterClose.queuesEmptyRedisMsAfterClosesAt`：626、1893、1617ms）。管理 API 的统计本身就晚几秒，这个数只说明统计什么时候刷新到 0。
- 开抽前检查在截止后 15.1–15.3 秒变成 ready，基本就是 15 秒静置期，消费端没有额外拖慢。
- 在这个吞吐下消费端一直跟得上，所以"截止后积压多久排空"没测出有意义的数字。

### 3.4 CPU

| 模式 | 并发 | 宿主机 CPU 平均 | 应用 JVM 平均核数 | LoadGen 平均核数 | 容器 CPU（docker stats，100% = 1 核） |
|---|---|---|---|---|---|
| BROKER_CONFIRM | 50 | 96% | 2.21 | 0.54 | rabbitmq 67%、mysql 56%、toxiproxy 27%、redis-master 16%、redis-replica 15% |
| BROKER_CONFIRM | 200 | 97% | 2.11 | 0.54 | rabbitmq 67%、mysql 54%、toxiproxy 27%、redis-master 17%、redis-replica 10% |
| BROKER_CONFIRM | 500 | 95% | 2.04 | 0.65 | rabbitmq 68%、mysql 56%、toxiproxy 28%、redis-master 17%、redis-replica 10% |
| REDIS_STREAM | 50 | 96% | 2.11 | 0.62 | mysql 70%、rabbitmq 28%、toxiproxy 25%、redis-master 21%、redis-replica 15% |
| REDIS_STREAM | 200 | 95% | 2.12 | 0.70 | mysql 65%、toxiproxy 26%、redis-master 20%、redis-replica 15%、rabbitmq 2% |
| REDIS_STREAM | 500 | 94% | 2.05 | 0.84 | mysql 62%、toxiproxy 25%、redis-master 19%、redis-replica 11%、rabbitmq 3% |

- 所有档位宿主机 CPU 都在 94%–97%，所以 QPS 是这台笔记本加容器虚拟机的上限，不是 MySQL、Redis 或 RabbitMQ 的上限。这也是并发从 50 加到 500 时 QPS 基本不变、只有延迟变长的原因。
- 调脚本时有一次探索性运行用 `top` 看过进程 CPU：除了应用和 LoadGen，虚拟化、limactl、ssh（端口转发）也占了不少。那次的结果目录和截图都没有保留，具体数字不引用。
- `redis-stream-low-c50` 那轮 RabbitMQ 有 28% 的 CPU，原因没查明。对照组不经过 RabbitMQ。

## 4. Redis 切主演练

### 4.1 为什么先断开复制链路

`bench/leak-check.sh` 实测（复制链路加 3000ms 延迟，结果在 `bench/results/leak-check/result.txt`）：
- 写一个标记后 337ms 内 kill 主节点，6 秒后从节点上**有**这个标记。压在 Toxiproxy 延迟里的数据在主节点死后照样送到了。
- 写标记后 288ms 内禁用复制代理，6 秒后从节点上**没有**这个标记。

所以只 kill 主节点，延迟窗口里的数据不会丢。要模拟"主节点死时还有没复制出去的写"，必须先断开复制链路。这和最初计划的"延迟 → kill → REPLICAOF NO ONE → 切代理"顺序不一样，是有意改的。

### 4.2 演练步骤

`bench/drill.sh <模式> 1000 20 200 100000 runN`，按脚本里的顺序：

1. 恢复拓扑（`bench/restore-redis.sh`、重置 Toxiproxy），`bench/prepare.sh` 清出干净的压测数据，起应用。
2. 预热 2 万人、并发 200（单独一场发售）。
3. 等主从 db 2 的 key 数一致，并抽一个 token 确认从节点上有。
4. 给复制代理 `redis-replication` 加 1000ms 的 latency 毒性，等 2 秒。
5. 主轮：10 万人、并发 200。先等登记窗口的 key 出现在从节点上，同时每 50ms 写一次心跳，测复制延迟。
6. 主轮第 20 秒切主：
   1. 禁用 `redis-app`（应用连不上旧主）；
   2. 禁用 `redis-replication`（复制链路断开，这一刻记作"隔离"）；
   3. 直接连旧主拍快照（去重位数、首次受理记录数、心跳、XLEN、消费组状态）；
   4. `docker kill fairdrop-redis-master-1`；
   5. 从节点 `REPLICAOF NO ONE`；
   6. 对新主拍快照；
   7. `redis-app` 改指向 `redis-replica:6379` 并启用。
7. 主轮跑完，截止，等开抽前检查 ready，和 MySQL 逐人对账。
8. 停应用，用 `bench/restore-redis.sh` 恢复拓扑。

实测时间（`failover.json` 的 `steps`）：
- 隔离发生在主轮第 20016–20059ms；预演在第 5019ms。
- `docker kill` 在第 20036–20092ms 发出，用时 194.0–244.4ms；预演在第 5040ms 发出，用时 232.1ms。
- 从禁用 `redis-app` 到 `redis-app` 指向新主，全程 235.1–326.4ms。

### 4.3 结果

| 模式 | 第几次 | 隔离时刻（主轮第几 ms） | 复制延迟实测 P50 | 心跳差 | 新主上少的去重位 | 旧主 Stream 未投递 / 待确认 | 告诉了成功 | 库里行数 | **告诉了成功却不在名单里** | ready（距截止） | 主轮 QPS |
|---|---|---|---|---|---|---|---|---|---|---|---|
| BROKER_CONFIRM | 1 | 20024 | 1034ms | 1004ms | 1548 | 0 / 0 | 100000 | 100000 | **0** | 15245ms | 1654 |
| BROKER_CONFIRM | 2 | 20059 | 1028ms | 929ms | 1281 | 0 / 0 | 100000 | 100000 | **0** | 15176ms | 1616 |
| BROKER_CONFIRM | 3 | 20049 | 1013ms | 891ms | 1657 | 0 / 0 | 100000 | 100000 | **0** | 15253ms | 1569 |
| REDIS_STREAM | 1 | 20028 | 1033ms | 947ms | 1619 | 20 / 128 | 100000 | 99980 | **20** | 15139ms | 1893 |
| REDIS_STREAM | 2 | 20027 | 1036ms | 983ms | 2001 | 113 / 218 | 100000 | 99887 | **113** | 15035ms | 1919 |
| REDIS_STREAM | 3 | 20016 | 1010ms | 952ms | 1933 | 23 / 384 | 100000 | 99977 | **23** | 15163ms | 1863 |
| REDIS_STREAM | 预演（2 万人、第 5 秒切主） | 5019 | 1043ms | 994ms | 1686 | 312 / 38 | 20000 | 19688 | **312** | 23154ms | 1649 |

其他观察：
- 所有演练主轮的请求都返回了 200，没有错误，也没有 202，不需要重试。
- 每次演练的应用日志里，Lettuce 各有一次 Reconnecting 和一次 Reconnected。切主期间的命令看起来是等重连后才发出去的，但这只是推断，没有验证。
- 对照组主轮 XLEN 峰值：3 次分别是 648、814、777，预演 510。
- 对照组第 2、3 次和预演的应用日志里各有一次"从别的 Stream 消费者接手"。
- 预演过了 23.2 秒才 ready：新主上留着一些旧的待确认条目，要等 `claim-idle`（30 秒）到了才被接手。

结果目录：`broker-confirm-drill-run1..3`、`redis-stream-drill-run1..3`、`redis-stream-drill-rehearsal`。每个目录里有 `failover.json`（每一步的时间和快照）、`lag.csv`、`lost-users.csv`、`app-log-counts.tsv`。

### 4.4 怎么理解

- **对照组丢的人数，每次都正好等于切主那一刻旧主上 Stream 还没投递给消费者的条数**（20、113、23；预演 312）。已经被消费者读走的条目照常落了库，丢的是还留在旧主上、没复制出去的那部分。
- 丢的人都是在隔离前 8–60ms 内拿到 200 的（预演是 8–185ms，`lost-users.csv` 的 `endMsSinceMasterIsolated`）。
- 对照组新主上少了 1619–2001 个去重位，这些人都有风险，实际丢多少取决于消费者落后多少。消费者落后越多，丢得越多：预演的 Stream 积压更多，丢了 312 人。
- BROKER_CONFIRM 新主上同样少了 1281–1657 个去重位，量级和"QPS × 心跳差"接近。但它只有在 RabbitMQ 确认收下持久化消息之后才回 200，名单的来源在 RabbitMQ 和 MySQL 里，3 次都是一人不丢。
- 预期是"对照组丢的人数大于 0，BROKER_CONFIRM 等于 0"，6 次正式演练都是这个结果。

### 4.5 丢位后换款式（2026-11-29）

4.3 的演练里每人只登记一次。README 风险清单里原来有一条「Redis 丢了去重位和首次受理记录时，换款式又能拿到 200」，那次没有覆盖。这一节先在修复前的代码上把它测出来，再测修复后的代码（核对模式，见 [docs/design.md 的「一次登记怎么走」](../docs/design.md#一次登记怎么走)里「切主之后：核对模式」那一条）。

**做法**：`bench/drill.sh BROKER_CONFIRM 1000 20 200 100000 <后缀> --sku-switch`，复制延迟、切主时刻、并发、人数和 4.2 一样。多出来的步骤：

1. 隔离后从旧主、提升后从新主各取一份这场发售的去重 BitMap，逐位比对，找出旧主上有、新主上没有的人；
2. 代理切到新主之后，马上让这些人提交发售的第二个款式（并发 50），和主轮同时跑。这一轮不重试，不计入主轮的请求数；
3. 对账时多查 `sku_id`：凡是回了 200 的响应，回显的款式都要和库里最终的款式一样。不一样的人数记为「回了 200、款式和库里不一样」，明细在 `sku-mismatch.csv`。

每个结果目录里另有：

- `build.txt`：这次用的提交、`src/main` 有没有未提交的改动、jar 的 sha256；
- `windows.json`：主轮按隔离那一刻切成前后两段的 QPS、延迟，以及最后一个人第一次拿到 200 是主轮开始后多久（`bench/failover_windows.py` 从 `requests.csv` 算出来，`requests.csv` 太大不进 git）；
- `verify-mode.log`：应用日志里核对模式进入、退出的那几行。

**环境**：和第 1 节一样，只有一点不同：这几次演练时宿主机上还有别的程序在跑，不是这个项目的（`top` 里看到过别的会话的 codex、python 脚本，以及 XProtect 扫描）。`uptime` 的 load average 记在 after1–after3 和对照组目录的 `host-load.txt` 里。它把演练自己的线程也算进去了（应用和压测客户端各约 200 个并发），只能当参考；不过应用停着的时候也看到过差得很远的两个数：02:17 是 22.81，02:33 是 221.32。同一个 jar、同样的条件，after3 的隔离前 QPS 只有 416，after1、after2 是 937、944。所以**几次之间的绝对 QPS 不能比**，同一次里隔离前后的比值也会受影响。

| 结果目录 | 代码 | 新主上少的去重位 | 换款式的人 | 换款式那一轮的响应 | 主轮响应 | 主轮 QPS：隔离前 / 隔离后 | 隔离后 P99 | 所有人都拿到 200（距主轮开始） | 告诉了成功 | 库里行数 | **回了 200、款式和库里不一样** |
|---|---|---|---|---|---|---|---|---|---|---|---|
| broker-confirm-drill-skuswitch-before1 | 533487e | 1795 | 1795 | 200:REGISTERED 1795 | 200:REGISTERED 100000 | 1472 / 1601 | 442.7 ms | 64.1 秒 | 100000 | 100000 | **1795** |
| broker-confirm-drill-skuswitch-run1 | 084ac78 | 1387 | 1387 | 409:REGISTRATION_SKU_LOCKED 1387 | 202:PROCESSING 72989、200:REGISTERED 27011 | 1348 / 1054 | 657.5 ms | 153.7 秒 | 100000 | 100000 | **0** |
| broker-confirm-drill-skuswitch-after1 | 7898450 | 1082 | 1082 | 202:PROCESSING 1082 | 202:PROCESSING 81182、200:REGISTERED 18818 | 937 / 1004 | 827.7 ms | 186.4 秒 | 100000 | 100000 | **0** |
| broker-confirm-drill-skuswitch-after2 | 7898450 | 582 | 582 | 202:PROCESSING 581、409:REGISTRATION_SKU_LOCKED 1 | 202:PROCESSING 81045、200:REGISTERED 18955 | 944 / 453 | 2166.1 ms | 332.0 秒 | 100000 | 100000 | **0** |
| broker-confirm-drill-skuswitch-after3 | cd861c7 | 353 | 353 | 202:PROCESSING 352、409:REGISTRATION_SKU_LOCKED 1 | 202:PROCESSING 91650、200:REGISTERED 8350 | 416 / 438 | 2213.1 ms | 358.4 秒 | 100000 | 100000 | **0** |
| redis-stream-drill-skuswitch-run1 | 254acb1 | 313 | 313 | 200:REGISTERED 313 | 200:REGISTERED 100000 | 946 / 465 | 1789.5 ms | 194.1 秒 | 100000 | 100000 | **313** |

（`python3 -I bench/summarize.py` 的「切主演练：丢位后换款式」表。「代码」是 `build.txt` 里的提交：after3 和对照组写的是 cd861c7、254acb1，它们只比 7898450 多了结果文件和 `bench/info-cost.sh`，`src` 一样，jar 的 sha256 和 after1、after2 相同。复制延迟实测 P50 是 1026–1051ms，隔离都在主轮第 20026–20087ms，见各目录 `summary.json` 的 `failover`。）

`run1` 用的是修复的第一版（084ac78）：核对模式下的新登记也先查一次库。它的隔离后 QPS 掉得明显，去掉这次查库（7898450）之后又跑了 after1–after3，「修复后三次」指的是这三次。

**怎么理解**：

- **修复前**：新主上少了 1795 个去重位，这 1795 人提交另一个款式，全部回了 200「登记成功」、回显的是新款式，库里留下的都是第一次的款式。这些请求在隔离后 314.5ms 开始，用了 6201ms。
- **修复后**：after1–after3 三次都是 0，告诉了成功和库里行数都是 100000。丢了位的人分别是 1082、582、353；换款式时几乎都是 202，after2、after3 各有 1 人 409：他主轮那次请求在切主后又在新主上执行了一次（库里的受理时间晚于进入核对模式），去重位在新主上已经有了。run1 也是 0。
- **演练分不出「只给新登记查库」和核对模式**。run1 里 1387 个换款式的人全部是 409，说明他们换款式时，第一条都已经落库了：换款式从隔离后约 380ms 开始，这台机器上消费端一直跟得上。第一条还在队列里排着的情况，只有集成测试覆盖（`RegistrationFailoverSkuIntegrationTest` 停掉消费者造出来的）。after1–after3 换款式的人全是 202，因为最终版核对模式下的新登记不查库。
- **代价在「告诉成功」这一步**。核对模式从切主后的第一次登记开始，到主轮结束、队列排空之后才退出：run1、after1–after3 分别持续了 81.0、93.1、198.7、229.4 秒，都在主轮结束后 13.4–22.4 秒退出（`verify-mode.log` 两行的时间，和 `summary.json` 的主轮用时对照）。这期间新登记都是 202，补登一轮后全部变成 200「已登记」。最后一个人第一次拿到 200，修复前就是主轮结束的时候（主轮开始后 64.1 秒），修复后是主轮结束后 85.5、133.1、129.3 秒（after1–after3；run1 是 64.5 秒），也就是等过冷却、补登一轮的时间。
- **吞吐**：同一次里隔离后比隔离前，修复前是 1472 → 1601 QPS（1.09 倍）；run1 是 1348 → 1054（0.78 倍）；after1–after3 是 937 → 1004（1.07）、944 → 453（0.48）、416 → 438（1.05）。run1 多出来的只有「核对模式下新登记查一次库」，去掉之后 after1、after3 的比值回到了修复前的水平。after2 隔离后那一段慢了一半，原因没查清：同一个 jar、同样的条件，after1、after3 没有这样；after2 结束时 5 分钟 load average 是 154（after1 结束时 63），其中有多少是别的程序分不开。不能算到核对模式头上，也不能排除，照实列出。
- **退出时按库重建了 10 万人**（`verify-mode.log`），退出之后的补登都是 200「已登记」，截止后开抽前检查照常在 15 秒多 ready（15043–15283ms）。
- **对照组不改，测一次看它是什么样**（`redis-stream-drill-skuswitch-run1`，同一个 jar，对照组的脚本不进核对模式）：新主上少了 313 个去重位，换款式的 313 人全部 200，313 人都有一个和库里不一样的 200。其中 261 人是换款式那次（告诉 B，库里 A）；另外 52 人是主轮那次（告诉 A，库里 B）：他们的 A 在隔离时还留在旧主的 Stream 里没投递（隔离时消费组的 lag 正好是 52），跟着旧主丢了，换款式的 B 落了库。不换款式的话，这 52 人就是 4.3 节那种「告诉了成功却不在名单里」。
- **对照组那次隔离后也慢了一半**（946 → 465，0.49 倍），它没有核对模式。所以 after2 的 0.48 倍不能拿来说明核对模式的代价。

**不切主时的代价**：把修复前（533487e 的 `src/main`）和修复后（e942b19）的 jar 在同一台机器上背靠背各跑一套 `bench/run-load-suite.sh BROKER_CONFIRM 200`（冒烟 → 预热 → 10 万人并发 200），跑了两对，第二对把顺序反过来。每个目录的 `build.txt` 记了提交、jar 的 sha256，以及整套开始前、结束后的 `uptime`。

| 结果目录 | 代码 | 顺序 | QPS | P50 / P99 | 应用平均占用核数 | 每个请求的应用 CPU 时间 | 宿主机 CPU | 整套开始前 / 结束后的 1 分钟 load average |
|---|---|---|---|---|---|---|---|---|
| broker-confirm-ab-before-c200 | 修复前 | 第一对第 1 套 | 1267 | 124.6 / 580.4 ms | 1.85 | 1.46 ms | 98.1% | 153.05 / 45.42 |
| broker-confirm-ab-after-c200 | 修复后 | 第一对第 2 套 | 1028 | 148.7 / 769.2 ms | 1.58 | 1.54 ms | 98.8% | 42.26 / 129.42 |
| broker-confirm-ab2-after-c200 | 修复后 | 第二对第 1 套 | 1147 | 135.7 / 651.8 ms | 1.71 | 1.49 ms | 98.4% | 62.73 / 75.78 |
| broker-confirm-ab2-before-c200 | 修复前 | 第二对第 2 套 | 359 | 402.2 / 2603.6 ms | 0.67 | 1.86 ms | 99.5% | 81.35 / 210.19 |

（每个请求的应用 CPU 时间是 `cpu.appAvgCores` × 主轮秒数 ÷ 10 万。2026-11-28 的 `broker-confirm-c200` 按同样算法是 1.44 ms。`python3 -I bench/summarize.py` 的「不切主：修复前后背靠背」两张表是同样的数，外加各容器的 CPU。）

- 四次对账都是 10 万行，告诉了成功却不在库里 0 人，款式和库里不一样 0 人，开抽前检查在截止后 15.1–15.2 秒 ready。ab2-before 那次最挤：主轮用了 278 秒，2 个请求超时、2 个 202，补登一轮后 4 人都是 200「已登记」。
- **两对的方向相反**：第一对修复后的 QPS 低了 19%，第二对修复前的 QPS 只有修复后的 31%。宿主机 CPU 四次都在 98%–99.5%，几分钟之间的波动比两版代码的差别大得多。**这台机器上测不出不切主时端到端的差别，也给不出上限。**
- 能说的有两点。一是应用这边没多干活：不切主时一次登记还是一次 `EVALSHA`，`RegistrationService` 只多判断一个布尔值，每个请求的应用 CPU 时间修复前 1.46、1.86 ms，修复后 1.54、1.49 ms（1.86 是最挤的那次）；redis-master 容器的平均 CPU 四次都是 16%–17%（`docker-stats.csv`），也看不出差别。二是 Redis 这边：脚本多调一次 `INFO server`、窗口多读两个字段。`bench/info-cost.sh` 单测脚本（`bench/results/info-cost/result.txt`，3 轮，不是端到端）：只有一条 `SETBIT` 的脚本每秒 67069–94162 次，先调一次 `INFO server` 的每秒 42230–48438 次；按每秒次数倒过来粗算，每次多 6.5–10.3 微秒的 Redis 主线程时间，每秒 1500 次登记时，Redis 主线程每秒约多忙 10–15 毫秒。测的时候宿主机也忙，只有 `SETBIT` 的那个三轮之间就差了 40%。
- 后台的 `RegistrationVerifyRecovery` 每 5 秒查一次库里没截止、或截止不到 5 分钟的已发布发售，每场读一次窗口的两个字段；不在核对模式时不查队列，也不读库里的登记。

**修复前的复现测试**：`RegistrationFailoverSkuIntegrationTest` 的 3 个测试只用修复前就有的接口和 Redis key。换回修复前的代码时，除了 `src/main`，还要把两个跟着改过的测试文件换回去，并删掉修复新加的文件，否则编译不过：

```bash
git checkout 533487e -- src/main src/test/java/com/fairdrop/registration/RegistrationWriterTest.java \
  src/test/resources/application-test.yml
rm src/main/java/com/fairdrop/registration/RegistrationVerifyRecovery.java \
  src/main/resources/lua/warm_window.lua src/main/resources/lua/verify_leave.lua \
  src/test/java/com/fairdrop/registration/RegistrationVerifyModeIntegrationTest.java
rm -rf target
mvn test -Dtest=RegistrationFailoverSkuIntegrationTest     # 3 个都失败
git checkout HEAD -- src && rm -rf target                  # 换回来（src 下不能有没提交的改动）
```

2026-11-29 按这个步骤跑的结果：3 个都失败，失败信息分别是

- 第一条还在排队时换款式：`[回了 200 200 {"status":"REGISTERED","message":"登记成功","dropId":1,"skuId":2,...}，库里却是款式 1]`；
- 第一条已经落库后换款式：`[回了 200 200 {"status":"REGISTERED","message":"登记成功","dropId":2,"skuId":4,...}，库里却是款式 3]`；
- 核对模式下的新用户：`expected: 202 but was: 200`。

换回修复后的代码，这 3 个和 `RegistrationVerifyModeIntegrationTest` 的 3 个都通过，全部 90 个测试通过。

## 5. 结论

1. 在这台机器上，BROKER_CONFIRM 用 20% 左右的吞吐和更长的尾延迟（并发 200 时 P99 多 123.4ms），换来 Redis 主节点带着没复制的数据宕机时一人不丢。
2. 对照组（原版点评的做法）在同样的切主条件下，3 次分别有 20、113、23 人看到了"登记成功"，名单里却没有他们。
3. 两种模式在不切主时都正确：6 轮压测 60 万次登记，没有错误、没有 202，截止后库里每轮正好 10 万行。
4. 开抽前检查在截止后 15.1–15.3 秒 ready，主要就是 15 秒静置期。
5. 丢位后换款式（4.5 节）：修复前 1795 人拿到了和库里不一样的 200；加了核对模式之后三次都是 0，代价是切主后到退出核对模式之前，新登记都回 202、要补登一轮。对照组不改，同样的演练是 313 人。

## 6. 测试的局限

- **QPS 受宿主机 CPU 限制**：应用、压测客户端和容器虚拟机挤在同一台笔记本上，CPU 都在 94%–97%。这些数只能用来比较两种模式，不能当作中间件的容量。
- **没测出积压排空时间**：消费端一直跟得上，没有产生要排空的积压。
- **演练只测了一种组合**：复制延迟 1000ms、主轮第 20 秒（预演第 5 秒）。旧主没有重新加回成为从节点，也没有 Sentinel，切主是脚本手动做的。
- **断开复制链路的方式**：是禁用 Toxiproxy 代理，不是真实的网络分区或主机宕机。
- **丢位后换款式在规模上只确认过「第一条已经落库」**：4.5 节 run1 里换款式的人全是 409，第一条都已经落库了；after1–after3 新登记不查库，从响应看不出来。第一条还在队列里排着的情况只有集成测试。
- **4.5 节几次演练时宿主机上还有别的负载**：几次之间的绝对 QPS 不能比，只比同一次里隔离前后的比值。
- **RabbitMQ 是单节点 classic 队列**：确认只说明这一个节点写了盘。

## 7. 不计入结果的运行

**下面这些结果目录保留了，只是不计入结果**：
- 各套的冒烟：`*-smoke`、`*-low-smoke`。
- 各套的预热：`*-warmup`、`*-low-warmup`。
- 各次演练前的预热：`*-drill-*-warmup`，BROKER_CONFIRM 为 1035–1137 QPS，REDIS_STREAM 为 1298–1341 QPS。4.5 节的 `*-drill-skuswitch-*-warmup` 不在这个范围里：before1 1113、run1 1034、after1–after3 884、726、529，对照组 659 QPS，宿主机上的别的负载在几次之间变化很大，这也是 4.5 节只比同一次里隔离前后比值的原因。
- 4.5 节不切主 A/B 的冒烟和预热：`broker-confirm-ab-{before,after}-{smoke,warmup}`、`broker-confirm-ab2-{after,before}-{smoke,warmup}`。

**`broker-confirm-drill-skuswitch-run1` 列在 4.5 节的表里，但不是最终的代码**：它是修复的第一版（084ac78，核对模式下新登记也查一次库），放进表里是为了说明为什么去掉了那次查库。

**调脚本时还有几次探索性运行**，都是 BROKER_CONFIRM，在 22:39–22:58 之间：冒烟 2 次（第一次应用进程号记错了）、预热 1 次、试跑 1 次（1.5 万人、并发 200，3.4 节说的 `top` 就是这次看的），以及一次因脚本错误中止、后来重跑的演练预演。这些结果目录已经删掉，数字不引用。

## 8. 复现

```bash
docker compose -p fairdrop up -d                                # 只有独立的 docker-compose 命令时，参数一样
mvn -q -DskipTests package
bench/run-load-suite.sh BROKER_CONFIRM                          # 冒烟 → 预热 → 并发 200 → 并发 500
bench/run-load-suite.sh REDIS_STREAM
bench/run-load-suite.sh BROKER_CONFIRM "50" broker-confirm-low  # 并发 50 那一档
bench/run-load-suite.sh REDIS_STREAM   "50" redis-stream-low
bench/leak-check.sh                                             # 只 kill 主节点会不会丢
bench/drill.sh BROKER_CONFIRM 1000 20 200 100000 run1           # 模式、复制延迟 ms、第几秒切主、并发、用户数、后缀
bench/drill.sh REDIS_STREAM   1000 20 200 100000 run1           # run2、run3 同理
bench/drill.sh REDIS_STREAM   1000 5 200 20000 rehearsal        # 预演
bench/drill.sh BROKER_CONFIRM 1000 20 200 100000 skuswitch-after1 --sku-switch   # 4.5 节：丢位后换款式
bench/drill.sh REDIS_STREAM   1000 20 200 100000 skuswitch-run1 --sku-switch
python3 -I bench/failover_windows.py bench/results/<演练结果目录>       # 隔离前后的 QPS，drill.sh 已经自动跑过
bench/info-cost.sh                                              # 4.5 节：脚本多调一次 INFO server 的开销
python3 -I bench/summarize.py
docker compose -p fairdrop down
```

- `run-load-suite.sh` 会覆盖同名的结果目录；`drill.sh` 遇到已经存在的结果目录就不跑，要换一个后缀。
- 这些脚本会重建 `fairdrop_bench`、清空 Redis db 2、改 Toxiproxy、kill Redis 主节点，只能在本机开发环境上跑。

## 9. 简历写法示例（数字都对得上上面的表）

- 用 Toxiproxy 给 Redis 复制链路加 1 秒延迟，在 10 万人登记压测的第 20 秒隔离并 kill 主节点，两种方案各做 3 次：对照组每次 20–113 人提示成功却不在名单里，broker 确认方案 3 次都是 0。
- 登记接口改成 RabbitMQ publisher confirm 之后才返回成功：并发 200 时 1462 QPS、P99 489.5ms，截止后库里正好 10 万行；代价是吞吐比对照组的 1861 QPS 低 21.4%，P99 多 123.4ms。
- 用 JDK 写了一个压测和对账程序：10 万个不同用户闭环压测，截止后和 MySQL 逐人对账；6 轮共 60 万次登记没有一个错误，调截止接口后约 0.2 秒（159–201ms）库里就是 10 万行。

## 怎么复跑

从仓库根目录执行 `make package`，再用 `bench/window.sh --window w1 --segment 1 --dry-run` 核对 A/A、三模式、半核对照和切主演练的顺序及预计用时。空闲时去掉 `--dry-run` 执行。同一窗口名可以续跑。完成后执行 `python3 -I bench/summarize.py --window w1`，从 INDEX.md 回查每个数的运行、文件和字段。复跑的数字随本次构建单独保存。[窗口参数与口径](../docs/benchmark.md#统一窗口怎么跑)
