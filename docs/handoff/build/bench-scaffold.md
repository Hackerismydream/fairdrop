# 模块 bench-scaffold：统一压测脚手架（空闲判定、结果目录约定、三种确认模式矩阵、窗口总入口、指标索引）

- 依赖（必须已经合进 main）：walkfix
- 对应课程章节：第 11 章 压测（脚手架和方法）；第 10–12 章用它的数字
- 需求编号：NFR-BENCH（新编号：压测结果可追溯、可复跑）
- 规模：M

## 任务说明

## 通用约束
- 仓库在 ~/code/fairdrop。从最新的 main 拉分支 feat/bench-scaffold，做完 rebase 到 main，在本地合并，不推送。不改 course/ 下任何文件；README、docs 冲突时以 main 上的新内容为底。
- 整台机器只有一套 compose（项目名、端口固定，只有独立的 docker-compose 命令）；跑测试、起应用、跑压测之前先拿 compose 锁（walkfix 模块建的，make 里的 lock 目标）。
- Maven：make test MVN_ARGS='-s ~/.cache/fairdrop-maven/settings.xml'，路径只在命令行里用。
- 代码、文档、提交信息里不能出现公司名、公司邮箱、内网源、本机绝对路径、密钥。
- 压测脚本只在 bench profile（库 fairdrop_bench、Redis db 2、名字带 .bench 的队列）上跑；冒烟结果放 bench/results/local-*，不进 git。
- 文档中文、句子平实，不写金句，不写「不是 A，而是 B」这类对照句；没测过的数不写。
- 交付前 make test 通过；更新 docs/benchmark.md、bench/REPORT.md（只加「怎么复跑」一节，不改历史数字）、CHANGELOG.md。

## 先读
- docs/benchmark.md；bench/REPORT.md 全部（尤其第 3、4.5、6、7 节：宿主机 CPU 打满、load average 很高、同一个 jar 359 到 1267 QPS）；bench/lib.sh、app.sh、load.sh、prepare.sh、run-load-suite.sh、drill.sh、summarize.py、LoadGen.java、failover_windows.py；docker-compose.yml（注意 MySQL 前面没有 Toxiproxy 代理）。

## 范围
给统一压测窗口用的全部公共脚本，以及 modes、drill 两块。后面每个模块往 window.sh 里加自己的块。

## 结果目录约定（bench/lib.sh）
- bench_begin <块> <名字>：BENCH_WINDOW 设了就写到 bench/results/<窗口>/<块>/<名字>.partial/，没设照旧写 bench/results/<名字>.partial/；bench_end 写完 host-after.txt 后改名去掉 .partial，再写 DONE（内容是开始、结束时间和用时秒数）。同名目录已有 DONE 就跳过，只有 .partial 就删掉重跑。drill.sh 现在「目录存在就拒绝」的逻辑改成这个约定。
- 每个结果目录都有：build.txt（提交、src 有没有未提交改动、jar 的 sha256、java -version、应用实际生效的 bench 开关，从 /actuator/env 或应用启动日志里取）；env.txt（Redis PING 往返 100 次的 P50/P99、MySQL SELECT 1 往返 100 次的 P50/P99、宿主机和虚拟机的时钟差：date 和 SELECT NOW(3) 对比）；host-before.txt（hostcheck 的输出）；host-after.txt（uptime、top 摘要、一次 docker stats）；host-cpu.csv（运行期间每 5 秒采一次 fairdrop 以外进程的 CPU 合计）。
- load.sh、drill.sh、run-load-suite.sh 都改成调这两个函数。

## 空闲判定（bench/hostcheck.sh）
- 不看 load average（macOS 上它把 Colima 虚拟机线程也算进去，REPORT 里应用停着时见过 22.81 和 221.32）。看三项：CPU 空闲率（top -l 2 的第二次采样）≥ 阈值；fairdrop 以外进程的 CPU 合计（ps 采样两次取平均，排除当前脚本的进程树，以及白名单里的进程名，比如启动窗口的 agent 和终端）≤ 阈值；Colima 里 fairdrop 以外的容器数为 0。
- --baseline 10：空跑 10 分钟，输出三项的分布和建议阈值。默认阈值在本模块冒烟时按基线定，写进 bench/hostcheck.conf。
- 不满足就每 30 秒再看，最多等 N 分钟（默认 10），超时退出码 2。
- 时钟差超过 50ms 退出码 3（window.sh 遇到就停）。

## 三种确认模式矩阵（bench/run-mode-matrix.sh）
- 参数：--users（默认 10 万）、--concurrency（默认 50,200,500）、--rounds（默认 3）、--modes、--mysql-cpus（可选）、--aa <模式>（A/A 噪声组）、--profile（sharded 由 shard-migrate 模块接上）。
- 循环顺序：for 轮 → for 并发 → for 模式，模式按拉丁方轮换（第 1 轮 SYNC_DB、BROKER_CONFIRM、REDIS_STREAM；第 2 轮 BROKER_CONFIRM、REDIS_STREAM、SYNC_DB；第 3 轮 REDIS_STREAM、SYNC_DB、BROKER_CONFIRM），保证配对的几次在时间上相邻。
- 每一次：hostcheck → prepare → 起应用（bench profile，传 fairdrop.cache.enabled=false、fairdrop.ratelimit.registration-enabled=false；这两个开关由 cache、antiscalper 模块实现，现在传了不起作用也没关系）→ 预热 2 万 → 正式 N 人 → 截止、等 ready、对账 → 冷却 60 秒。
- 每次除了 LoadGen 的 summary.json，再写 db-cost.json：从主轮开始到库里行数达到 N 为止，MySQL 的 Com_commit、Com_insert、Innodb_os_log_fsyncs（或 Innodb_data_fsyncs）增量，MySQL 容器 cgroup cpu.stat 的 usage_usec 增量（docker exec 读），都除以请求数换成「每千次登记」；另写每个请求的应用 CPU 时间。
- --mysql-cpus 0.5：开跑前 docker update --cpus 0.5 限住 MySQL 容器，trap 里恢复，host-after.txt 里核对已恢复。这一档是「库是瓶颈」的对照。
- 一次被 hostcheck 判忙或被标成运行中受干扰（host-cpu.csv 平均超过阈值），这一轮这个并发下的三种模式一起重跑，不单补一次。
- 输出 <窗口>/modes/<模式>-c<并发>-r<轮>/。

## 演练块
- drill.sh 输出 drill-summary.json：主轮 200 数、主轮 202 数、告诉了成功却不在名单里的人数、补登后最终进名单的人数、最后一人第一次拿到 200 距主轮结束的秒数，以及 failover.json 的切主时刻和主轮用时（检查切主落在主轮当中）。
- window.sh 的 drill 块：BROKER_CONFIRM、REDIS_STREAM 交替各 3 次（复制延迟 1000ms、第 20 秒、并发 200、10 万人），--sku-switch 同样交替各 3 次。

## 窗口总入口（bench/window.sh）
- 用 caffeinate -dimsu 包住整个运行，防止睡眠。
- 参数：--window <名字>（必填，设 BENCH_WINDOW）、--segment 1|2|3、--only <块>、--from <块>、--dry-run。
- --dry-run 打印要跑的每一项和估计时长：时长取这一项最近一次冒烟或正式运行在 DONE 里记的用时，按规模线性换算；没有记录的标「未测」。
- 开始时写 <窗口>/window.json（提交、jar 的 sha256、机器规格、hostcheck 阈值、开始时间），结束时补结束时间。每一块开始前检查时钟差。
- DEEPSEEK_API_KEY 只在 ai 块调 eval.sh 的那一条命令上带（ai-rule 模块接），window.sh 只检查变量在不在，不打印，其他块启动的应用拿不到这个变量。
- 本模块实现框架和 modes、drill 两块；segment 1 = modes、drill。

## 指标索引（bench/resume-metrics.yaml 和 summarize.py）
- resume-metrics.yaml 登记「简历条目 id → 指标名 → 结果目录的 glob、JSON 路径、聚合方式（range：取最小到最大；all-zero：每次都必须是 0；all-true；sum）」。本模块登记 reg-confirm 的五个数和 modes 的成本数字。
- python3 -I bench/summarize.py --window <名字> 生成 bench/results/<窗口>/INDEX.md：每个指标一行，写聚合结果和对应的文件与字段；找不到文件、all-zero 不成立时，退出码非 0 并列出原因。原来的汇总表保留。

## 预跑 w0
合进 main 后，马上用 BENCH_WINDOW=local-w0 跑一次 run-mode-matrix.sh --rounds 1 --concurrency 200，再加一组 --aa BROKER_CONFIRM 和一组 --mysql-cpus 0.5 的两种模式，看三种模式在这台机器上能不能区分开、A/A 的波动有多大。结果不进 git、不写进文档，在交付说明里报给主人。

## 冒烟
- hostcheck --baseline 10 一次，定阈值。
- bench/run-load-suite.sh SYNC_DB 200 local-sync-db 跑通（SYNC_DB 以前没有正式跑过）。
- run-mode-matrix.sh --users 10000 --rounds 1 --concurrency 50 跑通，db-cost.json 字段齐全。
- window.sh --window local-dry --dry-run 能打印计划；--only drill 用小参数跑通一次。

## 不做
- 不改应用代码（除了让 build.txt 能读到生效的开关）；不跑正式数字。

## 要改的文档
- benchmark.md：结果目录约定、hostcheck 的三项和阈值怎么定、BENCH_WINDOW、run-mode-matrix 的参数和成本口径、window.sh 的用法和分段、resume-metrics.yaml 怎么登记、INDEX.md 怎么生成。REPORT.md 加「怎么复跑」。

## 验收标准

- bench_begin、bench_end 生成的每个结果目录都有 build.txt、env.txt、host-before.txt、host-after.txt、host-cpu.csv 和 DONE；中断后只留下 .partial，续跑时被删掉重跑
- hostcheck.sh 不看 load average；--baseline 能输出建议阈值；时钟差超过 50ms 退出码 3
- run-mode-matrix.sh 按「轮 → 并发 → 模式」嵌套、拉丁方轮换；db-cost.json 有每千次登记的提交、fsync、MySQL CPU 秒；--mysql-cpus 结束后 MySQL 的 CPU 限制已恢复
- drill.sh 输出 drill-summary.json 的五个数，并检查切主落在主轮当中
- window.sh 的 --dry-run、--only、--from、--segment 可用，用 caffeinate 包住；modes、drill 两块能跑
- summarize.py 按 resume-metrics.yaml 生成 INDEX.md，缺文件或 all-zero 不成立时退出码非 0
- SYNC_DB 冒烟和 1 万人矩阵冒烟跑通，结果只在 local- 目录
- w0 预跑的结论在交付说明里

## 要交付的压测或演练脚本（构建阶段只跑冒烟，不出正式数字）

bench/hostcheck.sh（空闲判定）、bench/run-mode-matrix.sh（三种确认模式同轮配对，含库侧成本、MySQL 限核对照、A/A 噪声组）、bench/window.sh（窗口总入口，含 modes、drill 两块）、bench/resume-metrics.yaml 和 summarize.py（指标索引）。只跑冒烟和 w0 预跑，不出正式数字。

## 对已有表和接口的改动

无（只改 bench/ 下的脚本和 LoadGen；应用只加一个读取生效开关的方式）。

## 这个模块要支撑的简历条目

最后统一压测时要靠这里的脚本测出下面的指标。脚本和数据口径要能直接测出它们。

### reg-confirm

- 草稿：登记洪峰与确认点：登记集中在开放后和截止前几分钟，「提示成功却不在名单里」属于公平性事故。用 Redis Lua 按 Redis 时钟判截止、BitMap 一人一签，登记经 RabbitMQ 落盘确认后才回成功，Redis 切主后只按库里的行回答成功。切主演练中，Redis 受理即成功的做法有 {a}–{b} 人提示成功却不在名单里，本方案 {0} 人；代价是切主后 {x}%–{y}% 的登记先回「处理中」，补登一轮后全部进了名单。
- 指标：每次演练两种模式各报五个数，都写进 drill-summary.json 和 INDEX.md：(1) 主轮 200 人数；(2) 主轮 202 人数；(3) 告诉了成功却不在名单里的人数 = 主轮和补登轮收到 200 的用户集合减去截止、开抽前检查 ready 之后 MySQL fd_registration 里这场发售的用户集合，逐人对账（lost-users.csv 行数）；(4) 补登后最终进名单的人数；(5) 最后一人第一次拿到 200 距主轮结束的秒数。简历里的 {a}–{b} 是 REDIS_STREAM 三次的 (3) 的最小到最大；{0} 要求 BROKER_CONFIRM 三次的 (3) 都是 0；{x}–{y} 是 BROKER_CONFIRM 三次的 (2)÷10 万。另报丢位后换款式：回了 200、回显的 skuId 和库里最终 sku_id 不一样的人数（sku-mismatch.csv 行数），只进话术。
- 怎么测：统一压测 w1 的 drill 块，在最终 jar 上跑，缓存和登记限流用 bench 开关关掉（build.txt 里记下生效的开关）。bench/drill.sh 复制延迟 1000ms、主轮第 20 秒先禁用 redis-app 和 redis-replication 两个代理再 docker kill 旧主、REPLICAOF NO ONE、代理切新主；并发 200、10 万人。BROKER_CONFIRM 和 REDIS_STREAM 交替各 3 次（B、R、B、R、B、R），丢位后换款式（--sku-switch）同样交替各 3 次。每次之前 hostcheck、之间冷却 60 秒；被标成忙的那次连同配对的另一种模式一起重跑。结果在 bench/results/w1/drill/<模式>-drill-r<轮>/ 和 <模式>-skuswitch-r<轮>/。条件：Apple M1 Pro 10 核 16GB，Colima 4 vCPU 6GiB，JDK 21 -Xms2g -Xmx2g。2026-11-28、29 的旧结果（加核对模式之前的代码，以及修复前 1795 人那一次）留在 bench/REPORT.md 当历史，不进简历。同一窗口的 modes 块给出代价数字（进话术，不进简历）：三种确认模式同轮配对的每千次登记 Com_commit、fsync 增量、MySQL 容器 CPU 秒、每请求应用 CPU 时间，以及 MySQL 容器限到 0.5 核时两种模式的 QPS、P99 和 202 数。
- 脚本：bench/drill.sh（已有，walkfix 修冒烟参数，bench-scaffold 接上结果目录约定并输出 drill-summary.json）；bench/run-mode-matrix.sh（bench-scaffold 新写，三种确认模式同轮配对、库侧成本、MySQL 限核对照、A/A 噪声组）；bench/window.sh 的 drill、modes 两块。
- 面试官会追问：
  - 为什么不直接同步写库？——答：按 modes 块的同轮配对说：同步写库每次登记一次提交、一次 fsync，本方案批量提交，每千次登记 fsync 从 {p} 降到 {q}；MySQL 限到半核时同步写库 P99 {r}、本方案 {s}。如果这台机器上同步写库端到端更快，照实说「这台笔记本上同步写库更快，代价是库要扛全部峰值」，不讲倍数
  - broker 确认要等几百毫秒，为什么不用 Redis WAIT？——答：WAIT 只保证从节点内存里有，整组掉电还会丢；Redis 和 MQ 两份数据之间断了还要补偿；确认是异步回调，请求线程不阻塞
  - 对照组每次丢的人数为什么正好等于切主那一刻 Stream 还没投递的条数？——答：受理即成功的登记只在旧主内存和 Stream 里，切主时没复制过去、没投递的那部分跟着旧主丢了
  - 两边当时各有多少人拿到 200？——答：直接给五个数，承认本方案切主后大量 202，但 202 的人补登后全部进了名单，对照组全是 200 却丢了人
  - 核对模式的代价是什么？——答：从切主后第一次登记到队列排空后静置期结束，新登记都回 202、要补登一轮，演练里最后一人拿到 200 比主轮结束晚 {t} 秒
  - 演练为什么要先断开复制链路再 kill？只 kill 会怎样？——答：只 kill 时旧主在关闭前可能把最后的写入同步完，测不出丢失（bench/results/leak-check/result.txt）
  - Redis 正常重启也会进核对模式吗？——答：按 walkfix 的实测结论回答：开关打开时，重启前窗口已开的进、重启后才开放的不进；开关没打开时照实说都会进
  - RabbitMQ 是单节点 classic 队列，确认只说明一个节点写了盘，生产上怎么做？——答：quorum 队列多数派确认，代价是延迟更高

## 另外要带上的

**统一压测要带上的（写课程的那个聊天提的，第 10–12 章要用）**
- 三种登记模式都要跑：SYNC_DB、BROKER_CONFIRM、REDIS_STREAM。10 万个不同用户，并发 50、200、500，按 ABCABC 交替，每种至少 3 次。
- 每次跑之前记一下机器负载：`uptime`、`docker stats` 各一份，再加 CPU 占用最高的几个进程，和结果放在一起。
- LoadGen 除了分位数，还要存每个请求的延迟原始值，或者存一份直方图，第 11 章要画延迟分布图。
- 切主演练里 SYNC_DB 也跑三次，第 12 章的对比表要放实测数。成本太高可以不做，但要告诉那个聊天。
- 结果放进 bench/results/，目录名要能看出是哪种模式、第几次。

事项 25 的压测不单独跑，并进这一轮。第 24–26 章用 docs/interview/ 做底稿。每个构建 workflow 跑完，把对已有表和接口的改动转给那个聊天。

