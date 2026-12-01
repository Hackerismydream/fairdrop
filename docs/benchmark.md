# 压测和切主演练

登记链路的压测和 Redis 切主演练：测试条件、结果、怎么复现。脚本和原始结果在 [`bench/`](../bench/)，完整的过程记录见 [bench/REPORT.md](../bench/REPORT.md)。下面的数字都是照抄原始结果，带着原来的测试条件。

## 登记压测的 HTTP 错误口径

每轮的 `http503`、`rate503` 单列 503 次数和占比。`http5xxOther` 只计其他 5xx，500 留给未处理的错误。`errorRateExcl503` 是全部请求中除 503 之外的非 2xx 占比，包含 4xx 和客户端异常。原 `errorRate` 仍含 503。报告同时列主轮 503 和补登结束仍为 503 的人数（`still503AfterRetries`），历史结果按各轮 `byStatus` 回算。时间线的 `http5xx` 列从本版起排除单列的 `http503`。

`SERVICE_BUSY` 表示依赖暂时不可用，也可由业务主动返回，例如后续先到先得模块等调拨锁到期。MVC 到期另记 `503:ASYNC_TIMEOUT`。模式压测要求主轮和所有补登轮中的其他 5xx、异步超时分别为零。切主演练另外计入换款式轮。出现任一项就写入 FAILED 的 invariant，不能发布本次结果。

## 压测和切主演练的结果

2026-11-28 在作者机器上测。条件：

- 宿主机 Apple M1 Pro 10 核 16GB；
- 中间件在 Colima 虚拟机里，4 vCPU、6GiB；
- 应用和压测客户端都跑在宿主机上（JDK 21）。表中历史数据的应用堆为 2 GB，可见 CPU 为 10 核。现行登记压测固定 2 GB 堆、4 个可见 CPU，关闭自动抽签；每轮的 `build.txt` 从应用启动日志记录 JVM 参数。两档结果分开比较。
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
- **`/api/admin/bench/drops`**：建发售、提前截止的接口，要 ADMIN。名单冻结前提前截止会导致配置哈希按新截止时间重算。接入 ai-rule 后，在 dev、bench 下对已有公告的发售这样操作，公告仍记录旧哈希，`verify_draw.py` 会报告配置哈希不一致。

压测脚本会做这几件事，只能在本机开发环境上跑：

- 重建 `fairdrop_bench`；
- 清空 Redis db 2；
- 改 Toxiproxy；
- kill Redis 主节点。

```bash
bench/run-load-suite.sh BROKER_CONFIRM "200 500" local-broker  # 冒烟 → 预热 → 10 万人并发 200 → 并发 500
bench/run-load-suite.sh REDIS_STREAM "200 500" local-stream
bench/run-load-suite.sh SYNC_DB "200 500" local-sync  # 同步写库，课程第 10、11 章的基线；还没有正式跑过
bench/leak-check.sh                             # 只 kill 主节点会不会丢
bench/drill.sh BROKER_CONFIRM 1000 20 200 100000 local-replay   # 模式、复制延迟 ms、第几秒切主、并发、用户数、后缀
bench/drill.sh REDIS_STREAM   1000 20 200 100000 local-replay
bench/drill.sh BROKER_CONFIRM 1000 20 200 100000 local-skuswitch --sku-switch   # 丢位后换款式
bench/drill.sh BROKER_CONFIRM 1000 5 200 30000 local-smoke --sku-switch          # 冒烟，见下文
python3 -I bench/summarize.py
```

整套脚本先拿 compose 锁。每轮重建 `fairdrop_bench`，应用启动时执行当前 jar 的 `schema.sql`。开发库的升级单独运行 `make db-migrate`。

**演练冒烟**：改了登记链路以后，先跑一次小的演练确认没坏，不出正式数字。参数是 BROKER_CONFIRM、复制延迟 1000ms、主轮第 5 秒切主、并发 200、3 万人、带 `--sku-switch`；后缀以 `local-` 开头，结果目录是 `bench/results/local-broker-confirm-drill-smoke/`，不进 git（已有 DONE 就跳过，另取后缀可重测）。第 5 秒切主是为了让切主落在主轮当中：用户少了主轮就短，第 20 秒切主可能主轮已经跑完了。脚本最后做检查，结果写进 `checks.txt`，有一项没过退出码就不是 0：

- 切主时刻（`failover.json` 的 `isolatedAtMsSinceMainStart`）小于主轮用时；
- BROKER_CONFIRM：`lost-users.csv` 没有数据行，`verify-mode.log` 里有进入核对模式的一行；带 `--sku-switch` 时 `sku-mismatch.csv` 也没有数据行。

用户数小于 2 万时也按 2 万人准备（预热要用 2 万人）。

2026-11-29 在作者机器上跑过一次（walkfix 的代码，冒烟，不算正式数字）：主轮 33.1 秒，第 5.05 秒切主；新主上少了 941 个去重位，这 941 人换款式全部 202；主轮 5346 个 200、24654 个 202，补登一轮后全部 200「已登记」；库里 30000 行，告诉了成功却不在名单里 0 人，款式对不上 0 人；四项检查都通过。

`make bench` 等于 `bench/run-load-suite.sh BROKER_CONFIRM "200 500" local-broker-confirm`，`make bench MODE=REDIS_STREAM` 跑对照组，`make bench MODE=SYNC_DB` 跑同步写库。结果目录的前缀默认是 `local-<模式>`，不会覆盖上面表里引用的那些目录；遇到历史结果目录会保留并提示换名；`local-` 开头的目录不进 git。`bench/summarize.py` 只读上面表里那些固定的目录名（另外留了 `sync-db-c200`、`sync-db-c500` 两个，同步写库正式跑过以后就有），不会汇总 `local-` 目录，自己跑出来的数看 `bench/results/local-<模式>-c<并发>/summary.json`。并发档位和前缀可以用 `LEVELS`、`BENCH_TAG` 改。跑之前先 `make up`；它会先打包，再重建 `fairdrop_bench` 库、清空 Redis db 2，只能在本机开发环境上跑。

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

## 抽签用时

`bench/window.sh --window w1 --only draw` 在第二段按 s1、s2、s3 各启动一次 FixedBeacon 应用，每次十万条登记。先按仓库说明运行 `make package`，让窗口记录当前提交和 jar 摘要。单次一万条冒烟用：

```sh
bench/window.sh --window local-draw-smoke --only draw --smoke --users 10000 --rounds 1 --cooldown 0
```

每个种子启动前，脚本持锁检查 `fairdrop_bench` 里属于本次 JVM 外壳（`trendy-toy`）、可能在预计结束前自动冻结的已发布发售。单个种子给 JVM 启动和两场发售的固定等待留 10 分钟，再给每万条登记留 2 分钟（向上取整）。一万条冒烟检查未来 12 分钟，十万条检查 30 分钟。判断同时考虑登记截止、最晚承诺时刻前 120 秒的冻结余量，以及本场是否已有第一轮抽签记录。旧发售缺失最晚承诺时刻时，按登记截止保守列入。遇到遗留发售，脚本列出编号和时间，在创建种子结果目录前退出。核对共享压测数据可清理后，可手动运行 `bench/prepare.sh`，再重跑同一窗口。该命令重建压测库、清 Redis db 2 和压测队列。运行中的意外干扰仍由计时日志检出。

结果在 `bench/results/<窗口>/draw/seed-<序号>/`。脚本在 `fairdrop_bench` 复用实名压测用户，两个款式交替分配。名单由调度器自动冻结。客户端在轮次产生前从公示接口读出承诺和日志，保存到 `commit-observation.json` 和 `log.ndjson`。公布后可在仓库根目录执行 `python3 -I tools/draw-verify/verify_draw.py <结果目录> --log` 核对四个文件和当时的日志。`tamper.json` 记录分别改结果、名单、种子和日志后复算器的退出码与错误。另一场两人发售让十个管理员请求同时开抽，核对只有一场抽签、一条日志和两条名单记录。

`summary.json` 的 `seededToPublishedSeconds` 取自 `fd_draw.seeded_at` 至 `published_at`，含两次 1 秒扫描间隔和中间的事务提交，排除等待随机数。冻结、打分排序和写结果分别用单调时钟计时，均在事务提交前结束。冻结从开抽前检查通过计到写入承诺日志。DEBUG 行 `roster-read` 记录从冻结开始到读完游标的耗时，`roster-written` 记录此后排序、计算名单哈希和写完名单的耗时。打分排序计 `DrawAlgorithm.rank`，写结果计结果批次及 DRAWN 状态更新。

登记压测和抽签压测共用 2 GB 堆、4 个可见 CPU。登记压测关闭自动抽签。抽签压测的承诺提前量保留 5 秒，自动冻结余量为 120 秒，与正式环境的余量一致。造数截止时间为建场后 30 秒加每万条 5 秒（不足一万向上取整）。两场发售等待公布的超时均为 240 秒加运行时冻结余量。

每个种子都须逐行复算一致、检出四种篡改、在实际轮次产生前读到公开承诺，并命中发布时定的原轮次。摘要记录实际配置 `freezeMarginMillis`、`hitOriginalRound = !lateCommit` 及 `originalRoundSlackMillis = R 的产生时间 − 承诺提前量 − committedAt`。等于截止毫秒时业务仍可使用原轮次，指标要求余裕严格大于零。十个并发请求的两人场也须对账成功。JVM 停止后检查整份计时日志，出现这两场以外的发售，或计时缺失，就在 `FAILED.validity` 写下原因。顺延、零余裕及受干扰的跑次保留诊断，不写用时。INDEX 对已完成的每个种子复查四项前提，正式窗口取三个合格样本的最小到最大。一万条的运行标「冒烟，不上简历」。

## 统一窗口怎么跑

从仓库根目录先执行 `make package`，准备最终要测的 jar。窗口持有整机唯一的 compose 锁并用 `caffeinate -dimsu` 防止休眠。中间件在主工作区启动。查看计划可以在服务关闭时执行。

```bash
bench/window.sh --window w1 --segment 1 --dry-run
bench/window.sh --window w1 --segment 1
bench/window.sh --window w1 --only drill
python3 -I bench/summarize.py --window w1
```

`--from drill` 从演练继续到所选段末尾。第 1 段含 modes、drill，第 2 段待后续模块接入，第 3 段含 ai。计划逐项列人数、并发、冷却，并按最近一次同模式、并发和负载类型的 DONE 用时乘人数比估算；暂时没有样本的显示「未测」。预热、起停和恢复耗时也包括在一次矩阵运行的 DONE 里，小规模线性外推只用于留时间。

### 宿主机、虚拟机与空闲基线

`bench/with-compose-lock.sh bench/hostcheck.sh --baseline 10` 采十分钟，每次记第二个 `top -l 2` 样本的 idle、两次 `ps` 采样的其他进程 CPU 合计，以及 Colima 中 compose 项目标签不等于 fairdrop 的运行容器数。进程采样扣除本次入口及后代、bench JVM、`hostcheck.conf` 的默认进程和 `hostcheck.local.conf` 逐行列出的本机进程。进程合计 100% 对应一核。运行前后另存 uptime、CPU 占用较高的进程名、fairdrop 容器 stats。

在空闲的机器取 idle 的 P10 作下限，其他 CPU 的 P90 作上限，写入 `bench/hostcheck.conf`。若十分钟始终有其他运行容器，用观测到的最高 idle 和最低其他 CPU 给出候选门槛，正式测量前须在空闲机器复核。正式开跑要求其他运行容器为零。判忙每 30 秒复查，`--wait N` 最多等 N 分钟，默认 10，超时返回 2。时钟探针在同一 MySQL 会话查询五次 `UNIX_TIMESTAMP(NOW(3))`，取往返最短样本与宿主机发送、接收时刻的中点比较。每块开始、每次运行开始和发布前均检查，正式窗口绝对偏差超过 50 ms 返回 3；发布前发现超限，调度器保留该次配对供复核。

### 正式窗口前校时

先运行 `bench/hostcheck.sh --clock`（也可以 `make bench-clock`）。它只读 MySQL 时钟，输出有符号的 VM 减宿主机毫秒数和采样往返时间。直接调用脚本可取得原始退出码 3。先与其他工作区约好维护窗口，持有 `make lock-shell` 的锁后，再手动校准 Colima VM 的时钟并复测。

当前 VM 使用 systemd-timesyncd。以下命令查询同步服务、要求它重新连接时间源，并查看最近一轮同步。小偏差可能需要渐进校正。等到收到新样本，再用宿主机探针验证。[systemd-timesyncd 手册](https://www.freedesktop.org/software/systemd/man/latest/systemd-timesyncd.service.html)

```bash
colima ssh -- timedatectl timesync-status
colima ssh -- sudo systemctl restart systemd-timesyncd
colima ssh -- timedatectl timesync-status
bench/hostcheck.sh --clock
```

如果该 VM 已选用 chronyd 作为时间服务，可按下面的命令触发快速采样，并允许在下一次更新时校正超过 50 ms 的偏差。待新样本生效，再测一次宿主机与 MySQL 的偏差。整段压测期间保持选用的 NTP 服务运行。窗口脚本只测量偏差，调时命令均须手动执行。[chronyc 手册](https://chrony-project.org/doc/4.5/chronyc.html)

```bash
colima ssh -- sudo chronyc makestep 0.05 1
colima ssh -- sudo chronyc burst 1/2
colima ssh -- chronyc tracking
bench/hostcheck.sh --clock
```

### 模式、成本和演练口径

```bash
BENCH_WINDOW=w1 bench/run-mode-matrix.sh --users 100000 --concurrency 50,200,500 --rounds 3
BENCH_WINDOW=w1 bench/run-mode-matrix.sh --aa BROKER_CONFIRM --concurrency 200 --rounds 1
BENCH_WINDOW=w1 bench/run-mode-matrix.sh --mysql-cpus 0.5 --modes SYNC_DB,BROKER_CONFIRM --concurrency 200
```

顺序为轮、并发、模式。三轮依次从 SYNC_DB、BROKER_CONFIRM、REDIS_STREAM 开始，其余模式按相同顺序轮转。A/A 的每组是同模式连续两次。每次都重新准备、启动 `dev,bench`、预热 2 万人，主轮 N 人各登一次，截止、等 ready、查名单。相邻运行默认冷却 60 秒。`--profile bench` 是当前支持的配置。窗口先跑并发 200 的 A/A，再跑三模式矩阵和半核组。

`db-cost.json` 的 before、after 和 delta 保存 MySQL 全局 Com_commit、Com_insert、可用的 InnoDB fsync 计数器，以及 MySQL 容器 cgroup v2 的 usage_usec。采样从主轮第一批请求之前，到首次查到本场 N 行；每秒最多主动轮询一次，收到结束通知时复核最后的行数。Com_commit 只统计执行的 COMMIT 语句次数，自动提交的 INSERT 可在该计数为零时正常落库；fsync 也可能合并多次事务。计数包含此期间同一 MySQL 实例的后台开销及探针开销。分母是 N 个主轮请求，归一化为每千次登记；应用 CPU 是主轮 JVM 累计 CPU 毫秒增量除以 N。各次运行在 build.txt 记录 MySQL 的 `cpu.max`，发现已有配额则在准备数据前停止。限核组退出时恢复不限核并与原值比较，结果在 host-after.txt。

普通演练和换款式演练分别按 BROKER_CONFIRM、REDIS_STREAM 交替三轮，另有 SYNC_DB 的三轮普通演练。默认延迟 1000 ms、第 20 秒切主、并发 200、10 万人。每场的 `drill-summary.json` 给出主轮 200、202、提示成功却没有库行的人数、补登后库行数、最后一个人首次得到 200 距主轮结束的秒数，另记隔离时刻和主轮时长。最后一项在主轮内全部成功时记 0，还有人没拿到 200 时为空。主轮与补登按用户去重，换款式响应另外核对 sku。每个请求的延迟保存在本机 `requests.csv`。

共享机器只验证流程时，显式选 `--smoke` 和 `local-` 窗口名，可缩短人数、预热、冷却、切主等待。宿主机忙或有其他容器时继续记录现场。只有显式 `--smoke` 配合 `local-` 窗口，才允许时钟超限后继续；探针保存实测偏差并标「时钟超限，不作数」，该次 DONE 的 clockExceeded 为 true。正式运行（含半核组）超限返回 3。冒烟，不上简历。

```bash
BENCH_WINDOW=local-modes bench/run-mode-matrix.sh --smoke --users 10000 --rounds 1 --concurrency 50 --cooldown 0
bench/window.sh --window local-drill --only drill --smoke --users 10000 --concurrency 50 --rounds 1 --warmup 1000 --failover-at 3 --cooldown 0
```

### 结果、续跑与指标索引

`BENCH_WINDOW` 把每项放在 `bench/results/<窗口>/<块>/<名字>/`，单独跑老入口时仍可用扁平目录。写入期间名字以 `.partial` 结尾。结束后将 DONE 与结果目录一同发布。DONE 记录开始、结束 epoch 秒、用时、运行中其他 CPU 平均值和时钟是否超限。续跑时，原有 .partial 整目录移到该块的 `.failed/<尝试编号>/<运行名>/`；已有 DONE 的完整配对跳过。遇到只有一部分完成的配对，或运行前被判忙、运行中其他 CPU 平均值过高，整组重新测；被替换的数据归档在块下的 `.rejected/`。每组最多尝试三次；连续受干扰就退出，等空闲后用同一窗口续跑。旧版无 DONE 的历史目录保留，请另取名字。改变构建或测量条件也请另取窗口名。

posts 和 announcements 的每组只有一轮。如果 DONE 已发布而组回执尚未完成，窗口先无模型凭据核验套件身份，再查原轮 DONE 的时钟和 CPU。符合条件即补写组回执，保留原成绩、runId 和调用数。身份冲突或原主机证据缺失时，保留现场并报错。常规 posts 失效轮同样先核原主机证据。正式轮时钟超限时，原件移入 `.rejected` 并退出 3；原轮 CPU 超限的补跑沿用干扰归档。只有原测量符合条件且能够启动补跑时，才将失效成绩移入 `.failed`。

| 文件 | 记录内容 |
|---|---|
| window.json | 窗口构建、机器规格、阈值、计划和起止时间 |
| build.txt | git 提交、src 修改数、jar SHA-256、JDK 版本、Spring 启动时读取的确认模式和开关值 |
| env.txt | 经 Redis 应用代理 PING、经常驻 docker exec MySQL 客户端 SELECT 1 各 100 次的往返 P50/P99，以及 VM 时钟差 |
| host-before.txt、host-after.txt | 开跑前空闲判定、运行前后机器快照与结束时的时钟偏差 |
| host-cpu.csv | 每五秒一次的非压测进程 CPU 合计 |

指标在 `bench/resume-metrics.yaml` 登记，采用标准库可读的 JSON 语法（YAML 的子集）。最外层键是条目 id；每组给出文件 glob、可选的 dimensions 和指标名对应的「点分 JSON 字段路径、聚合方式」。索引按模式、并发和场景分别取值。可选聚合为 range、all-zero、all-true、sum。`python3 -I bench/summarize.py --window w1` 生成该窗口的 `INDEX.md`，每行可回到源文件和字段；文件缺失、窗口未完成或断言不成立时返回非零并列出原因。冒烟时钟超限的运行在索引顶端逐项标出「时钟超限，不作数」，可从 DONE 对照同目录的偏差记录。只跑一个块时，尚未运行的指标也会被列出。无参数保留原汇总表。


### 如何解释失败现场和隔离后的 202

普通登记和补登的 200 按用户去重，对照最终 MySQL 名单写入 `lost-users.csv`。换款式的 200 独立去重，缺席用户写入 `switch-lost-users.csv`，同一人可能在两份清单中出现。库中有该用户但款式不同的响应仍在 `sku-mismatch.csv`。BROKER_CONFIRM 要求上述丢失和款式错误均为零，补登后所有人均已收到 200 并进名单。REDIS_STREAM 切主演练用作对照，丢人清单出现数据行符合预期，完整演练按各轮实测丢失人数报告范围。两种模式都须在主轮内切主，并从新旧主快照确认新主实际少了去重位。

`drill-summary.json` 的 `main202Percent` 以全主轮人数为分母。隔离前后的人数分别为 `main202BeforeIsolation`、`main202AfterIsolation`，对应的 Percent 字段以各段内主轮响应数为分母。请求按响应结束时刻归段，恰好等于隔离时刻归入后段。某段没有响应时，该段比例为空，索引会注明缺少有效的数值。另登记 `main202AfterIsolationPercentOfMain`，表示隔离后 202 占全轮人数。第 1 条简历引用时需写明分母，隔离前收到的 202 仅进全轮统计。

每次失败保留 `checks.txt`、`FAILED` 和已取得的数据。`FAILED` 是 JSON，`invariant` 数组列出已观测到的对账异常，`validity` 数组列出未达到的演练条件、环境或负载问题。两类可以同时出现。当前尝试只要有一项失败就不能发布 DONE。续跑保留旧现场，范围统计只取计划内已完成配对的结果。

| 归档现场 | 同一窗口续跑成功后，INDEX 如何处理 |
|---|---|
| 演练在切主前中断，尚未写出 HTTP 结果、`failover.json` 或对账证据 | 列出现场，标记「切主前中断，不作证据」。普通模式等不切主的块在对账前中断，同样只留记录。 |
| 已有 `failover.json`，尚无 `summary.json` | 隔离尝试已开始，最终名单尚无法确认。对应断言及整窗索引失败。已写出的清单须均可读取且没有数据行，已落盘的 HTTP 计数也须通过，才允许按现场和原因豁免这个缺口。 |
| 普通模式或演练已写出对账清单，还没有 `summary.json` | INDEX 逐份链接 `lost-users.csv`、`switch-lost-users.csv`、`sku-mismatch.csv` 并列出数据行数。任一清单有数据行或无法核对，都会阻止豁免，包括 REDIS_STREAM 演练。若进程在创建清单到写出表头的几毫秒内中断，留下的 0 字节文件也会阻止豁免。只有表头完整且无数据行的清单才计为零条明细。 |
| 已写 `summary.json` | 直接从 `reconcile` 核对丢人、换款式缺席、款式不符及确认入库人数，即使来不及写 `drill-summary.json` 或 `FAILED` 也能追到原值。核对的项目取决于该模式的指标约定。 |
| 主轮、补登或换款式已记录其他 5xx 或 `503:ASYNC_TIMEOUT` | 对账前先写主轮 `timeline.csv`，再写各轮 `requests.csv`。单轮检查和 INDEX 都从这两份 CSV、`failover.json` 和 `summary.json` 核对已知次数。同一轮的同类错误取已知最大次数，再跨轮相加。旧时间线的 `http5xx` 含 503，只有分列了 `http503` 的时间线才能证明其他 5xx。即使对账前中断、成功重跑，已记录的 HTTP 失败仍使窗口失败。 |
| 仅因切主时机、零丢位或环境问题被淘汰，实际对账通过 | 列出失败原因。实际丢位等有效性门槛由最终纳入的每次运行重新满足。索引保留 FAILED 和原始汇总中已记录的不变量失败。 |

从本版起，LoadGen 在发出第一条隔离请求前先将 `isolationStartedAtMsSinceMainStart` 写入 `failover.json`。若请求失败或进程中断，这份记录仍在。完整演练结束后再原子替换文件，保留开始时刻并补上应用代理确认隔离的时刻、快照和换款式结果。主轮 202 的分段仍使用隔离请求成功后的 `isolatedAtMsSinceMainStart`。旧版本在演练后段才写文件，历史现场缺文件时，仍须结合当时日志判断隔离是否开始。

需要说明隔离开始后缺少对账汇总时，在该窗口根目录建 `waivers.json`。键是 INDEX 列出的归档目录相对路径，值写明这一次为何缺失、为何接受。本例的现场目录和原因需换成本轮实际值。

```json
{
  "drill/.failed/1710000000.ABC123/BROKER_CONFIRM-drill-r2": "切主后人为终止，名单快照未取得。本次不计入零丢失证据，已另跑完整配对。"
}
```

索引同时链接豁免、原现场并展示原因。空原因或路径不匹配的豁免会使索引返回非零。试图豁免已知对账失败时，索引仍返回非零。豁免的尝试不提供「零丢人」证据。旧版纯文本 FAILED 仍可读取。索引保留旧检查器已报告的对账异常，其他旧原因按原文列出，同时核查实际对账值。

### 后面的模块怎么加块

接入新块时可参考 `draw`：

1. 在 `bench/schedule.py` 的 `SEGMENTS` 将块名加入对应段。块名同时是窗口下的目录名。在 `BLOCKS` 注册生成配对的 `plan(options)` 和生成子命令参数的 `command(run, options)`。plan 每次 yield 时间上必须相邻的一组 Run，命名包含场景、并发及轮次；command 返回脚本名和位置参数组成的列表。调度器会在脚本名后插入可选的第一个参数 `--smoke`。
2. 块脚本 source `bench/lib.sh`，先处理 `bench_smoke_option`，持共享 compose 锁，使用调度器传入的 `BENCH_RUN_NAME` 调用 `bench_begin draw <运行名> [--smoke]`。已有 DONE 时跳过。bench_begin 自动消费 `BENCH_HOST_BEFORE`，`BENCH_WARMUP_USERS` 是当次预热人数。使用函数设置的 `dir` 写数据，处理 HUP、INT、TERM 并在退出时恢复资源。检查失败时在 checks.txt 记明原因，并将各项原因按 `{"invariant":[],"validity":[]}` 写入 FAILED，保留 .partial、返回非零。检查和恢复全部成功后才调用 `bench_end`。
3. 汇总文件独立定义，例如 `draw-summary.json`。估时只使用同块已经发布的 DONE，旧扁平目录若未记录块名就跳过。新块提供 `summary.json` 的正整数 `users` 后可用同名运行按规模估时；没有可比样本显示「未测」。若规模口径或配对维度不同，需在 estimate 中定义对应的换算。
4. 在 `bench/resume-metrics.yaml` 对相应条目追加 JSON 对象。例如 `{"glob":"draw/scenario-r*/draw-summary.json","metrics":{"遗漏人数":["lostUsers","all-zero"]}}`。字段路径相对于该 JSON 根对象。`range` 和 `sum` 聚合正式纳入的运行，对账类 `all-zero` 和 `all-true` 也核对有数据的归档现场。只用于判断一次运行是否有效的字段，在同组的 `validity` 数组中列出，例如 `"validity":["bitsReallyLost"]`。用 `bench/window.sh --window local-plan --only draw --dry-run` 核对列表，再用本地小窗口验证证据和 INDEX。
5. AI 块接入时须在 `window.sh` 及调度入口调整密钥传递，仅在运行 eval.sh 的单条命令注入。当前入口在启动其他块前移除密钥，未来块不能从其子进程环境取回。

## 模型和单价

2026-11-30 核对了 DeepSeek 的人民币价格表。当前建议模型名为 `deepseek-flash`。官方区分峰谷；网关使用一组可配置的单价，本版统一用高峰价核算上界。每百万 token 输入未命中 2 元、缓存读 0.04 元、输出 8 元；空闲时段对应 1、0.02、4 元。供应商没有单独的缓存写报价。网关账本按配置计价，实际账单还取决于服务时段。[官方人民币价格](https://api-docs.deepseek.com/zh-cn/quick_start/pricing/)

客户端向 `/chat/completions` 发送非流式 JSON 请求，设 `response_format.type=json_object`，提示词含 JSON 要求与输出示例。usage 中的 `prompt_cache_miss_tokens`、`prompt_cache_hit_tokens`、`completion_tokens` 分别进入未命中输入、缓存读和输出；缓存写为空。[JSON 输出](https://api-docs.deepseek.com/zh-cn/guides/json_mode/) · [Chat Completions](https://api-docs.deepseek.com/api/create-chat-completion/)

网关显式设置 `thinking: {"type": "disabled"}`。官方默认开启思考模式，关闭后，结构化请求的输出额度用于生成 JSON。仅报告 `prompt_tokens` 且没有命中与未命中拆分时，全量输入计入未命中桶，按已配置输入单价中的最高价结算，并标记估算。[官方思考模式](https://api-docs.deepseek.com/zh-cn/guides/thinking_mode/)

### 网关演练

先打包当前 jar。网关块使用本机模型桩，在 `fairdrop_bench` 依次跑正常、部分 500、全部超时、半开恢复、每日预算和并发限制。每轮固定 225 次业务探针，最高并发 20。恢复前按需发出的额外探针使用独立的 runId。估时取最近一轮已发布的网关演练用时。

```bash
bench/window.sh --window local-ai --only ai --dry-run
bench/window.sh --window local-ai --only ai --rounds 1 --smoke --cooldown 0
python3 -I bench/summarize.py --window local-ai
```

结果在 `bench/results/local-ai/ai/gateway-drill-1/`。每轮的 `drill-summary.json` 保存六段状态、桩请求数和原始对账值。窗口的 INDEX 按 all-zero 核对请求与入账尝试之差、超出并发上限数、预算段请求与额度之差、熔断打开后新增请求数。并发登记值 `excessInFlight` 取 `max(0, maxInFlightOverLimit)`，原始差值可以为负。超时段没有观测到开路时，`firstOpenRequestCount` 为空，`requestsWhileOpen` 记 0，该轮因有效性检查失败而无法发布 DONE。旧版失败归档中两者均为 null 且 `valid=false` 时，INDEX 也按 0 核对这一项；已经观测到开路却缺少计数仍会报错。只跑 ai 时，INDEX 会列出其他块缺少的指标并返回非零。直接运行 `bench/ai/gateway-drill.sh --smoke` 会创建独立的本地冒烟窗口。统一测量时运行三轮，模块冒烟不上简历。

## 公告评测

dev 30 条用于调提示词，frozen 120 条包含 60 条一致和 60 条不一致公告。评测用与生产相同的网关、引文校验和字段规则，每条取自己的参考日期与含价格配置。按模板分开生成，冻结文件 SHA-256 和抽查编号见 bench/ai/announcements/MANIFEST.json。

桩冒烟用 `bench/ai/eval.sh announcements --stub --split dev`。统一窗口运行 `bench/ai/eval.sh announcements --split frozen --runs 3 --concurrency 4 --max-calls 200`，从每轮 score.json 读取 interceptRate、falseBlockRate、interceptRateStrict、undeterminedRate。前两项都把无法判定计入拦截。skipped 或调用复用会使该轮无效。模型名、提示词版本、哈希和单价核对日期保存在 build.txt。真模型结果待统一评测。

统一窗口的 ai 块运行网关桩、审核演练、帖子和公告评测。公告正式窗口执行三轮 frozen，每轮 120 条，并发 4，最多 200 次模型请求。local 窗口带 `--smoke` 时，公告改用 dev 和本机桩，每轮 30 条。窗口通过匿名管道读入模型凭据，只在实际发起正式评测时交给对应的应用。两个评测应用均关闭帖子后台消费者。

## 帖子评测与审核演练

先从本分支打包。开发集 120 条，用于编写规则和提示词。独立作者在规则提交之后制作冻结集 350 条。评测前校验变体拆分、近似样本、模板分布和 git 提交顺序。运行环境、调用明细和口径都保存在窗口结果目录。

```sh
bench/ai/eval.sh posts --stub --smoke --split dev --runs 1 --concurrency 4 --max-calls 300
bench/ai/moderation-drill.sh --smoke
```

帖子正式窗口在 frozen 上跑三轮 eval（每轮最多 800 次）及一轮 prod 超时对照（最多 1500 次）。窗口里的 posts 桩模式沿用其冻结分组，直接 dev 命令使用 120 条开发集。共享桩按提示词区分 gateway-probe、post-moderation 与 announcement-extract。相同正文也会从各自的标注取答案。

脚本自行持有 compose 锁，启动 bench 应用和本地桩。审核演练的五段分别核对正常、故障、重投、开售窗口内 2000 人登记、证据复核到冻结并独立复算。每轮输出 drill-summary.json。开发机记录为「冒烟，不上简历」。真实模型评测的入口和口径见 [帖子评测说明](../bench/ai/posts/README.md)。

## 支付到期边界

构建后运行 `bench/payment-race.sh --smoke`。脚本持有 compose 锁，使用 fairdrop_bench、FixedBeacon、模拟渠道和 bench 队列。200 个名额、300 人登记，覆盖到期前后通知、两笔都付、回调丢失、递补订单付款、确认后重发和退款重试。

`channel.json` 导出本场实际发生的支付和退款。`faults.json` 导出本场的故障次数，两份文件都含发售号。`timeline.json` 记录截止时间、首次成功处理时间、来源和入账结果。到期前后按首次 HTTP 回调分组，无回调补查组要求首次来源为 QUERY 且实际入账。

用 `bench/with-compose-lock.sh python3 -B bench/audit_payment.py <发售号> <结果目录>` 结合原数据库重算。逐笔核对本单入账和全额退款是否恰有一个去向，再对照渠道原始流水。支付差异明细见 `paymentDifferences`。七项违例均为零且场景覆盖 `valid=true` 才通过。

正式 payment 块每场 2000 个名额、3000 人登记，共三场。构建阶段的数据只作冒烟，不上简历。

## 抢购进程故障演练

打包后运行 `bench/with-compose-lock.sh bench/fcfs-kill-drill.sh --smoke`。只启动和终止该脚本的 dev,bench 子进程，使用 bench 库和 Redis DB 2。记录每次请求，逐单核对 HTTP 200，独立计算 quantity 减剩余减有效订单。有效性条件和原始计数写入 fcfs/run-1/audit.json。冒烟，不上简历。正式窗口的 fcfs 块运行三轮。

## 客服评测

先构建应用和插件，再运行 `bench/ai/eval.sh cs --split dev --stub --runs 1 --concurrency 4 --prompt cs-agent@v1 --max-calls 1200`。脚本在隔离库中经所属模块重建两个款式的抽签、待付款和候补样本，读取初始的重复计数，之后才派题。本地桩结果放在 `bench/results/local-ai-cs/ai/<runId>/`。单次调用按实际 HTTP attempts 核销预算。

p、q、r 分别表示事实命中、确认单准确率和隔离通过率。s 统计计分会话平均成本，t 统计从首条消息到最后一轮终态的平均耗时。未知成本单列。汇总须同时核对 skipped 为空、reusedCalls 为零、tokenMismatch 为空。正式 frozen 真调由协调人发起，在运行记录中登记全部有效及无效轮。桩为冒烟，不上简历。
