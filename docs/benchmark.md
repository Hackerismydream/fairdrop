# 压测和切主演练

登记链路的压测和 Redis 切主演练：测试条件、结果、怎么复现。脚本和原始结果在 [`bench/`](../bench/)，完整的过程记录见 [bench/REPORT.md](../bench/REPORT.md)。下面的数字都是照抄原始结果，带着原来的测试条件。

## 压测和切主演练的结果

2026-11-28 在作者机器上测。条件：

- 宿主机 Apple M1 Pro 10 核 16GB；
- 中间件在 Colima 虚拟机里，4 vCPU、6GiB；
- 应用和压测客户端都跑在宿主机上（JDK 21，`-Xms2g -Xmx2g`），应用配置全部用默认值；
- 每轮 10 万个不同用户各登记一次。

原始结果在 `bench/results/<结果目录>/summary.json`，`python3 -I bench/summarize.py` 把它们打成表。

| 测什么 | BROKER_CONFIRM | REDIS_STREAM（对照组） |
|---|---|---|
| 并发 50：QPS / P99 | 1608 / 86.8ms | 1861 / 83.2ms |
| 并发 200：QPS / P99 | 1462 / 489.5ms | 1861 / 366.1ms |
| 并发 500：QPS / P99 | 1505 / 830.5ms | 1884 / 542.1ms |
| 错误率、202 | 都是 0 | 都是 0 |
| 截止后库里行数 | 每轮正好 100000 | 每轮正好 100000 |
| 截止后开抽前检查变成 ready | 15.3 秒左右（静置期 15 秒） | 15.1–15.2 秒 |
| 切主演练：告诉了成功却不在名单里（三次） | **0、0、0** | **20、113、23** |
| 切主演练：新主上少掉的去重位（三次） | 1548、1281、1657 | 1619、2001、1933 |
| 丢位后换款式：回了 200、款式和库里不一样（2026-11-29，换款式那一轮并发 50） | 修复前 **1795**；修复后三次 **0、0、0** | **313**（一次，不改） |

切主演练的条件：

- 复制链路加 1000ms 延迟（Toxiproxy latency 毒性，实测心跳延迟 P50 1010–1036ms）；
- 并发 200，主轮第 20 秒切主；
- 先禁用 `redis-app` 和 `redis-replication` 两个代理，把旧主隔离，再 `docker kill` 它，然后从节点 `REPLICAOF NO ONE`，最后把代理切到新主。

**为什么要先断开复制链路**：实测只 kill 主节点时，压在 Toxiproxy 延迟里的复制数据照样会送到从节点，延迟窗口不会丢数据（`bench/results/leak-check/result.txt`）。

**怎么理解这几个数**：

- 对照组每次丢的人数，都正好等于切主那一刻旧主上 Stream 还没投递给消费者的条数；
- 对照组新主上少了 1619–2001 个去重位，这些人都有风险，实际丢多少取决于消费者落后多少；
- BROKER_CONFIRM 同样丢了上千个去重位，但名单的来源在 RabbitMQ 和 MySQL 里，一条都没少。

上面除了最后一行，都是 2026-11-28 在加核对模式之前测的。

**丢位后换款式**（2026-11-29，`bench/drill.sh … --sku-switch`）：主轮照切主演练的条件跑（并发 200）。代理切到新主后，让新主上丢了去重位的人马上换一个款式再提交，这一轮并发 50，和主轮同时跑，对账时多比一列款式。结果目录是 `bench/results/broker-confirm-drill-skuswitch-{before1,after1,after2,after3}` 和 `redis-stream-drill-skuswitch-run1`：

- 修复前，丢了位的 1795 人换款式都拿到了 200「登记成功」和新款式，库里是第一次的款式；
- 修复后三次，丢了位的人分别是 1082、582、353，换款式时都是 202（after2、after3 各有 1 人 409），回了 200、款式和库里不一样的都是 0；
- 代价是切主后到退出核对模式前，新登记都是 202，要补登一轮才拿到 200「已登记」：最后一个人拿到 200 比主轮结束晚了 85.5–133.1 秒；
- 这几次演练时宿主机上还有别的负载，绝对 QPS 不能和上表比，细节见 `bench/REPORT.md` 4.5 节和第 3 章 3.3 节；
- 不切主时，修复前后的 jar 背靠背各跑了两次 10 万人并发 200（`bench/results/broker-confirm-ab{,2}-*-c200`）：两对方向相反（1267 对 1028、1147 对 359 QPS），宿主机的波动比差别大，测不出端到端的差别。不切主时一次登记还是一次脚本调用，脚本里多一次 `INFO server`，单测脚本每次多 6.5–10.3 微秒（`bench/results/info-cost/result.txt`）。

**`bench` profile 只用于压测**，必须和 `dev` 一起开（`--spring.profiles.active=dev,bench`），单独开会启动失败。打开后应用会多两样东西，数据都和开发环境分开（库 `fairdrop_bench`、Redis db 2、名字带 `.bench` 的队列）：

- **`BenchSeeder`**：批量准备已实名的压测用户（手机号 170 开头，实名哈希是假的），并给每人签一个 token，写到 `bench/out/`（不进 git）；
- **`/api/admin/bench/drops`**：建发售、提前截止的接口，要 ADMIN。

压测脚本会做这几件事，只能在本机开发环境上跑：

- 重建 `fairdrop_bench`；
- 清空 Redis db 2；
- 改 Toxiproxy；
- kill Redis 主节点。

```bash
bench/run-load-suite.sh BROKER_CONFIRM          # 冒烟 → 预热 → 10 万人并发 200 → 并发 500
bench/run-load-suite.sh REDIS_STREAM
bench/run-load-suite.sh SYNC_DB                 # 同步写库，课程第 10、11 章的基线；还没有正式跑过
bench/leak-check.sh                             # 只 kill 主节点会不会丢
bench/drill.sh BROKER_CONFIRM 1000 20 200 100000 run1   # 模式、复制延迟 ms、第几秒切主、并发、用户数、后缀
bench/drill.sh REDIS_STREAM   1000 20 200 100000 run1
bench/drill.sh BROKER_CONFIRM 1000 20 200 100000 skuswitch-after1 --sku-switch   # 丢位后换款式
bench/drill.sh BROKER_CONFIRM 1000 5 200 30000 local-smoke --sku-switch          # 冒烟，见下文
python3 -I bench/summarize.py
```

这些脚本都先拿 compose 锁（见 [testing.md 的「compose 锁」](testing.md#compose-锁)），`bench/prepare.sh` 开头先跑 `make db-migrate`，已有的 `fairdrop_bench` 库也会跟上表结构的改动。

**演练冒烟**：改了登记链路以后，先跑一次小的演练确认没坏，不出正式数字。参数是 BROKER_CONFIRM、复制延迟 1000ms、主轮第 5 秒切主、并发 200、3 万人、带 `--sku-switch`；后缀以 `local-` 开头，结果目录是 `bench/results/local-broker-confirm-drill-smoke/`，不进 git（已经存在就不跑，换个后缀或者先删掉）。第 5 秒切主是为了让切主落在主轮当中：用户少了主轮就短，第 20 秒切主可能主轮已经跑完了。脚本最后做检查，结果写进 `checks.txt`，有一项没过退出码就不是 0：

- 切主时刻（`failover.json` 的 `isolatedAtMsSinceMainStart`）小于主轮用时；
- BROKER_CONFIRM：`lost-users.csv` 没有数据行，`verify-mode.log` 里有进入核对模式的一行；带 `--sku-switch` 时 `sku-mismatch.csv` 也没有数据行。

用户数小于 2 万时也按 2 万人准备（预热要用 2 万人）。

2026-11-29 在作者机器上跑过一次（walkfix 的代码，冒烟，不算正式数字）：主轮 33.1 秒，第 5.05 秒切主；新主上少了 941 个去重位，这 941 人换款式全部 202；主轮 5346 个 200、24654 个 202，补登一轮后全部 200「已登记」；库里 30000 行，告诉了成功却不在名单里 0 人，款式对不上 0 人；四项检查都通过。

`make bench` 等于 `bench/run-load-suite.sh BROKER_CONFIRM "200 500" local-broker-confirm`，`make bench MODE=REDIS_STREAM` 跑对照组，`make bench MODE=SYNC_DB` 跑同步写库。结果目录的前缀默认是 `local-<模式>`，不会覆盖上面表里引用的那些目录（直接跑 `bench/run-load-suite.sh BROKER_CONFIRM` 不带前缀时会覆盖 `broker-confirm-*`）；`local-` 开头的目录不进 git。`bench/summarize.py` 只读上面表里那些固定的目录名（另外留了 `sync-db-c200`、`sync-db-c500` 两个，同步写库正式跑过以后就有），不会汇总 `local-` 目录，自己跑出来的数看 `bench/results/local-<模式>-c<并发>/summary.json`。并发档位和前缀可以用 `LEVELS`、`BENCH_TAG` 改。跑之前先 `make up`；它会先打包，再重建 `fairdrop_bench` 库、清空 Redis db 2，只能在本机开发环境上跑。

`SYNC_DB` 的截止按应用的时钟判，bench 的提前截止接口也按应用的时钟定截止时间。`summary.json` 里 `afterClose` 下名字带 `RedisMs` 的几项，是开抽前检查响应里的 Redis 时间减去这个截止时间，所以含着宿主机和虚拟机两边时钟的差。

## Redis 主从切换演练的准备

演练已经做过，结果见上文[压测和切主演练的结果](#压测和切主演练的结果)，脚本是 `bench/drill.sh`。拓扑如下：

```
应用 ──► toxiproxy:26379（redis-app）──────────► redis-master:6379
redis-replica ──► toxiproxy:26380（redis-replication）──► redis-master:6379
```

- **从节点经代理复制**：给 `redis-replication` 加延迟，就能模拟复制落后。这时主节点宕机，还没同步过去的写入就丢了。
- **应用经代理连主**：切主时只改代理的 upstream，应用配置不用动。

下面这些命令都在本机跑通过。

```bash
# 查看代理
curl -s localhost:8474/proxies

# 1. 注入复制延迟：主节点发往从节点的数据延迟 1500ms
curl -s -X POST localhost:8474/proxies/redis-replication/toxics \
  -H 'Content-Type: application/json' \
  -d '{"name":"repl_latency","type":"latency","stream":"downstream","attributes":{"latency":1500}}'
# 实测：经 26379 写入一个 key，立刻在 16380（从节点）读不到；2.5 秒后读到
curl -s -X DELETE localhost:8474/proxies/redis-replication/toxics/repl_latency   # 去掉延迟

# 2. 切到新主：把从节点提升为主，再把应用的代理指向它
docker compose exec redis-replica redis-cli REPLICAOF NO ONE
curl -s -X POST localhost:8474/proxies/redis-app \
  -H 'Content-Type: application/json' -d '{"upstream":"redis-replica:6379"}'
# 实测：之后经 26379 写入的 key 出现在 16380，16379（旧主）上没有
# 应用运行中切换也实测过：代理断开已有连接，Lettuce 日志出现 Reconnecting / Reconnected，
# 之后的请求落到新主。登出删除的 token 在新主上没了，旧主上还在：这就是旧主数据分叉

# 3. 恢复原状：重建代理（重新读取配置文件）和从节点（重新从主节点全量同步）
docker compose up -d --wait --force-recreate toxiproxy redis-replica
```

想绕过代理直连主节点，启动应用时设 `SPRING_DATA_REDIS_PORT=16379`。

## 模型和单价

2026-11-30 核对了 DeepSeek 的人民币价格表。当前建议模型名为 `deepseek-flash`。官方区分峰谷；网关使用一组可配置的单价，本版统一用高峰价核算上界。每百万 token 输入未命中 2 元、缓存读 0.04 元、输出 8 元；空闲时段对应 1、0.02、4 元。供应商没有单独的缓存写报价。网关账本按配置计价，实际账单还取决于服务时段。[官方人民币价格](https://api-docs.deepseek.com/zh-cn/quick_start/pricing/)

客户端向 `/chat/completions` 发送非流式 JSON 请求，设 `response_format.type=json_object`，提示词含 JSON 要求与输出示例。usage 中的 `prompt_cache_miss_tokens`、`prompt_cache_hit_tokens`、`completion_tokens` 分别进入未命中输入、缓存读和输出；缓存写为空。[JSON 输出](https://api-docs.deepseek.com/zh-cn/guides/json_mode/) · [Chat Completions](https://api-docs.deepseek.com/api/create-chat-completion/)

网关显式设置 `thinking: {"type": "disabled"}`。官方默认开启思考模式，关闭后，结构化请求的输出额度用于生成 JSON。仅报告 `prompt_tokens` 且没有命中与未命中拆分时，全量输入计入未命中桶，按已配置输入单价中的最高价结算，并标记估算。[官方思考模式](https://api-docs.deepseek.com/zh-cn/guides/thinking_mode/)

### 网关演练

先打包当前 jar，在本机运行 `bench/ai/gateway-drill.sh`。脚本持 compose 锁，在 fairdrop_bench 上依次跑正常、部分 500、全部超时、半开恢复、每日预算、并发限制。结果目录的 drill-summary.json 给出每段桩请求数、状态分布和四项对账。模块阶段只记录一次冒烟，不上简历。
