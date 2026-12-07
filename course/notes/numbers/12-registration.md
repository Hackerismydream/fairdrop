# 第 12 章「登记洪峰与截止对账」的数字出处和挪出来的材料

这份是写作用的过程材料，读者不看。章在 [../../chapters/12-registration.md](../../chapters/12-registration.md)，下面「章里哪一节」那一列按这一章的节号写。

下面的结果目录都在 `bench/results/` 下；标了「汇总表」的，`python3 -I bench/summarize.py` 会重新打出来。测试日期：主压测、leak-check、6 次切主演练是 2026-11-28；丢位后换款式、修复前后背靠背 A/B、info-cost 是 2026-11-29。日期只记在这里，不写进章。

切主演练的 20、113、23 和 `BROKER_CONFIRM` 的 0，是在当时的代码上实测的，条件都写在下面。代码的第四版计划（D5）定了统一压测时在最终的 jar 上重测，结果出来以后，第 12 章正文、第 01 章第 200 行的举例和简历一起换；在那之前正文不动。

下面补充 2026-12-02 云端 2 核 3.6 GiB 正式窗口（15 场统一 JAR，提交 `aefa6cf`）的新增数字出处，与上方 2026-11-28/29 本机 M1 Pro 数据严格区分环境与条件：

| 数字 | 章里哪一节 | 出处 |
|---|---|---|
| 云端 3 轮普通切主缺席：BROKER_CONFIRM 0/0/0，REDIS_STREAM 32/126/90（中位数 90），SYNC_DB 0/0/0；条件：2 核 3.6 GiB 云服务器同机压测，每轮预热 2 万人 + 主轮 10 万人、并发 200、复制延迟 1 秒 | 1.2、2.1、2.3、4.1、4.3、5.1、5.3 | `docs/handoff/2026-12-02-formal-results/README.md`「普通切主结果」 |
| 云端普通切主 BROKER_CONFIRM 主轮直接 200 为 5,645、80,819、5,365 人；主轮首次 202 为 94,355、19,181、94,635 人（19.181%–94.635%）；最后一人首次收到 200 距主轮结束 172.511、36.729、173.135 秒；核对模式持续时间 247.234、57.384、257.641 秒；第 2 轮升主确认后收到主轮响应 94,673 人中 19,181 人 202、75,492 人 200 | 2.3、4.3、5.1、5.3 | `docs/handoff/2026-12-02-formal-results/README.md`「普通切主结果」「普通切主第二轮的 202 为什么少」 |
| 云端另建 3 轮换款场（换款并发 50）：BROKER_CONFIRM 306/457/384 人发起换款均回 202、任一次 200 错款 0/0/0；REDIS_STREAM 402/383/349 人发起换款（390/383/349 人回 200），任一次 200 错款 390/383/349 人（中位数 383；仅换款请求错款 239/298/200 人） | 2.3、4.4、5.3 | `docs/handoff/2026-12-02-formal-results/README.md`「换款结果」 |

## 数字出处

| 数字 | 章里哪一节 | 出处 |
|---|---|---|
| 对照组切主丢 20、113、23 人；BROKER_CONFIRM 0、0、0 | 1.2 问题1；2.2 什么时候告诉用户登记成功（图的替代文字）；2.4 优化项比较；4.3 切主演练；六、面试追问；七、简历怎么写（写成 20–113） | `{broker-confirm,redis-stream}-drill-run{1,2,3}/summary.json` 的 `reconcile.toldSuccessButNotInDb`；汇总表「切主演练」 |
| 演练条件：10 万人、并发 200、复制链路 1000ms、第 20 秒切主、各 3 次 | 同上 | `bench/drill.sh <模式> 1000 20 200 100000 runN`；`summary.json` 的 `users`、`concurrency` |
| BitMap 10 万人 16,448 字节；首次受理 Hash 10 万人 7,172,984 字节（章里只用了 BitMap 那个） | 3.1 用 Lua 脚本判截止和去重 | 根目录 README「首次受理记录」那一条（2026-11-28，Redis 7.4.12，`MEMORY USAGE <key> SAMPLES 0`，字段是用户 id 1..N），原始记录不在 `bench/results` 里 |
| 1000 万用户约 1.25MB | 同上 | 按一位一个用户算：10^7 / 8 = 1,250,000 字节，没有实测 |
| Tomcat 默认最多 200 个工作线程 | 3.3 请求线程和发送线程池 | Spring Boot `server.tomcat.threads.max` 的默认值，`application.yml` 没有改 |
| amqp-client 默认握手 10 秒 | 同上 | amqp-client 的默认值，`BrokerConfirmPublisher.java` 类注释、`application.yml` 注释里写了 |
| 3 秒确认超时和重发冷却、15 秒静置期、8 个线程、排队 2000、每批 500 条、凑批最多 1 秒、200ms 起翻倍封顶 5 秒、核对模式每 5 秒检查一次 | 3.2 到 3.7 | `src/main/resources/application.yml` 的 `fairdrop.registration` |
| 持续负载下确认延迟能到几百毫秒；不可路由的消息照样回确认，mandatory 时先 return 再 ack | 2.2 什么时候告诉用户登记成功；3.2 等 RabbitMQ 确认收下；3.3 请求线程和发送线程池；六、面试追问 | RabbitMQ 官方文档 [Consumer Acknowledgements and Publisher Confirms](https://www.rabbitmq.com/docs/confirms)，不是测的 |
| 管理 API 统计延迟：默认 4.23–9.27 秒，`collect_statistics_interval = 1000` 时 4.14–5.33 秒，各 10 轮 | 3.6 截止和开抽前检查；六、面试追问（静置期为什么是 15 秒）。章里只用了 5.33 秒，默认配置下的数指到 `docs/design.md` | 根目录 README「开抽前检查」的「为什么要静置期」（2026-11-28 本机实测，Apple M1 Pro，Colima 4 vCPU 6GiB，RabbitMQ 4.3.6 单节点），原始记录不在 `bench/results` 里 |
| 测试环境表 | 4.1 压测怎么设计（在什么机器上测） | `bench/REPORT.md` 第 1 节 |
| 主压测 6 轮：用时、QPS、P50 / P95 / P99、错误率、202 | 4.2 登记压测；六、面试追问 | `{broker-confirm,redis-stream}-{low-c50,c200,c500}/summary.json` 的 `main`；汇总表「登记压测」 |
| 吞吐低 13.6% / 21.4% / 20.1%，P99 多 3.6 / 123.4 / 288.4ms | 4.2 登记压测 | 由上一行的 QPS 和 P99 算出；`bench/REPORT.md` 3.2 节 |
| 宿主机 CPU 94%–97% | 4.2 登记压测（三档的 QPS 为什么都不动）；六、面试追问 | 同上 6 个 `summary.json` 的 `cpu.hostCpuLoadAvg`；汇总表「CPU」 |
| 主压测两套没有交替：BROKER_CONFIRM 那套先跑完，对照组那套后跑 | 4.2 登记压测 | `startedAt`：BROKER_CONFIRM 的 c200 22:45、c500 22:47，对照组的 c200 22:50、c500 22:51；c50 那两档在演练之后另跑，也是 BROKER_CONFIRM 在前（23:19、23:22） |
| 演练主轮 QPS / P99：BROKER_CONFIRM 1654 / 410.1、1616 / 423.2、1569 / 449.0；对照组 1893 / 367.8、1919 / 376.2、1863 / 398.4 | 4.2 并发 200 的四组对比（章里只用了算出来的差值） | `*-drill-run{1,2,3}/summary.json` 的 `main.qps`、`main.latencyMs.p99` |
| 吞吐低 12.6%、15.8%、15.8%，P99 多 42.3、47.0、50.6ms | 同上 | 按序号配对算：1 − 1654/1893 = 12.6%，1 − 1616/1919 = 15.8%，1 − 1569/1863 = 15.8%；410.1 − 367.8 = 42.3，423.2 − 376.2 = 47.0，449.0 − 398.4 = 50.6。任务说明里写的「约 13–16%、42–51ms」是这几个数四舍五入以后的样子 |
| 演练是交替跑的 | 同上 | `startedAt`：BC1 23:02、RS1 23:05、RS2 23:08、BC2 23:10、RS3 23:13、BC3 23:16 |
| 四组对比合起来：吞吐低 12.6%–21.4%、P99 多 42.3–123.4ms | 2.4 优化项比较；4.2 并发 200 的四组对比；六、面试追问；七、简历怎么写 | 上面两组的最小和最大 |
| 同一份代码前后隔 10 分钟左右 1267 和 359 QPS | 六、面试追问（QPS 才一千多） | `broker-confirm-ab-before-c200`（02:37 开始）和 `broker-confirm-ab2-before-c200`（02:47 开始）的 `main.qps`。两次都是修复前的 `src/main`（`533487e`），但 jar 是分别打的，sha256 不同（见各自的 `build.txt`），所以章里写「同一份代码」，不写「同一个 jar」。`build.txt` 里的 1 分钟 load average（开始前 / 结束后）：153.05 / 45.42 和 81.35 / 210.19 |
| 6 轮都正好 100000 行；第一次查询离最后一个响应 159–201ms；ready 在截止后 15.1–15.3 秒 | 2.4 优化项比较；4.5 截止之后；六、面试追问（章里没用 159–201ms） | 主压测 6 个 `summary.json` 的 `reconcile`、`afterClose`；汇总表「截止后」 |
| 「已回 200 但还没落库」峰值 BROKER_CONFIRM 300–598、对照组 82–373；章里只用 BROKER_CONFIRM 并发 50、200、500 的 449、598、300 | 六、面试追问（拿到 200 马上去查） | 同上 6 个目录的 `monitor.csv`（`ok200` 减 `dbRegistrations` 取最大，每秒采样一次）；`bench/REPORT.md` 3.3 节；汇总表「截止后」 |
| redis-master 容器 CPU 16%–21%（docker stats，100% = 1 核） | 4.2 登记压测（三档的 QPS 为什么都不动）；六、面试追问（Lua 串行会不会成瓶颈） | 主压测 6 轮，BROKER_CONFIRM 16%、17%、17%，对照组 21%、20%、19%；`bench/REPORT.md` 3.4 节 |
| 各容器 CPU：RabbitMQ 67%–68%（只算 BROKER_CONFIRM 三轮）、MySQL 54%–70%；应用 JVM 2.04–2.21 核、压测客户端 0.54–0.84 核 | 4.2 登记压测（三档的 QPS 为什么都不动） | 主压测 6 轮的 `docker-stats.csv` 和 `summary.json` 的 `cpu`；`bench/REPORT.md` 3.4 节；汇总表「CPU」。对照组 c50 那轮 RabbitMQ 28%，原因没查明，章里没用 |
| 先调一次 `INFO server` 再 `SETBIT` 的脚本每秒 4.2 万–4.8 万次；只有 `SETBIT` 的脚本三轮之间差四成 | 六、面试追问（Lua 串行会不会成瓶颈） | `bench/results/info-cost/result.txt`：with_info 47927、48438、42230，plain 94162、70572、67069（94162 / 67069 = 1.40），`bench/info-cost.sh`，redis-benchmark 在主节点容器里直连，不是端到端；`bench/REPORT.md` 4.5 节 |
| Redis 命令超时 2 秒；受保护接口回 `503 SERVICE_BUSY` | 3.8 还没处理的情况；五、面试追问（Redis 或者 RabbitMQ 整个挂了） | `application.yml` 的 `spring.data.redis.timeout: 2s`。携带 bearer token 访问受保护接口时，`TokenRefreshInterceptor` 捕获可归类的 Redis 依赖异常（超时或连接异常）并标记 `AUTH_UNAVAILABLE`，随后 `LoginRequiredInterceptor` 返回 `503 SERVICE_BUSY` 与 `Retry-After: 1`；`RegistrationDependencyFailureIntegrationTest` 与 `AsyncRegistrationFailureIntegrationTest` 已覆盖相关依赖超时场景 |
| leak-check：复制延迟 3000ms，337ms 内 kill 有标记，288ms 内禁用代理没有，6 秒后看 | 4.3 演练怎么做、六、面试追问只写了结论，这几个数没进章 | `leak-check/result.txt` |
| 隔离在主轮第 20016–20059ms；全程 235.1–326.4ms | 没进章 | `*-drill-run{1,2,3}/failover.json` 的 `isolatedAtMsSinceMainStart` 和 `steps` |
| 演练结果表（复制延迟 P50、少的去重位、Stream 未投递 / 待确认、收到 200、库里行数、丢的人数） | 4.3 切主演练（对照组丢的是哪一段只列了第 2 次：对照组少 2001 个去重位、待确认 218、未投递 113，BROKER_CONFIRM 少 1281 个、0 / 0）；4.7 面试怎么讲这次压测 | `*-drill-run{1,2,3}/summary.json` 的 `failover.replicationLagBeforeFailoverMs.p50`、`failover.lostOnFailover.bitsOnOldMasterNotOnNewMaster`、`failover.oldMasterAtIsolation`、`reconcile` |
| 丢的人在隔离前 8–60ms 内拿到 200 | 4.3 切主演练（正文写的是断开复制连接前，隔离就是禁用复制代理） | `redis-stream-drill-run{1,2,3}/summary.json` 的 `reconcile.lostResponseEndMsRelativeToIsolation`（-8 到 -60），也可以看 `lost-users.csv` |
| 演练主轮全部 200，没有错误和 202 | 4.3 切主演练 | 6 个 `summary.json` 的 `main.byStatus` |
| 换款式：修复前 1795；修复后 1082、582、353 和 0、0、0；对照组 313 | 2.4 优化项比较；4.4 切主以后换款式；六、面试追问；七、简历怎么写 | `broker-confirm-drill-skuswitch-{before1,after1,after2,after3}`、`redis-stream-drill-skuswitch-run1` 的 `summary.json`（`reconcile.toldSkuDiffersFromDb`、`failover.skuSwitch`）；汇总表「切主演练：丢位后换款式」 |
| after2、after3 各 1 人 409 | 同上 | 同上目录 `failover.skuSwitch` 的响应统计；原因见 `bench/REPORT.md` 4.5 |
| 主轮 202：81182、81045、91650 | 同上 | 同上目录 `summary.json` 的 `main.byStatus` |
| 最后一个人拿到 200：主轮结束后 85.5、133.1、129.3 秒 | 4.4 切主以后换款式；六、面试追问 | 同上目录的 `windows.json`（`bench/failover_windows.py` 从 `requests.csv` 算） |
| 修复第一版：换款式在隔离后 382.4ms 开始，1387 人全是 409 | 没进章 | `broker-confirm-drill-skuswitch-run1` 的 `failover.json`（`skuSwitch.startMsSinceMasterIsolated`）和 `summary.json` |
| 这几次演练时宿主机上有别的负载 | 没进章 | `bench/REPORT.md` 4.5「环境」；`host-load.txt` |

## 章里删掉或压缩、留在这里的内容

### 换款式演练的完整表（带提交号）

| 结果目录 | 代码 | 新主上少的去重位 | 换款式那一轮的响应 | 主轮 200 / 202 | 隔离前后 QPS 比值 | 回了 200、款式和库里不一样 |
|---|---|---|---|---|---|---|
| `skuswitch-before1`（修复前） | 533487e | 1795 | 200 1795 | 100000 / 0 | 1.09 | 1795 |
| `skuswitch-run1`（第一版修复） | 084ac78 | 1387 | 409 1387 | 27011 / 72989 | 0.78 | 0 |
| `skuswitch-after1`（修复后） | 7898450 | 1082 | 202 1082 | 18818 / 81182 | 1.07 | 0 |
| `skuswitch-after2`（修复后） | 7898450 | 582 | 202 581、409 1 | 18955 / 81045 | 0.48 | 0 |
| `skuswitch-after3`（修复后） | cd861c7 | 353 | 202 352、409 1 | 8350 / 91650 | 1.05 | 0 |
| `redis-stream-skuswitch-run1`（对照组，不改） | 254acb1 | 313 | 200 313 | 100000 / 0 | 0.49 | 313 |

结果目录前面省掉了 `broker-confirm-drill-` / `redis-stream-drill-`。after3 和对照组的提交只比 7898450 多了结果文件和 `bench/info-cost.sh`，`src` 一样。

章里没有写的几条：

- 隔离前后的 QPS 比值（上表）。after2 的 0.48 原因没查清，对照组那次也是 0.49，不能算成核对模式的代价。章里没有写隔离前后的 QPS，也没拿它说核对模式慢了多少。
- 核对模式持续时间：run1、after1–after3 分别 81.0、93.1、198.7、229.4 秒，都在主轮结束后 13.4–22.4 秒退出（`verify-mode.log`）。
- 对照组 313 人的拆分：261 人是换款式那次（告诉 B、库里 A），52 人是主轮那次（告诉 A、库里 B）。
- 不切主时修复前后的背靠背 A/B：1267 / 1028、1147 / 359 QPS，两对方向相反；每个请求的应用 CPU 时间修复前 1.46、1.86ms，修复后 1.54、1.49ms。章里只用了 1267 和 359 说明波动。
- `INFO server` 的开销：`info-cost/result.txt`，只有 `SETBIT` 的脚本每秒 67069–94162 次，先调一次 `INFO server` 的每秒 42230–48438 次，倒推每次多 6.5–10.3 微秒（`bench/REPORT.md` 4.5 的算法）。章里只写了「多调一次 `INFO server`，没有多出网络往返」。

### 旧稿「放弃的做法」完整表

根目录 README 的「切主之后：核对模式」那一条指向旧稿 2.5 节的这张表。章里只留了前四行的意思（第 3、4 行合成「`WAIT`」「应用自己盯切主」两行），完整的在这里：

| 做法 | 为什么不用 |
|---|---|
| 新登记也先查库 | A 还在队列里没落库时查不到，B 照样 200 |
| 回答之前等到这个人的行落库（轮询库） | 每个请求都要等一个消费批次（最多 1 秒）再多查几次库，闭环下吞吐跟着掉；「202 + 我的登记」本来就有 |
| 同步写库 | 就是方案对比里否掉的做法，没有削峰 |
| 每次写完 Redis 之后 `WAIT` 从节点 | 每个请求多一个复制来回（演练里就是 1 秒）；`WAIT` 只说明从节点收到了，不保证切主不丢；脚本里也不能调 `WAIT` |
| 库里改成「后到的覆盖」或「最早受理的赢」 | 改了「款式在首次受理时就定了」的规则；同一个人两次都拿到 200、款式还不一样，总有一次是错的；按受理时间比还要信各实例、各 Redis 的时钟 |
| RabbitMQ 消息去重插件 | 不是官方自带的；也解决不了「回了 200 B、库里是 A」，只是把 B 挡在队列外 |
| 消费端发现「同一个人两个款式」再处理 | 只能事后发现，用户已经拿到了错误的 200 |
| 应用自己盯着切主（Sentinel 事件、定时比 `run_id`） | 和 `SETBIT` 不在一个原子操作里，事件到之前、两次比较之间的请求照样错。放在脚本里，判断和受理是同一次执行 |
| 用 `master_replid` 代替 `run_id` | 重启时也会变，没有好处；`run_id` 在 `INFO server` 里，取起来一样 |
| 退出时用「哨兵消息」确认切主前的消息都落库了 | 要多发一种消息、消费端多认一种消息；用静置期加「队列排空」，和开抽前检查是同一套判断，不用新东西 |

### 旧稿的【实测】清单

正文里标了【实测】、还没有数字的地方（都在演唱会外壳那条简历里，那条已经挪出章，见下一节）：

1. 演唱会外壳的切主演练：登记人数、正式做几次、对照组每次「提示成功却不在名单」的组数、本方案的组数。
2. 演唱会外壳的代价：吞吐比对照组低多少、P99 多多少。

正文没有标【实测】、但面试可能被问到、目前没有数字的：

3. 同步写库方案的瓶颈：没写也没压。第 10 章实现同步登记、第 11 章压出基线以后，第 12 章「什么时候告诉用户登记成功」的表和第一道面试追问要回来改。
4. 截止后积压排空时间：消费端一直跟得上，没测出来。要先造出消费端跟不上的场景。
5. 丢位后换款式在「第一条还在队列里排着」时的规模化场景：只有集成测试，和第 4 条是同一个前提。

### 演唱会外壳的简历（等第 22 章的外壳实现了再写）

旧稿第五节的原文，数字全是【实测】占位。潮玩的 20、113、23 → 0 是单人登记测出来的，不能搬到这一条上：

> **登记洪峰与一证一票**：针对开放后和截止前的登记洪峰，用一个 Redis Lua 原子地完成登记人与同行人的证件去重，同一场次的 key 用 hash tag 落在同一个 slot，并用 Redis 时钟统一判定截止；登记经 RabbitMQ publisher confirm 确认持久化后才返回成功，消费端批量落库、唯一索引兜底，主队列和死信队列都排空才开抽。Redis 切主演练（复制链路加 1 秒延迟，【实测】万人登记，各做【实测】次）中，对照组每次【实测】组提示成功却不在名单里，本方案为【实测】；代价是吞吐比对照组低【实测】%，P99 多【实测】ms。

和潮玩那条比，原理是同一套（确认点、去重位先于确认的修法、开抽条件），变的是：

- 去重从一个人变成一组人，丢的时候要按组数，一组里丢一个人也算丢；
- 同行人换人、换票档，对应潮玩的「换款式 409」，规则要重新定；
- 演练要重跑，按组对账。

### 旧稿里删掉的其他内容

- 开头的元信息（「这是这门课真正新写的第一章」「这一章我要讲清楚一件事」）和「本章数字的出处」链接；
- 「这一章的代码在哪」那张文件表（文件路径都写在了各段代码上面）；
- 所有代码片段上的行号，以及「下文的代码片段都是从仓库里原样摘的」；
- 「测试日期 2026-11-28」；
- 字符画的流程图（改成了 Mermaid）；
- 「自己跑一遍」那一节的命令清单（`bench/REPORT.md` 第 8 节和根目录 README 里都有，第 11 章压测会讲怎么跑）；
- Lettuce 各有一次 Reconnecting / Reconnected 的观察（推断，没有验证）；
- 预演（2 万人、第 5 秒切主，丢 312 人）。
