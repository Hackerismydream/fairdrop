# draw-api 改了什么

## 表和接口

迁移 `0012-draw-api.sql` 新建 `fd_draw_cancellation`，主键 `drop_id`，保存 `record_json` 原文和毫秒级 `created_at`。公示日志沿用同一张表及每个外壳的哈希链。轮号 1 绑定名单承诺，0 绑定发布时的公告锚定对象，−1 绑定承诺后的取消记录。公告写入与公示 `announcement` 节由 ai-rule 接入。

| 入口 | 可观察的变化 |
|---|---|
| `GET /api/drops/{id}/draw/me` | 登录后取本人的 `drawStatus` 和 `entry`。入围或剔除后有 `entryRef`。剔除原因从冻结起公开给本人，中签、名次和候补位置只在公布后出现。草稿、已取消、外壳不符返回 404。 |
| `GET /api/users/me/registrations` | 可选 `entryRef`、`drawResult` 与本人结果用相同的 JSON 形状。已取消的仍在列表。外壳无发售 1 条 SQL，空页 2 条，有数据 4 条，均不查总数。 |
| `GET /api/draws/log` | 可选正整数 `dropId` 与原有游标 `after` 可同时使用。返回当前外壳该场的 NDJSON，按 seq 升序，空时 200 空正文。 |
| `POST /api/admin/drops/{id}/cancel` | 可选 `{"reason":"门店停业"}`。承诺后原因必填，缺少返回 400 `CANCEL_REASON_REQUIRED`。实际轮次出数时间减去余量是截止，达到时返回 409 `DRAW_CANCEL_CLOSED`。 |
| 公示和管理端状态、CSV | 承诺后取消有 `status=CANCELLED`、`commitment`、`cancellation.record`，保留两份名单。`results.csv` 返回 409；承诺前取消与没有取消记录的旧数据继续返回 404 公示。 |

## 行为和公共基础

- 新发布的发售在 dev 默认选择 drand quicknet。test、bench 和 `make run-e2e` 选择 fixed。取数按发布快照里的源、链哈希、genesis 和 period 匹配，bench 提前截止同样保留原链。
- 四个中继依次尝试，检查轮次、十六进制格式及签名字节的 SHA-256。读不到时抽签保持 COMMITTED，按轮次和整条链退避。网络恢复后继续取实际承诺的轮次。固定种子或 fixed 链参数变化时，旧发售须恢复相应链参数才能推进。
- `DrawRunner` 在租约内以普通 SELECT 读快照，在事务外取数。拿到值后先锁发售，再按抽签状态、认领者、有效租约条件更新为 SEEDED。取消事务的顺序是发售、抽签、日志头；拿齐锁后才读时钟。顺序 100 之后的钩子须立即返回，不能等锁或做耗时操作。
- `DrawJson.canonical/time` 与 `CommitLog.appendAnchor` 是 ai-rule 的发布入口。锚定与取消追加要求调用方已有事务。`verify_draw.py` 支持已公布结果、结果公布前的公告和承诺后取消三种模式。`--check-drand` 向中继核对公开随机数与签名，`--log-archive` 与之前存的链前缀比对。

## 用到的模式

| 模式 | 类和用途 |
|---|---|
| 策略 | `FixedBeacon` 和 `DrandBeacon` 实现 `BeaconSource`，同一抽签流程支持确定性测试与真实公开信标。 |
| 适配器 | `DrandBeacon` 将中继 HTTP、JSON、失败和超时转换为 `Value` 或暂不可用。 |
| 按键选择 | `ConfiguredBeacons.current` 只选新发布的链，`forChain` 按旧快照的完整链身份选实现。 |
| 扩展点 | registration 定义 `MyRegistrationDrawLookup`，draw 的 `MyDrawQuery` 批量实现，`MyDrawRules` 为两个接口计算相同的状态和位次。注册模块只依赖自己的接口。 |
| 扩展点 | drop 定义 `CancelHook`，`DrawCancelHook` 在取消事务检查截止、追加记录；任何后续钩子拒绝都回滚。 |

## 给课程

第 7 章的管理端取消从单条 UPDATE 变成带有序钩子的事务。第 12 章展示的「我的登记」非空页增加一条批量抽签查询。第 14 章核对本人匿名编号、快照名额和候补位次，并区分固定信标的可预测性、drand 中继数据的自洽检查与 BLS 验签。付款模块负责递补结束后的 LOST。

面试问平台能否挑结果时，可以展示取消的截止和证据。应用按时钟在实际轮次出数前关闭取消入口，取消后承诺、两份名单和公开原因仍可复算。脚本能算出记录上的取消时间比出数早多少秒。这个时间由平台填写；如果事后补写，前缀检查允许链尾追加，要证明补写须对照可信的存档时间以及当时尚无取消行的日志。

## 与说明核对

- main 的发售锁为 `DrawRoster.lock → DropStateService.lockForUpdate → DropMapper.lockById`。drop 自己的取消使用同一个 Mapper；发售可见性仍用 `DropQueryService`。draw 延续平铺包，沿用 `DrawLayeringArchitectureTest`。
- 第 8.4、9.3 节的单场及批量读复用一个 MyBatis 查询。单场也在一条 SQL 取快照，`SqlRecorder` 可以直接数到列表第 4 条。`/draw/me` 不触发旧发售的快照补写。
- 第 10.2 节的已取消发售立即冻结应返回 `DRAW_NOT_OPEN`；旧实现先判断是否冻结，在新的取消公示可读后会误报成功。按说明收紧了这个分支，保留已抽完发售的重复调用行为。
- 第 15.3 节的命令按链源追加 `--check-drand`，但公告期和已取消公示可能没有随机数。显式要求核对缺失的随机数时退出 1，draw-web 可在 PUBLISHED、CANCELLED 或有公告对象时展示复算命令，仅在可复算且有 drand 随机数与签名时追加联网核对。无公告的 SEEDED、DRAWN 仍须等待公布。
- 第 16.4 节要求公告标题不含换行，以唯一确定标题与正文的分界。离线脚本同样检查该约束，原文及哈希算法与说明一致。

## 测试与提交

开工基线为后端 286 项、前端 60 项。复算脚本在 `67b492d`，按快照取信标在 `6ba7917`，日志和取消在 `0cc80a0`，本人结果和登记列表在 `21411ac`。`905ae33` 补充空状态和公告标题断言。`41dd3bb` 保留数据库快照损坏的异常，补全取消钩子的事务约定。

本模块比开工基线新增 38 项后端测试。合入 #38 后，审查修复后的后端全量 327 项通过，失败、错误、跳过均为 0，用时 3 分 33 秒。前端 12 个文件 60 项通过，lint 和类型检查通过。使用 `make run-e2e` 的完整浏览器走查通过，用时 4 分钟，包含慢消费者和 Redis 重启。Python 标准库复算 13 项通过。4 个历史版本各执行两遍迁移，表结构与全新建库一致。

真实 quicknet 冒烟，不上简历。发售 26 从 PENDING 推进到 PUBLISHED，一份真实登记和公示日志复算一致，公开中继确认第 34415631 轮的随机数和签名。

审查回归还覆盖两个时序。某一已到期轮次持续缺失时，退避结束后先尝试下一轮，其他轮次可独立公布。读取「我的登记」途中公布时，同一响应只反映一次数据库快照，下一次查询能同时看到 DRAWN 和名次。公告锚定从已固定的配置快照获取外壳原文，逐字匹配调用方的值。大小写变体和其他外壳均在取得日志头之前被拒绝，随后按规范壳名导出的整条链可复算。未公布且缺失公告或公告为 null 的文件复算退出 1。
