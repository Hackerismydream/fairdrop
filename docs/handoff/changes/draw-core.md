# draw-core 改了什么

## 表与付款交接

- `fd_drop` 新增 `config_hash CHAR(64)`、`config_snapshot MEDIUMTEXT`、`draw_freeze_at DATETIME(3)`。三列可空，旧场次第一次访问公示或开抽时补齐。已有开发库执行 `make db-migrate`。
- `fd_draw` 按 `(drop_id,round_no)` 唯一，记录链参数、轮次、状态、阶段时间、人数、哈希和租约。`fd_draw_entry` 固化入围名单。`fd_draw_exclusion` 记录管理员决定。`fd_draw_commit_log` 留存承诺。`fd_draw_log_head` 串行分配本外壳的日志序号。
- payment 模块的发单扫描条件是 `fd_draw.status='PUBLISHED'`。用同一 `drop_id,round_no` 读取 `fd_draw_result`，`won=1` 的 `user_id,bucket_key,bucket_rank` 分别对应收单人、桶、首轮名额。桶内名次从 1 开始。`won=0` 的所有行按 `bucket_rank` 递增供 backfill 取下一人。付款窗口读配置快照的 `paymentWindowMinutes`。抽签轮次从 1 开始，付款模块首轮名额分配从 0 开始。
- 入围、剔除和结果文件中的公开键都是 `entry_ref`。入围和结果保留内部 `user_id`、`seats=1`、`weight=NULL`。订单、递补游标和分配记录归后续模块。

## 接口

### draw-web 调用约定

时间字符串采用 `+08:00`，精确到毫秒。首轮 `roundNo=1`。公开接口允许匿名访问。管理接口使用 `Authorization: Bearer <token>`。

| 方法与路径 | 请求 | 成功响应 |
|---|---|---|
| GET `/api/drops/{id}/draw` | 无 | 200 公示 JSON，下载时命名为 `draw.json`。发布后即可查询 |
| GET `/api/drops/{id}/draw/entries.csv` | 无 | 200 UTF-8，每行 `entry_ref,bucket_key,seats`，按匿名编号升序 |
| GET `/api/drops/{id}/draw/exclusions.csv` | 无 | 200 UTF-8，每行 `entry_ref,reason_code`，按匿名编号升序 |
| GET `/api/drops/{id}/draw/results.csv` | 无 | 200 UTF-8，每行 `bucket_key,bucket_rank,entry_ref,score,won`，按桶名、数值名次升序，won 为 true 或 false |
| GET `/api/draws/log?after=0` | 可选游标，默认 0 | 200 NDJSON，每行 `{seq,skin,dropId,roundNo,drawJsonSha256,prevHash,entryHash,createdAt}`。`drawJsonSha256` 是不可变 `commitment` 对象的规范 JSON（键排序、UTF-8、无空白）的 SHA-256。每页最多 500 行，下一页传本页最后一个 seq，空响应表示结束 |
| GET `/api/admin/drops/{id}/draw` | 无 | 200 同公示 JSON，前端据此显示状态和时间线 |
| POST `/api/admin/drops/{id}/draw` | 无请求体 | 200 同公示 JSON。通过开抽前检查后可提前冻结，已冻结时返回当前进度 |
| GET `/api/admin/drops/{id}/draw/exclusions` | 无 | 200 数组，每项 `{userId,reasonCode,note?,decidedBy}` |
| POST `/api/admin/drops/{id}/draw/exclusions` | JSON `{"userId":23,"reasonCode":"MANUAL","note":"审核确认"}` | 204。userId 为正整数，手工新增允许 MULTI_ACCOUNT、RATE_ABUSE、MANUAL，SCALPER_LEAD 由线索复核写入和撤销；note 可省略，最多 255 字，请填写非个人信息 |
| DELETE `/api/admin/drops/{id}/draw/exclusions?userId=23` | 正整数查询参数 | 204。未冻结时重复删除仍返回 204 |

公示 JSON 随状态增加字段，空字段省略。

- `PENDING` 起含 `status,configSnapshot,configHash,freezeAt,waitingForRandomness`。`configSnapshot` 是可直接保存或计算 SHA-256 的原文字符串。解析后含 `schemaVersion,dropId,skin,opensAt,closesAt,drawAt,paymentWindowMinutes,skus:[{id,name,quota}],commitLeadMillis,beacon:{chain:{source,chainHash,genesis,period},round}`。genesis 为 Unix 秒，period 为秒。
- `COMMITTED` 起含不可变对象 `commitment:{algorithmVersion,dropId,roundNo,configHash,listHash,exclusionHash,entryCount,excludedCount,originalRound,beaconRound,lateCommit,frozenAt,committedAt}`。两个名单 CSV 开放。界面在此状态轮询；`waitingForRandomness` 仅在此时为 true。
- `SEEDED` 起含 `randomness,seed,seededAt`，信标提供签名时有 `signature`。`DRAWN` 增加 `drawnAt`。`PUBLISHED` 增加 `publishedAt,winnersByBucket`，例如 `{"sku:1":2,"sku:2":0}`，同时开放结果 CSV。
- 开抽前检查沿用 `GET /api/admin/drops/{id}/draw-readiness` 的 `ready,reasons,settleAfterCloseMillis`。编辑页建议抽签时间至少为「截止 + 静置期 + 承诺提前量 + 自动冻结余量」。`freezeAt` 是原轮次最晚承诺时间；自动冻结可以提前一个余量开始，倒计时可标「原轮次承诺截止」。draw-api 将提供 `DrandBeacon`、`GET /api/drops/{id}/draw/me`、「我的登记」的抽签字段和复算脚本的 `--online` 选项。

错误沿用 Problem Details，业务判断读 `code`。

| 状态 | code | 条件 |
|---|---|---|
| 400 | INVALID_REQUEST | 参数越界、请求体字段校验失败 |
| 400 | INVALID_REQUEST_BODY | JSON 或字段类型错误、未知 reasonCode |
| 400 | Spring 默认参数错误 | 路径、查询参数类型不对或缺少必填查询参数，可能没有 code |
| 401 / 403 | UNAUTHENTICATED / FORBIDDEN | 管理路由缺少登录态或 ADMIN 权限 |
| 404 | DROP_NOT_FOUND | 发售不存在、外壳不匹配；公示及状态查询对草稿、已取消发售也回 404 |
| 409 | DRAW_NOT_READY | 立即冻结时检查未通过，扩展字段 `reasons` 为中文原因数组 |
| 409 | DRAW_FILE_UNAVAILABLE | 名单尚未承诺或结果尚未公布 |
| 409 | DRAW_NOT_OPEN / DRAW_FROZEN | 发售状态不支持本次写入，或名单已经冻结 |
| 409 | DRAW_ALREADY_EXCLUDED / DRAW_REF_COLLISION | 重复剔除，或本轮匿名编号冲突导致整次冻结回滚 |

## 用到的模式

- `BeaconSource` 和 `QuotaBucketing` 是可替换的策略。本模块用 FixedBeacon 取得承诺轮次的信标值，潮玩外壳按款式确定名额。
- `DrawRunner` 按当前状态和租约推进抽签，`DropChangeNotifier` 在结果提交后发布 Spring 事件。
- 抽签代码沿用 `com.fairdrop.draw`。发布快照、锁发售、读取登记和款式名额等九处跨模块访问按 D14 交给 draw-layering，公开接口见上节。全量测试中的 AiArchitectureTest 3 项通过，覆盖模型网关的分层约束。抽签模块的跨模块边界在 draw-layering 验收。

## 行为与课程

- 第 07 章原有发布条件保留。发布事务同时固定抽签时间对应的原轮次、链身份、款式名额和配置哈希。第 04 章表清单增加第 4.2 节的六张表。第 10–12 章的开抽前检查成为冻结的实际门槛。
- 第 14 章可以从公开接口取四个文件，然后运行标准库脚本逐行复算。匿名编号参与打分，同分按匿名编号排。款式决定桶和名额，付款后再选门店，候补保存到最后一人。冻结与承诺一起提交，PUBLISHED 与发售 DRAWN 一起提交。用户端 `GET /api/drops` 列表中，这场发售的 `status` 变为 `DRAWN`，登记阶段 `phase` 继续显示 `CLOSED`。requirements.md 第 4.4 节和 architecture.md 第 7.2 节的标题去掉“计划中”。database.md 第 4.2 节把三个单表小节合成六表对照，课程文件没有引用这些旧锚点。
- 本模块使用可预测的本地 FixedBeacon。第 14 章当前可演示名单承诺和排名复算，公开 drand 信标的核对等 draw-api 交付后再演示。
- 第 14 章可通过 `bench/window.sh --window local-draw-smoke --only draw --smoke --users 10000 --rounds 1 --cooldown 0` 演示提前观察承诺、独立复算、四处篡改和十请求只冻结一次。窗口第二段为十万条安排 s1、s2、s3，主指标取库中取种到公布的秒数范围。
- 压测专用接口为 `POST /api/admin/bench/draw-fixtures?users=N`。dev 与 bench 同时启用，ADMIN，无请求体，成功 200 返回 `{"dropId":123,"registrations":10000,"freezeMarginMillis":120000}`。N 超出 2–100000 返回 400 `BENCH_USERS_INVALID`，缺失或非整数返回 400；库名不符或合成用户不足分别返回 409 `BENCH_DB_REQUIRED`、`BENCH_USERS_NOT_READY`；造数耗时超过截止时间时，发布返回 409 `DROP_ALREADY_CLOSED` 并留下已准备的草稿。401/403 沿用登录和权限错误码。前端继续使用前文的抽签公示接口。
- 第二步沿用现有发售、登记、抽签表，未新增迁移。冻结、打分排序、结果写入的分段计时由脚本单独启用 DEBUG 日志采集。明确口径见 docs/benchmark.md「抽签用时」。

## 说明里的缺口

1. 原说明把自动扫描开始与最晚承诺设在同一时刻，正常自动冻结也会迟到。审查 M2 已定：提前一个运行余量开始，默认与 bench 为 2 分钟，test 为 2 秒。该运行参数独立于承诺提前量。最晚承诺时间、原快照和顺延规则保持原有定义。准时和迟到均有自动路径测试。
2. draw.json 在取种和公布后增加字段。日志绑定其中固定的 commitment 对象，配置哈希绑定发布时保存的规范 JSON。按外壳记录链头和连续序号，外部存档用于发现历史改写。旧发售在首次公示或开抽时补配置。
3. 说明要求断言公开发售详情的阶段变化。`GET /api/drops/{id}` 由后续 cache 模块提供。当前集成测试直接读取 `fd_drop.status`，再通过用户端列表核对该场的 `status=DRAWN` 和 `phase=CLOSED`。cache 可监听公布事务提交后的 `DropChangeNotifier.drawn` 事件，通知失败可补送。保留原取消规则，已承诺的发售若在公布前取消，就停止推进，已追加的日志仍可查。后续 draw-api 按已定规则实现：承诺后、信标轮次产生前允许取消，产生后禁止取消；已承诺的发售取消后保留公示和两份名单，并把原因写入日志。
4. 说明同时要求自动冻结和十个手动开抽请求。独立压测 PR 用两场验证，保持计时场由调度器自动冻结；另一场同步放行十个请求，再查库核对唯一性。正式十万条用时留到统一窗口。

## 本地验证

- 基线后端 226 项、前端 60 项。
- `make test` 233 项，失败 0、错误 0、跳过 0，3 分 22 秒。新增 3 项单元、4 项集成。
- `make web-test` 的 lint、类型检查通过，12 个文件共 60 项测试通过。
- Python 标准库单测 2 项通过。Java 集成另通过 CLI 校验本地文件、公示 HTTP 接口和日志，并覆盖四类篡改。
- `bench/check-migrations.sh origin/main` 通过。旧版 ff4c7a7 连跑两遍迁移与新建库的表结构一致，新库再跑迁移也一致。
- 最终针对抽签事务另跑 DrawIntegrationTest，3 项全过，覆盖发售列表状态与 bench 提前截止保留原轮次。
- `npm run e2e` 走查用户端和管理端，1 项通过（5.0 分钟）。首次走查在 Redis 重启后读取验证码时收到 LOADING。复跑保留原用例、断言和真实重启，在重启命令返回前等 Redis 可以读键。共享开发库 fairdrop 为本次走查执行了增量迁移。走查进程关闭了自动抽签扫描，自动公布由 ScheduledDrawIntegrationTest 单独验证。
- 第四版断言提交 `257b94a` 的前两次全量测试分别有 2 项、1 项登记并发用例未通过，抽签的 7 项两次均通过。第一次有重复消息和 Redis 超时，第二次有 49 个请求在确认超时后返回 202。相同提交将测试 JVM 限为 768 MiB 堆、4 个可见 CPU 后，全量 233 项通过，失败、错误、跳过均为 0，用时 7 分 32 秒。三次使用相同的并发数、业务配置和断言。
- 合入第四版文档后运行 `make unit-test`，56 项通过，失败、错误、跳过均为 0，用时 34.375 秒。
- 本轮把 12 处合并冲突解决后，首次全量 269 项中有 1 项发现测试删表顺序与建表逆序不一致。修正顺序后重跑 `make test`，269 项全部通过，失败、错误、跳过均为 0，用时 3 分 9 秒（测试 JVM 堆 768 MiB、4 个可见 CPU）。
- 本轮 Python 3 项通过，包含独立的迟到公示文件及篡改用例。前端 lint、类型检查和 60 项测试通过。迁移检查验证新库重复执行、`b1e2ffe` 和 `3d867a0` 各跑两遍迁移后，三项表结构对比均一致。

压测分支以 `dbc549f` 为基线，`make test` 271 项通过。压测实现后全量同为 271 项，失败、错误、跳过均为 0，用时 4 分 4 秒。窗口脚手架 20 项、Python 复算 3 项通过，前端 lint、类型检查与 60 项测试通过，用户端和管理端浏览器走查 1 项通过（4.8 分钟）。迁移脚本验证新库执行迁移后结构一致，基线库执行两遍迁移后与新库一致。

### 压测 PR 的一万条冒烟（冒烟，不上简历）

- 窗口 `local-draw-1130-stage2`，种子 s1，结果目录 `bench/results/local-draw-1130-stage2/draw/seed-1/`。两个款式各登记 5,000 人，分别中签 1,000 和 100 人。独立复算器输出「10000 行一致，承诺迟到，已核对顺延轮次」。四类篡改各自返回 1，十请求竞争得到一场抽签、一条日志和两条入围记录。
- 自动冻结耗时 5,592.100 ms，超过当时 bench 的 2 秒余量。原轮次 30659444，实际轮次 30659446，`lateCommit=true`。按原轮次计算，承诺余裕为 −4,504 毫秒。客户端在实际轮次产生前 6.219 秒读到了公示承诺和日志。本场展示的是按公开规则顺延后复算一致。
- 本机这次的库内取种到公布为 5.383 秒，打分排序 81.135 ms，写结果 2,648.403 ms。当时的三项前提均通过。按修订后的四项口径，这场顺延样本不能贡献用时。DONE 记录其他进程平均占用 426.7% CPU（单核记 100%），窗口只跑了 draw 的首个种子。十万条三个种子的正式范围待统一窗口测量。

### 压测审查修订

第 14 章的十万条用时要求每个种子都命中发布时的原轮次，另核对逐行复算、篡改检出和实际轮次前的公示。造数接口返回本场的 `freezeMarginMillis`。发售窗口随登记数增加，bench 冻结余量 120 秒，承诺提前量 5 秒。摘要中 `originalRoundSlackMillis` 为原轮次最晚承诺时刻减实际承诺时刻，只有严格为正才可出数。进程结束后检查其他发售的计时行，排除主场与并发场，有干扰就记入 `FAILED.validity`。登记压测关闭抽签扫描，两类应用均使用 2 GB 堆、4 个可见 CPU。

第 14 章使用种子到公布的时间时应计入两次 1 秒扫描间隔。读完游标、写完名单两个 DEBUG 点用于下次定位冻结耗时。本轮沿用历史冒烟，一万条顺延样本只演示复算；120 秒余量下的实测结果待统一窗口。

合入 #40 后持锁清理构建并重跑 `make test`，289 项通过，失败、错误、跳过均为 0，用时 3 分 36 秒（测试 JVM 堆上限 768 MiB，4 个可见 CPU）。其中造数接口集成 2 项、冻结余量校验 1 项、自动扫描集成 3 项、抽签事务集成 10 项、分层守卫 1 项。Python 复算 3 项、窗口脚手架 21 项、离线抽签判定 5 项通过。新库执行迁移为空操作，基线 `1f1282b` 执行两遍迁移后与新库结构一致。窗口预览列出三个十万条种子。在临时目录对历史冒烟重新生成索引，旧摘要缺少原轮次命中证据，用时栏返回失败。

### 正式窗口前的复核与一万条冒烟

每个种子启动前先持锁查询本次 JVM 外壳（`trendy-toy`）内已发布、未冻结且可能在本轮结束前自动冻结的发售。查询同时看登记截止、冻结余量起点和第一轮抽签记录。旧发售缺失冻结时刻时按登记截止保守列入。单种子预计 10 分钟加每万条 2 分钟。遇到遗留发售，脚本打印编号、时间和手动清场命令，在创建种子结果目录前退出。登记压测每轮另在 `build.txt` 记录实际 JVM 参数，历史 10 核与现行 4 核的结果分别使用。

**冒烟，不上简历。** `a1a9649` 持锁执行 `bench/window.sh --window local-draw-margin-1130 --only draw --smoke --users 10000 --rounds 1 --cooldown 0`。计时场使用 s1，两款各 5,000 人。原轮次和实际轮次都是 30661534，`hitOriginalRound=true`、`lateCommit=false`，配置余量 120,000 毫秒，承诺余裕 118,787 毫秒。复算 10,000 行一致，四种篡改均被检出。两人场十个请求产生一场抽签、一条承诺日志和两条名单记录。

| 计时项 | 毫秒 | 占冻结总时间 |
| --- | ---: | ---: |
| 读完游标及逐行处理 | 98.580 | 10.30% |
| 排序、计算名单哈希、批量写完名单 | 845.429 | 88.34% |
| 其余冻结步骤（含写承诺和日志） | 13.044 | 1.36% |
| 自动冻结总计 | 957.054 | 100% |

打分排序 27.473 毫秒，写结果和更新状态 759.680 毫秒，取种到公布 3.062 秒。完整种子运行 407 秒，其他进程平均占用 194.6% CPU。开始时虚拟机比宿主机慢 66.580 毫秒，DONE 记录 `clockExceeded=true`。原始证据在 `bench/results/local-draw-margin-1130/draw/seed-1/`。

第 14 章可以引用这一场演示命中原轮次。正式用时仍须在空闲、时钟合格的窗口以三个种子各十万条验证。针对名单写入，值得用相同数据、种子和 JVM 单独对照 MyBatis 与 JdbcTemplate.batchUpdate。88.34% 这一段也包含排序和哈希，现有计时无法量出纯 SQL 耗时及更换批写的收益。

持锁 `make test` 共 289 项，失败、错误、跳过均为 0，用时 3 分 18 秒。首次 MySQL 临时表核对 7 场发售的候选集合，离线抽签判定 6 项、复算 3 项、脚手架 21 项通过。另用 10 个用户验证登记参数留档，10 个请求均返回 200，库中 10 行，`local-reg-jvm-1130/modes/registration-jvm/build.txt` 含实际的 2 GB 堆与 4 个可见 CPU 参数。

R1 复核增加了第 8 场，和第 1 场的发售状态、截止及冻结时刻相同，外壳分别为 `another-skin` 和 `trendy-toy`。当前压测 JVM 使用后者，预检应只返回 1、6、7。

## 提交

抽签实现为 `6be3abd`，第四版公布状态断言为 `257b94a`。`5e29d2d` 将 main 的 `3d867a0` 合入本分支并解决四份文档的冲突。

审查修订的合并提交为 `7d1973a`，调度入口与删表顺序为 `45a5fc9`，冻结余量和时钟为 `4919bc2`，复算提示及迟到用例为 `5cbed80`。

压测入口、计时和窗口登记为 `e0c745e`，首次检查时间的 Python 兼容修订为 `6953f07`。正式用时的原轮次前提和同进程干扰检查为 `2ee6569`，与 #40 的分层变更合并为 `3a942da`。
