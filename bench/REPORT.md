# 第 3 章压测和 Redis 切主演练报告

测试日期 2026-11-28。

本文的数字都来自 `bench/results/<结果目录>/` 下的原始结果（`summary.json`、`failover.json`、`lost-users.csv`、`monitor.csv`、`app-log-counts.tsv`、`leak-check/result.txt`）。`python3 -I bench/summarize.py` 可以重新生成第 3、4 节的表。延迟单位是 ms；QPS 只算主轮。少数几个数字的原始记录不在 git 里，就地注明了出处。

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

## 5. 结论

1. 在这台机器上，BROKER_CONFIRM 用 20% 左右的吞吐和更长的尾延迟（并发 200 时 P99 多 123.4ms），换来 Redis 主节点带着没复制的数据宕机时一人不丢。
2. 对照组（原版点评的做法）在同样的切主条件下，3 次分别有 20、113、23 人看到了"登记成功"，名单里却没有他们。
3. 两种模式在不切主时都正确：6 轮压测 60 万次登记，没有错误、没有 202，截止后库里每轮正好 10 万行。
4. 开抽前检查在截止后 15.1–15.3 秒 ready，主要就是 15 秒静置期。

## 6. 测试的局限

- **QPS 受宿主机 CPU 限制**：应用、压测客户端和容器虚拟机挤在同一台笔记本上，CPU 都在 94%–97%。这些数只能用来比较两种模式，不能当作中间件的容量。
- **没测出积压排空时间**：消费端一直跟得上，没有产生要排空的积压。
- **演练只测了一种组合**：复制延迟 1000ms、主轮第 20 秒（预演第 5 秒）。旧主没有重新加回成为从节点，也没有 Sentinel，切主是脚本手动做的。
- **断开复制链路的方式**：是禁用 Toxiproxy 代理，不是真实的网络分区或主机宕机。
- **没覆盖"丢了去重位以后换款式"**：演练里每人只登记一次。README 风险清单里那条"丢位后提交另一款会拿到 200"还没修。
- **RabbitMQ 是单节点 classic 队列**：确认只说明这一个节点写了盘。

## 7. 不计入结果的运行

**下面这些结果目录保留了，只是不计入结果**：
- 各套的冒烟：`*-smoke`、`*-low-smoke`。
- 各套的预热：`*-warmup`、`*-low-warmup`。
- 各次演练前的预热：`*-drill-*-warmup`，BROKER_CONFIRM 为 1035–1137 QPS，REDIS_STREAM 为 1298–1341 QPS。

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
python3 -I bench/summarize.py
docker compose -p fairdrop down
```

- `run-load-suite.sh` 会覆盖同名的结果目录；`drill.sh` 遇到已经存在的结果目录就不跑，要换一个后缀。
- 这些脚本会重建 `fairdrop_bench`、清空 Redis db 2、改 Toxiproxy、kill Redis 主节点，只能在本机开发环境上跑。

## 9. 简历写法示例（数字都对得上上面的表）

- 用 Toxiproxy 给 Redis 复制链路加 1 秒延迟，在 10 万人登记压测的第 20 秒隔离并 kill 主节点，两种方案各做 3 次：对照组每次 20–113 人提示成功却不在名单里，broker 确认方案 3 次都是 0。
- 登记接口改成 RabbitMQ publisher confirm 之后才返回成功：并发 200 时 1462 QPS、P99 489.5ms，截止后库里正好 10 万行；代价是吞吐比对照组的 1861 QPS 低 21.4%，P99 多 123.4ms。
- 用 JDK 写了一个压测和对账程序：10 万个不同用户闭环压测，截止后和 MySQL 逐人对账；6 轮共 60 万次登记没有一个错误，调截止接口后约 0.2 秒（159–201ms）库里就是 10 万行。
