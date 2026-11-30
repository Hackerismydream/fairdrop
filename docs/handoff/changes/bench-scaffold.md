# bench-scaffold 给课程的变更清单

## 表、接口与运行行为

业务表、索引和 HTTP 接口沿用 walkfix。bench profile 启动时多记一行 `Bench config`，列出实际读取的确认模式、缓存、登记限流和 Redis 重启豁免配置。当前缓存和登记限流开关只传值，实际功能以第四版后续模块为准。

`bench/prepare.sh` 只重建 `fairdrop_bench`。开发库升级仍用 `make db-migrate`。已有 DONE 的配对跳过，中断的配对整组重跑；历史无 DONE 的目录会保留并提示换名。脚手架不改业务处理路径。

## 用到的模式

模块说明未指定设计模式。本次扩展现有 bench 脚本和 bench profile 的启动日志，没有新增业务包、跨模块 Java 调用或事务边界。LoadGen 沿用已有 HTTP 接口，指标汇总按登记文件读取各脚本的输出。

## 第 10–12 章

- 第 11 章复跑命令用 `bench/window.sh --window <名字> --segment 1`。建议先加 `--dry-run` 核对计划。三模式按轮和并发配对轮转，A/A 和单独限 MySQL 到半核的结果分开看。对照粒度是同一轮、同一并发。
- 时延分布用每个主轮的 `requests.csv`。宿主机空闲看 CPU idle、非压测进程 CPU 和其他运行容器数。load average 仍在运行快照中。MySQL 成本计到发售库行数达到人数，分母是主轮人数。
- 第 10、12 章的切主对比改从 `drill-summary.json` 和窗口的 `INDEX.md` 取。普通演练与丢位后换款式分别配对，并补 SYNC_DB 普通演练。第 12 章引用的历史实验继续用当时的构建和表格。主轮和补登的 200 合在一起按用户去重。换款式的 200 单独按用户对账，检查是否入库及回显款式。两份缺席名单可能包含同一人。
- 业务代码中仅新增 bench 启动日志。原有章节引用的业务接口及其响应格式相同。`docs/benchmark.md` 新增「统一窗口怎么跑」，`bench/REPORT.md` 新增「怎么复跑」，旧标题保留。本次 local 运行均为冒烟，不上简历。

课程引用「切主后先回处理中」时，取主轮响应结束时刻在隔离后的 202 数，同时给出占后段响应数和占全轮人数的比例，引用时注明分母。整轮 202 比例保留供对照。写「零丢人」要核对可追溯的失败与替换现场、换款式的独立丢人清单以及实际丢位门槛。第一条代理隔离请求发出前，演练即写入开始标记。开始前中断只留档。开始后缺对账汇总须标明具体现场和豁免原因，该次不计入零丢失证据。归档中已落盘的三份核对清单逐份列行数，有数据或文件不完整就会阻止豁免。已对账的归档现场一旦出现丢人，即使后来复跑成功仍会让 INDEX 失败。显式 COMMIT 只作原始诊断，不列入 INDEX 的每千次提交指标。新增窗口块的脚本、参数、结果和索引约定见 `docs/benchmark.md` 的「后面的模块怎么加块」。

## 两个改表模块的测试能否并行

可以同时写代码，也可以各自编译。共享 compose 上，集成测试一次只能运行一套；两个都用 `make test` 时，后拿锁的排队。直接并发执行两个 Maven 集成测试，会在对方运行过程中删表、重建表或清队列。

| 证据 | 对调度的含义 |
|---|---|
| `docker/mysql/init/00-databases.sql:4` 和 `src/main/resources/application-dev.yml:4` | 卷初始化时建立独立测试库 `fairdrop_test`。开发应用使用 `fairdrop`。 |
| `src/test/java/com/fairdrop/support/IntegrationTestBase.java:33`、`src/test/resources/application-test.yml:4`、同文件第 9–11 行 | 所有工作区的 test profile 默认连同一地址和库名。每个新的 Spring 测试上下文，先执行当前分支的删表脚本，再执行当前分支的 schema。复用同一上下文的测试方法共用表。 |
| `src/test/resources/db/test-drop-tables.sql:2`、`src/test/java/com/fairdrop/db/TestDropTablesTest.java:29` | 按表名清理，当前分支只认识自己声明的表。跨分支新增的表可能残留。加表应同步更新 schema、删表清单和迁移，并检查合并后的 schema。 |
| `src/test/resources/application-test.yml:16`、同文件第 33–37 行，`src/test/java/com/fairdrop/support/TestStateReset.java:51` | 还共用 Redis db 1、RabbitMQ 的 .test 队列及代理；上下文初始化会清 Redis 前缀、清队列并恢复代理、MySQL 可写状态。单独换个库名仍不足以并发集成测试。 |
| `Makefile:32`、`Makefile:52`、`Makefile:61` | `make test` 和 `make integration-test` 都通过同一把 compose 锁运行。按模块依赖安排开发，将测试、起应用、压测和故障演练串行排队。 |

## 交付与验证

- 业务表无迁移，预留的 0002 未使用。`bench/check-migrations.sh origin/main` 验证新库无需迁移，从第四版基线连续迁移两遍与新库一致。
- walkfix 和本分支的后端测试均为 226 项，前端均为 60 项。本分支 `make test` 失败、错误、跳过均为 0。`make web-test` 通过 12 个文件的 60 项测试。18 项脚手架回归另覆盖失败现场续跑、换款式 200 丢人、切主实际丢位、隔离前后 202、挂断恢复配额和跨块估时。新增回归区分切主前中断、切主后缺对账、已有对账的归档现场，并覆盖终端断开后的清理。两项追加回归在第一条隔离请求抵达时读取开始标记，并用汇总落盘前已有两条明细的现场验证豁免失效。
- SYNC_DB 单套件、三模式 1 万人矩阵、1 万人普通切主与换款式演练已跑通。每个切主事件均落在主轮中。完整参数和输出在 PR 描述。w0 用 PR 分支构建预跑，数字只在交付说明使用。正式 w1 等最终构建和空闲窗口。
- 正式窗口运行 `bench/hostcheck.sh --clock`。本次只读采样在 9 分钟内多次越过 50 ms，又回到门槛内，方向也有变化。VM 已有常驻 NTP；正式窗口前需校时并复测。第 11 章应保留这一前置条件。手动命令见 `docs/benchmark.md` 的「正式窗口前校时」。

## 提交

- `ce79277` 引入统一窗口、矩阵、演练和指标索引。
- `a12b26b` 增加本地冒烟的时钟记录、只读检查和正式窗口的校时步骤。
- `92e5b89` 修复失败留证、换款式对账、实际丢位校验、隔离前后 202、挂断恢复和跨块估时。
