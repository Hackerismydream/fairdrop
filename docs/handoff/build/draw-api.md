# 模块 draw-api：drand 接入、用户查自己的结果、「我的登记」加抽签字段

| 模块 id | 依赖（合并前必须在 main 上） | 迁移文件 | 分支 |
|---|---|---|---|
| draw-api | draw-core（PR #11）、draw-layering（计划 D14） | `0012-draw-api.sql`（只建一张表，第 23 节） | `feat/draw-api` |

- 撑简历第四版第 2 条（可复算抽签）：把信标从本地固定值换成 drand 的公开随机数，用户能查到自己的编号和结果，复算脚本能去 drand 核对随机数。
- 另外定公示日志的「公告锚定行」（第 16 节，主人 11-30 对 R-1 的决定）：本模块做日志和复算脚本这一半，ai-rule 引用这一节做写入那一半。
- 另外做承诺以后的取消规则（第 23 节，PR #11 审查 S1，协调人 11-30 定）：这一轮随机数产生以前可以取消，产生以后不能；承诺过的发售取消以后，公示文件和两份名单照样能查，取消原因追加进公示日志。drop 那一半（扩展点 `CancelHook`、取消改成事务、可选的原因）也由本模块加（23.2）：draw-layering 已经派出，不往它里面加（协调人 11-30 定）。
- **开工条件：draw-core 和 draw-layering 都合进 main。** draw-layering 只调跨模块的部分、不改行为，draw 不分层（`_architecture.md` 第七节、`build/draw-layering.md`）。下文的类名按它合并后的样子写；实际不一样的以 main 为准，在 PR 描述里列出对应关系。
- 流程照 `docs/handoff/build/_process.md`：推分支、开 PR、贴本地测试输出，不自己合。
- 分层和模块之间怎么调用照 `docs/handoff/build/_architecture.md`。本模块的包结构和对外接口见第 4 节，用到的模式见第 5 节。
- 只做后端和脚本。前端（draw-web）由 Claude 照第 6–10 节另做，所以这几节的路径、字段名、取值、错误码、空状态要和实现完全一致。实现时觉得要改，先写进 PR 的「说明里的缺口」，不要自己改了不说。`npm run e2e` 照样要跑过。
- 课程：对应第 14 章（接口部分）。课程归另一个会话，不改 `course/`；写 `docs/handoff/changes/draw-api.md` 给写课程的人看。
- 旧说明 `build/draw-web.md` 的后端部分以这份为准；它的「前端」一节归 draw-web。

## 先读

- `docs/handoff/2026-11-30-plan-v4.md`（D4、D9、D14），`docs/handoff/build/_process.md`，`docs/handoff/build/_architecture.md`（第二、三、四、七节）。
- draw-core 合并后的 `docs/api.md`「抽签公示与管理」、`docs/design.md` 抽签一节、`docs/handoff/changes/draw-core.md`（特别是「说明里的缺口」）。
- 代码：
  - draw 包：`BeaconSource`、`FixedBeacon`、`DrawRunner`、`DrawConfiguration`（draw-layering 加的 `preview`）、`DrawPublication`、`DrawRoster`、`CommitLog`、`PublicDrawController`、`DrawProperties`；
  - `registration/MyRegistrationListService` 和 `MyRegistrationListIntegrationTest`（SQL 条数的断言）；
  - `drop/DropQueryService.requireVisible`；`auth/PublicApi`（加在类上，整个类免登录）；
  - `drop/AdminDropService.cancel`、`AdminDropController`：取消现在是一条 UPDATE，本模块改成带扩展点的事务（23.2）；
  - `tools/draw-verify/verify_draw.py`、`test_verify.py`。
- 前端现状（知道前端已经有什么）：`web/src/api/types.ts`、`web/src/lib/serverClock.ts`。

## 1. 要解决的问题

draw-core 做完以后还差四件事：

1. 信标只有 `FixedBeacon`，种子是本地算出来的，外人没法核对。DRAW-3「用截止之后才产生的公开随机数作种子」只做了一半。
2. 用户看不到自己的结果（DRAW-6）。公开的 `results.csv` 里是 entry_ref，用户不知道哪个是自己。
3. 「我的登记」列表没有抽签状态。
4. 复算脚本只核对名单和名次，没法核对随机数本身是不是 drand 那一轮的。

接 drand 还会碰到两个 draw-core 里的问题：

5. `DrawRunner` 在事务里、锁着发售行和抽签行的时候调 `beacon.read`。FixedBeacon 是本地计算，没事；drand 是外网 HTTP，慢了或超时，锁就一直占着，取消和冻结都要等。`_architecture.md` 第四节不许在事务里调外部 HTTP。
6. 现在只有一个 `BeaconSource` bean，而 `FixedBeacon.read` 只认自己的链。dev 默认换成 drand 以后，之前按 fixed 链发布的发售就永远取不到随机数。

另外，前端的公示页要显示「这场发售在公示日志里的那几行」，现在的日志接口只能从头翻页找。

还有一件定格式的事：主人 11-30 定了 R-1，公告正文、校验结论、放行记录要在发布时锚进公示日志，事后改了能查出来。公示日志和复算脚本归 draw，行的格式在这里定（第 16 节）。

最后一件是 PR #11 审查的 S1：名单承诺以后、结果公布以前，管理员都能取消发售。这一轮随机数一产生就是公开的，平台又知道每个编号是谁，可以先算出谁中签，不满意就取消；取消以后公示页和两份名单都回 404，承诺从公示页上消失。协调人定了规则，见第 23 节。

## 2. 改了什么

| 项 | 内容 | 节 |
|---|---|---|
| `GET /api/drops/{id}/draw/me` | 新接口：本人的编号、所在款式、中签或候补第几位、是否被剔除 | 8 |
| 「我的登记」 | 每项加 `entryRef`、`drawResult`；registration 定义扩展点、draw 实现，SQL 从 3 条变成 4 条 | 9 |
| 公示日志 | `GET /api/draws/log` 加可选参数 `dropId` | 10.3 |
| DrandBeacon | 接 drand quicknet：几个中继依次试，自洽校验，失败退避 | 11 |
| 按快照选信标 | 新发布的发售用哪条链由配置定；取随机数按快照里的链找实现 | 12 |
| 取随机数挪出事务 | `DrawRunner` 的 COMMITTED 这一步改成先取数、再开短事务写 | 13 |
| 配置 | dev 默认 drand；test、bench 用 fixed；e2e 用新的 `make run-e2e` | 14 |
| 复算脚本 | `verify_draw.py --check-drand` 去 drand 核对这一轮 | 15 |
| 公告锚定行 | 公示日志加 `round_no = 0` 的一种行；`CommitLog.appendAnchor` 给 ai-rule 调；复算脚本核对公告正文、校验结论、放行记录 | 16 |
| 承诺以后的取消 | 这一轮随机数产生前 `cancel-guard` 截止；承诺后取消的，公示文件和两份名单照样能查，`status` 是 `CANCELLED`；取消记录进公示日志（`round_no = −1`）；复算脚本加「已取消」模式 | 23 |

## 3. 不做

- 服务端验 BLS 签名。Java 要引 pairing 库；复算脚本只用 Python 标准库，也不验。现在怎么核对见 11.4、15.2。
- 发布以后换信标、换轮次；drand 长时间取不到时人工换种子。取不到就一直等，管理端显示等待提示（7.5）。
- 申诉、结果通知推送。
- 前端页面（draw-web 做）。
- 改已有的表。只新建一张 `fd_draw_cancellation`（23.4），迁移是 `0012-draw-api.sql`。

## 4. 包结构和对外接口

draw 不分四层（计划 D14、`_architecture.md` 第七节），照第三节「还没分层的现有模块」对待。本模块的类都放在平铺的 `com.fairdrop.draw` 包里，import 写 `com.fairdrop.draw.X`。D13 搬包时和 draw 一起分层。

| 类 | 新或改 | 做什么 |
|---|---|---|
| `MyDrawController` | 新 | `GET /api/drops/{id}/draw/me`。要登录，所以不能放进 `PublicDrawController`（那个类加了 `@PublicApi`，整个类免登录） |
| `MyDrawQuery` | 新 | 查一个人在一场或几场发售里的抽签情况；实现 registration 的扩展点 `MyRegistrationDrawLookup`（第 9 节） |
| `MyDrawRules` | 新 | 本人结果的规则：由抽签状态和入围、剔除、结果三行算出 `entry` 和 `drawResult`，含候补位次的公式。纯函数，测试不起 Spring |
| `Beacons`、`ConfiguredBeacons` | 新 | 按快照里的链选信标（第 12 节） |
| `DrandBeacon`、`DrandProperties` | 新 | 第 11 节；配置前缀 `fairdrop.draw.drand` |
| `DrawProperties` | 改 | 加 `beacon`（第 14 节）、`cancelGuard`（23.1）；构造它的测试跟着加参数 |
| `DrawRunner` | 改 | 取随机数挪到事务外（第 13 节） |
| `DrawConfiguration` | 改 | `preview(PublishingDrop)` 取链改用 `beacons.current()`（第 12 节） |
| `PublicDrawController` | 改 | 日志接口加 `dropId` 参数（10.3） |
| `CommitLog` | 改 | 按 `dropId` 查（10.3）；加 `appendAnchor`（第 16 节）、`appendCancellation`（23.4） |
| `DrawJson` | 新 | 规范 JSON 和时间格式的两个静态方法，`DropConfigSnapshot` 和 ai-rule 共用（16.5） |
| `drop.CancelHook`、`drop.CancellingDrop` | 新 | drop 的扩展点，在取消事务里调（23.2） |
| `drop.AdminDropService`、`drop.AdminDropController` | 改 | 取消改成带扩展点的事务，收可选的原因（23.2） |
| `DrawCancelHook` | 新 | 实现 drop 的 `CancelHook`（23.2）：承诺以后的取消规则、写取消记录和日志行（23.3、23.4） |
| `DrawPublication` | 改 | 承诺以后取消的发售，公示文件和两份名单照样返回（23.5） |

registration 是还没分层的现有模块，照 `_architecture.md` 第三节的过渡规则改：

- 在 `com.fairdrop.registration` 包里加扩展点接口 `MyRegistrationDrawLookup` 和它返回的 record（9.2）。
- `MyRegistrationListService` 在第 3 条 SQL 之后调它一次；`Item` 加两个可空字段。
- registration 不 import draw。

drop 也照第三节的过渡规则改（23.2）：在 `com.fairdrop.drop` 包里加扩展点 `CancelHook` 和它的参数 `CancellingDrop`，`AdminDropService.cancel` 改成带扩展点的事务；drop 不 import draw。

**对外接口：**

- 给别的模块用：
  - `MyDrawQuery.find(userId, dropId)`，返回第 8.2 节的 `MyDraw`。ai-cs 的「查本人中签结果」工具以后直接用它，不另写查询；
  - `CommitLog.appendAnchor`、`DrawJson`，ai-rule 在发布事务里用（第 16 节）。
- 用别的模块：drop 的 `DropQueryService.requireVisible`（已有）、`requireInActiveSkin`（draw-layering 加的）、扩展点 `CancelHook`（draw 实现它）；registration 的扩展点 `MyRegistrationDrawLookup`（draw 实现它）。

**依赖方向：** draw → registration、drop、skin。registration、drop、skin 都不 import draw，draw-layering 加的架构测试会查。

## 5. 用到的模式

| 模式 | 用在哪 | 为什么 | 不用会怎样 |
|---|---|---|---|
| 策略 | `BeaconSource` 的两个实现 `FixedBeacon`、`DrandBeacon` | 测试和压测要可预测、不联网；dev 和演示要真的公开随机数。抽签流程对两者一样 | `DrawRunner` 里按来源写分支，测试要想办法绕开网络 |
| 适配器 | `DrandBeacon` | 把 drand 的 HTTP 接口和 JSON（`round`、`randomness`、`signature`，十六进制）转成 `BeaconSource.Value`。中继地址、超时、校验都在这一个类里 | drand 的字段名、状态码散进抽签流程 |
| 按键选实现 | `ConfiguredBeacons.forChain` | 链在发布时写进了快照和配置哈希；取数按快照里的链找实现，配置只决定以后发布的发售用哪条链 | 改一次配置，已经发布的发售就取不到随机数（第 1 节第 6 条） |
| 扩展点（依赖倒置） | registration 定义 `MyRegistrationDrawLookup`，draw 的 `MyDrawQuery` 实现 | 列表要抽签字段；但 draw 已经依赖 registration（读名单），registration 再调 draw 就成环 | 要么 registration import draw 成环，要么 registration 直接查 draw 的表，违反表归属 |
| 扩展点（依赖倒置） | drop 定义 `CancelHook`（本模块加在 drop 包里，23.2），draw 的 `DrawCancelHook` 实现，`AdminDropService.cancel` 在取消事务里调 | 取消归 drop（协调人定），但「名单承诺以后、随机数产生以前」要看 draw 的表；draw 已经依赖 drop。drop 在接口上写明「这里可以拒绝取消」，读 `cancel` 的人看得出会被谁拦 | 要么 drop import draw 成环，要么 drop 直接查 `fd_draw`，违反表归属 |

考虑过、没用的：

- **重试库**（Spring Retry、Resilience4j）：`DrawSchedule` 每秒一轮本来就是重试循环，只差一个退避，在 `DrandBeacon` 里十几行就够。用库的话，退避藏在注解里，课程里不好讲。
- **责任链**（几个中继依次试）：一个循环就够，中继之间没有不同的处理。
- **领域事件**（把结果推给「我的登记」）：列表是查询，要同步拿到返回值，事件不返回结果。
- **装饰器**（给 `DrandBeacon` 加缓存）：一轮取到一次就写库转成 SEEDED，没有重复读。

## 6. 通用约定（前端照这个处理所有抽签接口）

- **登录**：`Authorization: Bearer <token>`，现有的 `api` 客户端已经会带。没登录调要登录的接口回 401 `UNAUTHENTICATED`；非管理员调 `/api/admin/**` 回 403 `FORBIDDEN`。
- **错误**：Problem Details，带 `code` 字段（`GlobalExceptionHandler` 现有的格式）。前端只按 `code` 判断，`detail` 只用来显示。
- **空值**：后端开了 `non_null`。下文写「没有」的字段，是 JSON 里不出现这个键，不是 `null`；TypeScript 里写成可选。布尔值总会出现。
- **两种时间格式**：
  - 抽签公示的那份 JSON（`GET /api/drops/{id}/draw` 和管理端同一份）里的时间带时区、到毫秒，比如 `2026-12-01T20:00:00.000+08:00`；`configSnapshot` 里的时间也是这样；
  - 其他接口（`/api/drops`、「我的登记」）的时间不带时区，按业务时区 Asia/Shanghai 理解（现状）；
  - 本模块新加的字段里没有时间。
- **不是 JSON 的响应**：`/api/draws/log` 是 NDJSON，三个 CSV 是纯文本。前端的 `api` 客户端要按文本取，不能当 JSON 解析。
- **倒计时**用 `web/src/lib/serverClock.ts` 的服务端时钟（用 `GET /api/drops` 的 `serverTime` 校准），不用本机时钟。
- **发售可见性**：草稿、已取消、不是当前外壳的发售，公示接口、管理端状态接口（`GET /api/admin/drops/{id}/draw`）、`/draw/me` 回 404 `DROP_NOT_FOUND`。管理端其他抽签接口对草稿、已取消各回什么，按 10.2 的表，不一样。「我的登记」里已取消的发售照样列出（现状）。例外：名单承诺以后才取消的发售，公示接口和管理端状态接口照样返回，`status` 是 `CANCELLED`（第 23 节）；`/draw/me` 仍回 404。
- **抽签状态** `DrawStatus`：`PENDING`（还没冻结，库里没有这一轮的 `fd_draw` 行）→ `FROZEN` → `COMMITTED` → `SEEDED` → `DRAWN` → `PUBLISHED`；另有接口算出来的 `CANCELLED`（23.5）。
  - FROZEN 和承诺在同一个事务里提交，正常看不到；前端按 COMMITTED 处理。
  - 发售在承诺以前取消的，接口回 404。承诺以后、这一轮随机数产生以前取消的，`fd_draw.status` 停在 `COMMITTED`，公示接口回 `CANCELLED`。随机数产生以后不能取消（第 23 节）。
  - 抽签 `PUBLISHED` 和发售 `DRAWN` 在同一个事务里提交：列表里 `dropStatus=DRAWN` 就是结果已公布。

## 7. 前端各处要的数据从哪来

这一节按旧说明「前端」一节的页面，逐项写数据来源。路径和字段的细节见第 8–10 节。

### 7.1 发售详情页的「抽签公示」区（不登录也能看）

| 显示什么 | 从哪来 |
|---|---|
| 用哪一轮随机数 | 承诺前：`configSnapshot.beacon.round`；承诺后：`commitment.beaconRound`（迟到顺延时和 `originalRound` 不同） |
| 这一轮的产生时间 | `(genesis + (round − 1) × period) × 1000`，Unix 毫秒；`genesis`（秒）、`period`（秒）在 `configSnapshot.beacon.chain` |
| 随机数来源 | `configSnapshot.beacon.chain.source`：`drand` 或 `fixed`。fixed 要注明「本地固定信标，只用于测试和演示」 |
| 名单冻结倒计时，文案写「按时冻结的截止时间，到时还没准备好会顺延轮次」 | `freezeAt`。自动冻结从它前一个余量开始（draw-core 的 `freeze-margin`，PR #11 审查 M2），余量不在公示文件里。超过截止才承诺时，公示文件用 `lateCommit` 标记迟到 |
| 承诺状态 | `status`；COMMITTED 起有 `commitment`（`frozenAt`、`committedAt`、`entryCount`、`excludedCount`、`listHash`、`exclusionHash`） |
| 是否迟到 | `commitment.lateCommit`；迟到时显示「原定第 originalRound 轮，顺延到第 beaconRound 轮」 |
| 随机数 | `randomness`（SEEDED 起） |
| 四个文件 | `draw.json`：`GET /api/drops/{id}/draw` 原样另存；`entries.csv`、`exclusions.csv`：COMMITTED 起；`results.csv`：PUBLISHED。状态不够时不显示链接，不要等点了再报 409 |
| 各款中签人数 | `winnersByBucket`（PUBLISHED），键是 `sku:<id>`，款式名从 `configSnapshot.skus` 里按 id 找 |
| 复算命令 | 固定文本，见 15.3 |
| 已取消（承诺以后取消的） | `status` 是 `CANCELLED`：原因、取消时间从 `cancellation.record` 解析，显示「取消记录上的时间比第 N 轮随机数产生时间早 X 秒」和原因；承诺、`entries.csv`、`exclusions.csv` 照常显示，没有随机数和结果（第 23 节） |

### 7.2 公示页 `/drops/:id/draw`

- 7.1 的全部内容；
- 承诺时间线：`commitment.frozenAt`、`commitment.committedAt`、`seededAt`、`drawnAt`、`publishedAt`；
- 公示日志里这一场的行：`GET /api/draws/log?dropId={id}`（10.3），最多三行：公告锚定行（`roundNo` 0，ai-rule 合了以后才有）、承诺行（`roundNo` 1）和取消行（`roundNo` −1，承诺以后取消的才有，23.4）。并说明「完整日志从 `after=0` 开始翻页存档」；
- 公告（ai-rule 合了以后才有）：`announcement` 一节的标题、正文。校验结论、配置哈希从 `anchor` 原文解析；有人工放行时，放行原因和放行项从 `overrideRecord` 原文解析（16.4）。页面上显示的只来自这几个原文，不用别的字段。

### 7.3 「我的结果」（发售详情页，登录后）

`GET /api/drops/{id}/draw/me`，见第 8 节。

### 7.4 「我的登记」

列表每项的 `entryRef`、`drawResult`，见第 9 节。

### 7.5 管理端开抽控制台 `/admin/drops/:id/draw`

| 显示或操作 | 接口 |
|---|---|
| 开抽前检查结论 | `GET /api/admin/drops/{id}/draw-readiness`（已有；`ready`、`reasons`） |
| 名单冻结倒计时，文案「按时冻结的截止时间，到时还没准备好会顺延轮次」（同 7.1） | `GET /api/admin/drops/{id}/draw` 的 `freezeAt`，加服务端时钟 |
| 剔除名单增删 | `GET`、`POST`、`DELETE /api/admin/drops/{id}/draw/exclusions`（10.2） |
| 立即冻结 | `POST /api/admin/drops/{id}/draw`（10.2） |
| 状态时间线 | 同 7.2 |
| 等待随机数 | `waitingForRandomness=true` 时显示「等第 N 轮随机数，预计 HH:mm:ss 产生」（N 是 `commitment.beaconRound`，时间按 7.1 的公式）。服务端时间过了产生时间 30 秒还是 COMMITTED，加一句「还没取到，检查服务到 drand 的网络；dev 断网时会一直停在这里」 |

剔除要填用户 id。管理端从哪里查到用户 id 不在本模块范围。

### 7.6 什么时候拉

- 公示区、公示页、管理端：
  - `status` 是 FROZEN、COMMITTED、SEEDED、DRAWN 时，每 3 秒拉一次 `GET /draw`；
  - PENDING 时每 30 秒拉一次。不要算好时间等到 `freezeAt` 才拉：自动冻结从 `freezeAt` 前一个余量开始，余量不在公示文件里；
  - PUBLISHED、CANCELLED 不再拉；
  - 404 停止，显示「发售不存在或已取消」。
- 「我的结果」：不单独轮询。页面上 `GET /draw` 的状态变了（尤其变成 PUBLISHED）时，再拉一次 `/draw/me`。

## 8. `GET /api/drops/{id}/draw/me`

### 8.1 请求

- 路径参数 `id`：发售 id。
- 要登录，USER、ADMIN 都行，查的是 token 里这个人自己。没有查询参数和请求体。

### 8.2 响应 200

```ts
/** CANCELLED 只出现在公示文件里（承诺以后取消的发售，23.5）；/draw/me 对已取消的发售回 404，MyDraw.drawStatus 不会是它 */
type DrawStatus = 'PENDING' | 'FROZEN' | 'COMMITTED' | 'SEEDED' | 'DRAWN' | 'PUBLISHED' | 'CANCELLED';
type MyEntry = 'NOT_FROZEN' | 'NOT_ENTERED' | 'ENTERED' | 'EXCLUDED';
/** SCALPER_LEAD 由 ai-moderation 加（build/ai-moderation.md 16.3），只能经黄牛线索复核写入 */
type ExclusionReason = 'MULTI_ACCOUNT' | 'RATE_ABUSE' | 'MANUAL' | 'SCALPER_LEAD';

/** 本人在一场抽签里的结果。/draw/me 和「我的登记」用同一个形状。 */
interface DrawResult {
  /** LOST 本模块不返回，留给 payment（见 8.3 最后一条） */
  outcome: 'WON' | 'WAITLIST' | 'EXCLUDED' | 'LOST';
  /** WON、WAITLIST、LOST 才有：款式内的名次，从 1 开始，等于 results.csv 的 bucket_rank */
  bucketRank?: number;
  /** WAITLIST 才有：候补第几位，从 1 开始 = bucketRank − quota */
  waitlistPosition?: number;
  /** EXCLUDED 才有 */
  reasonCode?: ExclusionReason;
}

interface MyDraw {
  dropId: number;
  /** 和 GET /api/drops/{id}/draw 的 status 一样 */
  drawStatus: DrawStatus;
  entry: MyEntry;
  /** ENTERED、EXCLUDED 才有：16 个小写十六进制字符，和公示文件里的 entry_ref 一样 */
  entryRef?: string;
  /** ENTERED 才有：所在款式（桶 sku:<id>）、款式名、名额（取发布时固定的配置快照） */
  skuId?: number;
  skuName?: string;
  quota?: number;
  /** 什么时候有见 8.3 */
  drawResult?: DrawResult;
}
```

### 8.3 状态表

| drawStatus | 本人在哪 | entry | entryRef | skuId、skuName、quota | drawResult |
|---|---|---|---|---|---|
| PENDING | — | `NOT_FROZEN` | 没有 | 没有 | 没有 |
| FROZEN 到 DRAWN | 入围名单 | `ENTERED` | 有 | 有 | 没有 |
| FROZEN 到 DRAWN | 剔除名单 | `EXCLUDED` | 有 | 没有 | `{outcome: EXCLUDED, reasonCode}` |
| FROZEN 到 DRAWN | 都不在 | `NOT_ENTERED` | 没有 | 没有 | 没有 |
| PUBLISHED | 入围，中签 | `ENTERED` | 有 | 有 | `{outcome: WON, bucketRank}` |
| PUBLISHED | 入围，没中 | `ENTERED` | 有 | 有 | `{outcome: WAITLIST, bucketRank, waitlistPosition}` |
| PUBLISHED | 剔除名单 | `EXCLUDED` | 有 | 没有 | `{outcome: EXCLUDED, reasonCode}` |
| PUBLISHED | 都不在 | `NOT_ENTERED` | 没有 | 没有 | 没有 |

规则：

- **PENDING 时不看剔除表。** 冻结前管理员还能删剔除，不算定论；`fd_draw_exclusion.entry_ref` 也是冻结时才写。
- **DRAWN 时不给名次和结果。** 这时 `fd_draw_result` 已经有行，但还没公布。要单独测。
- **中没中以 `fd_draw_result.won` 为准**，不用 `bucketRank ≤ quota` 自己判。两者不一致是 bug，测试里断言一致。
- `waitlistPosition = bucketRank − quota`。`quota` 取发布时固定的配置快照（`configSnapshot.skus[].quota`），不取 `fd_drop_sku` 的现值。
- `skuId` 从 `fd_draw_entry.bucket_key`（`sku:<id>`）解析，`skuName`、`quota` 从快照里取。v1 的桶都是 `sku:<id>`（REG-6 不做，抽签只按款式分桶）。以后别的外壳分桶方式不同时，这几个字段再改，现在不预留。
- 管理员填的剔除备注（`note`）不返回给用户。
- `LOST` 本模块不返回。draw-core 把所有没中签的人都排进了候补，从抽签的表里分不出「彻底没中」。递补截止或候补用完以后还没轮到的人算 LOST（计划 D9），由 payment 加。前端现在就把文案做上。
- 没参加不是错误：回 200，`entry=NOT_ENTERED`。和 `GET /api/drops/{id}/registrations/me` 回 `NOT_REGISTERED` 的做法一样。

### 8.4 怎么查

不算登录和 `requireVisible`，最多两条 SQL：

```sql
SELECT x.status,
       e.entry_ref, e.bucket_key,
       r.bucket_rank, r.won,
       ex.entry_ref AS excluded_ref, ex.reason_code
FROM fd_draw x
LEFT JOIN fd_draw_entry e
       ON e.drop_id = x.drop_id AND e.round_no = x.round_no AND e.user_id = :userId
LEFT JOIN fd_draw_result r
       ON r.drop_id = x.drop_id AND r.round_no = x.round_no AND r.user_id = :userId
      AND x.status = 'PUBLISHED'
LEFT JOIN fd_draw_exclusion ex
       ON ex.drop_id = x.drop_id AND ex.user_id = :userId AND ex.entry_ref IS NOT NULL
WHERE x.drop_id = :dropId AND x.round_no = 1
```

- 没有行：PENDING。
- 入围时，再读 draw 存在 `fd_drop.config_snapshot` 的快照，取款式名和名额（用 `DrawConfiguration` 已有的读法）。
- 「公布了才给结果」判两道：SQL 的 JOIN 条件里一道，`MyDrawRules` 里再一道（`drawStatus` 不是 PUBLISHED 就不给 WON、WAITLIST）。
- 不调 `DrawPublication.document`：它在老发售第一次被访问时会补写配置，`/draw/me` 只读。

### 8.5 错误

| 状态 | code | 什么时候 |
|---|---|---|
| 401 | `UNAUTHENTICATED` | 没登录、token 过期 |
| 404 | `DROP_NOT_FOUND` | 发售不存在、草稿、已取消（承诺以后取消的也是，23.5）、不是当前外壳 |
| 400 | Spring 默认的参数错误，没有 `code` | `id` 不是数字（`GlobalExceptionHandler` 只改写了请求体读不出来那一种） |

### 8.6 例子

还没冻结：

```json
{"dropId": 7, "drawStatus": "PENDING", "entry": "NOT_FROZEN"}
```

冻结了，等公布：

```json
{"dropId": 7, "drawStatus": "COMMITTED", "entry": "ENTERED", "entryRef": "0f3a9c51d2e47b86",
 "skuId": 12, "skuName": "隐藏款", "quota": 50}
```

公布了，候补第 3 位：

```json
{"dropId": 7, "drawStatus": "PUBLISHED", "entry": "ENTERED", "entryRef": "0f3a9c51d2e47b86",
 "skuId": 12, "skuName": "隐藏款", "quota": 50,
 "drawResult": {"outcome": "WAITLIST", "bucketRank": 53, "waitlistPosition": 3}}
```

被剔除：

```json
{"dropId": 7, "drawStatus": "SEEDED", "entry": "EXCLUDED", "entryRef": "8b21e0c4a97f3d15",
 "drawResult": {"outcome": "EXCLUDED", "reasonCode": "MULTI_ACCOUNT"}}
```

冻结了，名单里没有这个人：

```json
{"dropId": 7, "drawStatus": "PUBLISHED", "entry": "NOT_ENTERED"}
```

### 8.7 前端怎么显示（建议，最后由 draw-web 定）

| 情况 | 显示 |
|---|---|
| `NOT_FROZEN` | 不显示结果卡片；登记状态照现在看 `/registrations/me` |
| `NOT_ENTERED` | 「你没有参加这场抽签」 |
| `ENTERED`，还没有 `drawResult` | 「已进入抽签名单，你的编号 {entryRef}，等待公布」 |
| `WON` | 「中签」和款式名；付款入口等 payment |
| `WAITLIST` | 「候补第 {waitlistPosition} 位」 |
| `EXCLUDED` | 「未进入抽签名单」和原因：MULTI_ACCOUNT 多账号，RATE_ABUSE 异常频繁请求，MANUAL 人工审核，SCALPER_LEAD 关联到黄牛帖、经人工复核（ai-moderation 加） |
| `LOST` | 「候补没有轮到」，下面一行小字「名额已转先到先得」（和 payment 第 23 节同一句） |

有 `entryRef` 时加一句：「在 results.csv 里找你的编号，可以自己核对」。

## 9. 「我的登记」加 `entryRef`、`drawResult`

### 9.1 字段

`GET /api/users/me/registrations` 每一项加两个可选字段，其他字段、排序、分页都不变：

```ts
interface MyRegistrationItem {
  // ……现有字段不变
  /** 冻结以后、本人在入围或剔除名单里才有 */
  entryRef?: string;
  /** 什么时候有和 8.3 的 drawResult 一样：剔除的从冻结起有；WON、WAITLIST 只在公布后有 */
  drawResult?: DrawResult;
}
```

同一场发售，列表里的 `drawResult` 和 `/draw/me` 的 `drawResult` 序列化出来要一模一样，测试里断言。这只对用户看得到的发售成立：已取消的发售在列表里照样带抽签字段，`/draw/me` 却回 404。前端按 9.1 的表，已取消的一律显示「已取消」。

前端可以这样显示：

| dropStatus | entryRef | drawResult | 显示 |
|---|---|---|---|
| CANCELLED | 任意 | 任意 | 已取消（现状）。有 `entryRef` 的是名单承诺以后取消的，加一个「查看取消原因」链到公示页（23.5） |
| PUBLISHED | 没有 | 没有 | 等待抽签 |
| PUBLISHED | 有 | 没有 | 已冻结，编号 {entryRef}，等待公布 |
| PUBLISHED 或 DRAWN | 有 | EXCLUDED | 未进入抽签名单 |
| DRAWN | 有 | WON | 中签 |
| DRAWN | 有 | WAITLIST | 候补第 {waitlistPosition} 位 |
| DRAWN | 有 | LOST | 候补没有轮到（payment 加，见 `build/payment.md` 17.1） |
| DRAWN | 没有 | 没有 | 未进入抽签名单（正常不会出现：开抽前检查保证冻结时库里的登记都进了入围或剔除名单） |

### 9.2 扩展点

registration 定义，draw 实现：

```java
package com.fairdrop.registration;

/**
 * 「我的登记」要的抽签字段。registration 定义、draw 实现：
 * draw 已经依赖 registration（读名单），registration 反过来调 draw 会成环。
 */
public interface MyRegistrationDrawLookup {

    /** 一条 SQL 查完这一页涉及的发售。没有抽签信息的发售不出现在返回里。 */
    Map<Long, RegistrationDraw> forUser(long userId, Collection<Long> dropIds);

    /** 字段和第 8.2 节的 DrawResult 一一对应，再加 entryRef。 */
    record RegistrationDraw(String entryRef, String outcome, Integer bucketRank,
                            Integer waitlistPosition, String reasonCode) {}
}
```

- 返回的 record 放在 registration（定义方），draw 用自己的类型算，实现扩展点时转换。上面的写法是示意，字段名照 8.2，类型可以改成枚举。
- `MyRegistrationListService`：第 3 条 SQL 之后，用这一页去重后的 `dropId` 调一次 `forUser`，结果填进 `Item` 的 `entryRef`、`drawResult`（registration 自己的 record，序列化成 8.2 的形状）。
- 只有一个实现。注入时允许没有实现（registration 自己的单元测试），没有就不发第 4 条。

### 9.3 第 4 条 SQL

```sql
SELECT x.drop_id, x.status, d.config_snapshot,
       e.entry_ref, e.bucket_key,
       r.bucket_rank, r.won,
       ex.entry_ref AS excluded_ref, ex.reason_code
FROM fd_draw x
JOIN fd_drop d ON d.id = x.drop_id
LEFT JOIN fd_draw_entry e
       ON e.drop_id = x.drop_id AND e.round_no = x.round_no AND e.user_id = :userId
LEFT JOIN fd_draw_result r
       ON r.drop_id = x.drop_id AND r.round_no = x.round_no AND r.user_id = :userId
      AND x.status = 'PUBLISHED'
LEFT JOIN fd_draw_exclusion ex
       ON ex.drop_id = x.drop_id AND ex.user_id = :userId AND ex.entry_ref IS NOT NULL
WHERE x.round_no = 1 AND x.drop_id IN (:dropIds)
```

- `fd_drop.config_snapshot` 是 draw-core 加的列，draw 读自己的列不算越界。快照只有几百字节，一页最多 50 场。
- 走的索引：`uk_draw_drop`、`uk_draw_entry_user`、`uk_draw_result_user`、`uk_draw_exclusion`。不逐行查。
- 和 8.4 的单场查询共用同一套规则代码，只是 SQL 一个按一场、一个按一批。
- SQL 条数：外壳下没有发售 1 条，这一页是空的 2 条（这两条断言不变）；否则 4 条（原来 3 条）。改 `MyRegistrationListIntegrationTest` 里断言 3 条的那个用例。payment 实现了 LOST 的扩展点以后，这一页有候补时多一条，5 条（`build/payment.md` 17.1），那个断言由 payment 改。

## 10. 前端要用的已有接口（draw-core 做的，这里汇总）

这一节按 PR #11 的 `257b94a` 写。draw-core 合并后，以 main 上 `docs/api.md`「抽签公示与管理」为准；两边对不上的，在 PR 里指出来，并改这份说明的对应段落或在 changes 里写明。

### 10.1 公开接口（不登录）

| 方法和路径 | 成功响应 | 错误 |
|---|---|---|
| `GET /api/drops/{id}/draw` | 200 `DrawDocument`（下面） | 404 `DROP_NOT_FOUND`（草稿、承诺以前取消的；承诺以后取消的回 200，`status` 是 `CANCELLED`，23.5） |
| `GET /api/drops/{id}/draw/entries.csv` | 200 `text/csv`，没有表头，每行 `entry_ref,bucket_key,seats`，按 entry_ref 升序 | 404；409 `DRAW_FILE_UNAVAILABLE`（还没承诺） |
| `GET /api/drops/{id}/draw/exclusions.csv` | 200，没有表头，每行 `entry_ref,reason_code` | 同上 |
| `GET /api/drops/{id}/draw/results.csv` | 200，没有表头，每行 `bucket_key,bucket_rank,entry_ref,score,won`，`won` 是 `true` 或 `false` | 404；409 `DRAW_FILE_UNAVAILABLE`（还没公布；承诺以后取消的一直是 409） |
| `GET /api/draws/log?after=0` | 200 NDJSON，每页最多 500 行；下一页传本页最后一行的 `seq`；空响应表示没有了 | 400 `INVALID_REQUEST`（`after` 小于 0） |

```ts
interface Chain {
  source: 'fixed' | 'drand';
  chainHash: string;
  /** Unix 秒 */
  genesis: number;
  /** 秒 */
  period: number;
}

/** JSON.parse(DrawDocument.configSnapshot) 的结果 */
interface DrawConfig {
  schemaVersion: number;
  dropId: number;
  skin: string;
  opensAt: string;   // 带 +08:00
  closesAt: string;
  drawAt: string;
  paymentWindowMinutes: number;
  /** v1 没有分价，v2 提供非负整数分（含免费 0）。 */
  skus: { id: number; name: string; quota: number; priceCents?: number }[];
  commitLeadMillis: number;
  beacon: { chain: Chain; round: number };
}

interface DrawCommitment {
  algorithmVersion: string;
  dropId: number;
  roundNo: number;
  configHash: string;
  listHash: string;
  exclusionHash: string;
  entryCount: number;
  excludedCount: number;
  originalRound: number;
  beaconRound: number;
  lateCommit: boolean;
  frozenAt: string;     // 带 +08:00
  committedAt: string;
}

interface DrawDocument {
  status: DrawStatus;
  /** 原文字符串，可以直接存或算 SHA-256；用的时候 JSON.parse 成 DrawConfig */
  configSnapshot: string;
  configHash: string;
  /** 按时冻结的截止时间 = 第 R 轮产生时间 − commit-lead。自动冻结从截止前一个 freeze-margin 开始，到时还没准备好会顺延轮次并记 lateCommit */
  freezeAt: string;
  /** 只有 COMMITTED 时是 true */
  waitingForRandomness: boolean;
  /** COMMITTED 起 */
  commitment?: DrawCommitment;
  /** SEEDED 起 */
  randomness?: string;
  seed?: string;
  /** SEEDED 起；FixedBeacon 没有签名，drand 有 */
  signature?: string;
  seededAt?: string;
  /** DRAWN 起 */
  drawnAt?: string;
  /** PUBLISHED */
  publishedAt?: string;
  /** PUBLISHED，比如 {"sku:1": 2, "sku:2": 0} */
  winnersByBucket?: Record<string, number>;
  /** ai-rule 合了以后、这场有已发布公告时才有，见 16.4 */
  announcement?: DrawAnnouncementSection;
  /** status 是 CANCELLED 时才有，见 23.5 */
  cancellation?: DrawCancellation;
}

/** /api/draws/log 的一行 */
interface CommitLogLine {
  seq: number;
  skin: string;
  dropId: number;
  /** 1：抽签承诺行；0：公告锚定行（第 16 节）；−1：取消行（23.4） */
  roundNo: number;
  /** 承诺行是 DrawCommitment 规范 JSON 的 SHA-256；公告锚定行是锚定对象原文的 SHA-256；取消行是取消记录原文的 SHA-256 */
  drawJsonSha256: string;
  prevHash: string;
  entryHash: string;
  createdAt: string;
}
```

### 10.2 管理端接口（ADMIN）

| 方法和路径 | 请求 | 成功响应 |
|---|---|---|
| `GET /api/admin/drops/{id}/draw` | 无 | 200 `DrawDocument`，和公开的同一份 |
| `POST /api/admin/drops/{id}/draw` | 无请求体 | 200 `DrawDocument`。通过开抽前检查才冻结；已经冻结的返回当前进度 |
| `GET /api/admin/drops/{id}/draw/exclusions` | 无 | 200 `Exclusion[]` |
| `POST /api/admin/drops/{id}/draw/exclusions` | `{"userId": 23, "reasonCode": "MANUAL", "note": "审核确认"}` | 204 |
| `DELETE /api/admin/drops/{id}/draw/exclusions?userId=23` | 查询参数 | 204；没冻结时重复删也回 204 |
| `GET /api/admin/drops/{id}/draw-readiness` | 无 | 200 `DrawReadiness`（已有，`web/src/api/types.ts` 里有类型） |

```ts
interface Exclusion {
  userId: number;
  reasonCode: ExclusionReason;
  note?: string;
  /** 做决定的管理员的用户 id */
  decidedBy: number;
}

interface ExclusionForm {
  /** 正整数 */
  userId: number;
  reasonCode: ExclusionReason;
  /** 最多 255 字；页面上提示「不要填个人信息」 */
  note?: string;
}
```

错误：

| 状态 | code | 什么时候 |
|---|---|---|
| 400 | `INVALID_REQUEST` | 参数越界、请求体字段校验失败 |
| 400 | `INVALID_REQUEST_BODY` | JSON 或字段类型错、`reasonCode` 不认识 |
| 401、403 | `UNAUTHENTICATED`、`FORBIDDEN` | 没登录、不是 ADMIN |
| 404 | `DROP_NOT_FOUND` | 发售不存在、外壳不对；`GET …/draw` 对草稿、承诺以前取消的也回 404（下表） |
| 409 | `DRAW_NOT_READY` | 立即冻结时开抽前检查没过；扩展字段 `reasons` 是中文原因数组，原样显示 |
| 409 | `DRAW_NOT_OPEN` | 两种情况：立即冻结时发售不是已发布，文案「只有已发布的发售可以开抽」；增删剔除时发售已取消或已抽签 |
| 409 | `DRAW_FROZEN` | 已经冻结，不能再增删剔除 |
| 409 | `DRAW_ALREADY_EXCLUDED` | 重复剔除同一个人 |
| 409 | `DRAW_REF_COLLISION` | 冻结时匿名编号冲突，整次冻结回滚（极少见，提示重试） |

草稿和已取消的发售，各接口实际回什么（按 `257b94a` 核对，draw-layering 不改这些行为；本模块只改第一行的「承诺以后取消」，第 23 节）：

| 接口 | 草稿 | 已取消 |
|---|---|---|
| `GET /api/admin/drops/{id}/draw` | 404 `DROP_NOT_FOUND` | 承诺以前取消的 404 `DROP_NOT_FOUND`；承诺以后取消的 200，`status` 是 `CANCELLED` |
| `POST /api/admin/drops/{id}/draw`（立即冻结） | 409 `DRAW_NOT_OPEN` | 409 `DRAW_NOT_OPEN` |
| `GET …/draw/exclusions` | 200（只查存在和外壳） | 200 |
| `POST`、`DELETE …/draw/exclusions` | 能改，回 204（只拦已取消和已抽签） | 409 `DRAW_NOT_OPEN`；冻结以后才取消的回 409 `DRAW_FROZEN`（先判断冻结） |

草稿也能增删剔除名单是现状，这里如实写，要不要改另说。管理端控制台（7.5）先调 `GET …/draw` 加载，草稿和已取消回 404，控制台打不开，所以前端碰不到对草稿增删剔除的情况。

### 10.3 本模块加的：日志按发售过滤

`GET /api/draws/log?dropId={id}`：

- 只返回这场发售的日志行，按 `seq` 升序。每场最多三行：公告锚定行（`roundNo` 0）、承诺行（`roundNo` 1）、取消行（`roundNo` −1）；日志表 `(drop_id, round_no)` 唯一。
- 可以和 `after` 一起用。
- 和不带 `dropId` 时一样，只看当前外壳，不查发售可见性：已承诺后取消的发售，它的日志行照样查得到。
- 这场还没有日志行：200，空响应体。
- `dropId` 小于等于 0：400 `INVALID_REQUEST`。

## 11. DrandBeacon

### 11.1 链参数

drand quicknet。2026-11-30 用 `GET https://api.drand.sh/52db9ba70e0cc0f6eaf7803dd07447a1f5477735fd3f661792ba94600c84e971/info` 取到：

| 字段 | 值 |
|---|---|
| hash | `52db9ba70e0cc0f6eaf7803dd07447a1f5477735fd3f661792ba94600c84e971` |
| genesis_time | `1692803367` |
| period | `3` |
| schemeID | `bls-unchained-g1-rfc9380` |
| metadata.beaconID | `quicknet` |

写进配置（第 14 节）。开工时再用 `/info` 核对一次，把响应贴进 PR。

`DrandBeacon.chain()` 返回 `Chain("drand", hash, genesis_time, period)`，值都从配置来。轮次的产生时间用 `Chain.time(round)`，公式和 drand 一致：`genesis + (round − 1) × period`。

**`chain()` 只读配置，不发 HTTP，也不去 `/info` 取。** 发布事务里 draw 固定快照（`DrawPinHook` → `preview` → `beacons.current()`）会调它，`_architecture.md` 第四节不许在事务里调外部 HTTP。链参数对不对，开工时人工核对一次（上面），以后由复算脚本的 `--check-drand` 去 `/info` 核对（15.2）。`Beacons.current()` 同样只读配置。

### 11.2 取数接口

`GET {base}/{chainHash}/public/{round}`，按 `base-urls` 的顺序试，第一个通过校验的为准。2026-11-30 实测：

- 已经产生的轮次：200，`{"round":1000000,"randomness":"b22aad4794f7451896f7a371aa46106fd84d919f3f569acd5b2fddf1d1440af3","signature":"83ad29e4c409f9470fc2ef02f90214df49e02b441a1a241a82d622d9f608ef98fd8b11a029f1bee9d9e83b45088abe72"}`。签名 48 字节，96 个十六进制字符。
- 还没产生的轮次：425。
- `api.drand.sh`、`api2.drand.sh`、`api3.drand.sh`、`drand.cloudflare.com` 四个都通。

### 11.3 每次 `read(promised, round)` 怎么走

1. `promised` 和自己的链不相等：返回 empty，不发请求（和 FixedBeacon 一样）。
2. 现在早于 `promised.time(round)`：返回 empty，不发请求。
3. 这一轮还在退避期内（11.5）：返回 empty，不发请求。
4. 依次试每个 base：
   - 不是 200（425、404、5xx）、连不上、超时、JSON 解析失败：试下一个；
   - 200 但校验（11.4）没过：记一条 warn（base 和原因），试下一个；
   - 校验通过：返回 `Value(randomness, signature)`，清掉这一轮的退避。
5. 都不行：退避加倍，返回 empty。`DrawRunner` 保持 COMMITTED，下一轮 tick 再来。

HTTP 客户端用 JDK 的 `java.net.http.HttpClient`，不加依赖。

### 11.4 校验（不验 BLS）

- `round` 等于请求的轮次；
- `randomness` 是 64 个小写十六进制字符；
- `signature` 是偶数长度的十六进制；
- SHA-256（`signature` 的字节）等于 `randomness`。drand 的随机数就是签名的 SHA-256，2026-11-30 用第 1000000 轮核对过。
- 这几条挡得住中继把字段弄错、截断、给错轮次；挡不住伪造的签名，那要验 BLS，不做。别人要核对，用复算脚本去几个中继比（第 15 节）。
- 存库照现状：`beacon_value` 和 `seed` 都是 `randomness`，`beacon_signature` 是 `signature`。

### 11.5 退避和日志

- 每一轮（按 chainHash 加 round）在内存里记一个退避：第一次全部失败后等 `retry-backoff`（2 秒），以后每失败一次翻倍，最多 `retry-max-backoff`（60 秒）。进程重启从头算，不落库。
- 每次全部失败记一条 warn：轮次，每个 base 的失败原因摘要。退避到上限以后就是一分钟一条。
- 成功记一条 info：轮次、用的哪个 base、从这一轮产生到取到等了多久。
- 总耗时有上限：base 的个数 ×（`connect-timeout` + `read-timeout`）必须小于 `DrawRunner` 的租约（30 秒）减 5 秒。启动时校验，不满足就启动失败。默认 4 ×（2 + 3）= 20 秒。
- **按链退避，不让一个 tick 卡太久。** `DrawSchedule` 是单线程，取数在这个线程上串行做。网络丢包、连接不立刻被拒时，一次取数最多 20 秒；同时有 K 场在等随机数，一个 tick 就会卡 K × 20 秒，别的发售的冻结、出结果、公布都跟着往后拖。所以除了按轮次记的退避，再按链记一个：一条链全部 base 都失败以后，到这条链的退避期结束前，不管哪一轮都不再发请求。一个 tick 里最多只有一次全部失败的取数。

### 11.6 dev 断网

dev 默认用 drand。断网时，到点的发售停在 COMMITTED（公示里 `waitingForRandomness=true`），联网后自动继续，不换源、不换轮次。

断网时要演示完整流程：用 `FAIRDROP_DRAW_BEACON=fixed make run` 起后端，再发布发售。已经发布的按发布时的链取，改配置不影响它们。写进 README。

## 12. 按快照里的链选信标

draw 包里加一个接口（draw 不分层，和别的类放在一起）：

```java
public interface Beacons {
    /** 新发布的发售固定这条链（配置 fairdrop.draw.beacon）。 */
    BeaconSource.Chain current();

    /** 已发布的发售按快照里的链找信标；找不到返回 empty。 */
    Optional<BeaconSource> forChain(BeaconSource.Chain promised);
}
```

- `ConfiguredBeacons` 实现它。`FixedBeacon`、`DrandBeacon` 两个 bean 一直都在；`forChain` 返回 `chain()` 和 `promised` 相等的那个（record 相等：source、chainHash、genesis、period 都一样）。
- `DrawConfiguration.preview(PublishingDrop)`（draw-layering 加的，`pin` 也经过它）固定快照时用 `current()`，替换现在注入的那一个 `BeaconSource` 的 `chain()`。bench 提前截止后重建快照用的是原来快照里的链，不变；承诺时算实际轮次用的也是快照里的链，不变。
- `DrawRunner` 用 `forChain(snapshot.beacon().chain())`。
  - 找不到：记 error，停在 COMMITTED。同一场发售在一个进程里只记一次，不要每秒刷日志。
  - 什么时候会找不到：改了 `fairdrop.draw.fixed-seed`、`genesis`、`period`，fixed 链的身份就变了，之前按 fixed 发布的发售取不到随机数。这种情况要人处理，写进 `docs/design.md`。
- 现有的 `fairdrop.draw.fixed-seed`、`genesis`、`period` 留给 `FixedBeacon`，名字不改；drand 的参数放在 `fairdrop.draw.drand` 下。

## 13. 取随机数挪到事务外

这是本模块唯一改已有流程的地方（第 12 节「新发布的发售按配置选链」也算改了行为，但不动已有的流程）。draw-layering 不改行为，所以由本模块改。

**现状**：`advance` 认领租约以后，`tx.execute(step)`。`step` 先锁发售行，再 `FOR UPDATE` 抽签行，状态是 COMMITTED 时在里面调 `beacon.read`。

**改成**，COMMITTED 这一步：

1. 认领租约，不变。
2. 事务外读快照和 `beacon_round`：普通 SELECT，不加锁，条件带 `runner_id` 是自己、租约没过期；读不到就放弃。
3. 事务外取数：`beacons.forChain(chain)` 再 `read(chain, round)`。没取到：放开租约，结束。
4. 取到了，开事务：
   - 照现在的顺序先锁发售行（`roster.lock`，draw-layering 以后经 drop 的 `lockForUpdate`；必须仍是 PUBLISHED），再锁抽签行（`status='COMMITTED'`、`runner_id` 是自己、租约没过期）；
   - 条件更新成 SEEDED；
   - 影响 0 行，说明被取消了或者别人推进了，什么都不做。

SEEDED、DRAWN 两步不变，都是本地计算和写库。

租约 30 秒，DrandBeacon 最长 20 秒（11.5），取数期间租约不会过期。

## 14. 配置

`application.yml`：

```yaml
fairdrop:
  draw:
    # 新发布的发售用哪条链：fixed（本地固定信标）或 drand。已经发布的按快照里的链取，改这里不影响它们
    beacon: ${FAIRDROP_DRAW_BEACON:fixed}
    commit-lead: ${FAIRDROP_DRAW_COMMIT_LEAD:10m}
    freeze-margin: ${FAIRDROP_DRAW_FREEZE_MARGIN:2m}
    # 名单承诺以后，离这一轮随机数产生不到这么久就不能再取消（第 23 节）。启动校验 0 < cancel-guard < commit-lead
    cancel-guard: ${FAIRDROP_DRAW_CANCEL_GUARD:30s}
    # entry-pepper、fixed-seed、genesis、period 不变
    drand:
      chain-hash: 52db9ba70e0cc0f6eaf7803dd07447a1f5477735fd3f661792ba94600c84e971
      genesis: 1692803367
      period: 3
      base-urls:
        - https://api.drand.sh
        - https://api2.drand.sh
        - https://api3.drand.sh
        - https://drand.cloudflare.com
      connect-timeout: 2s
      read-timeout: 3s
      retry-backoff: 2s
      retry-max-backoff: 60s
```

| 环境 | 信标 | 怎么设 |
|---|---|---|
| dev（`make run`） | drand | `application-dev.yml` 写 `beacon: ${FAIRDROP_DRAW_BEACON:drand}` |
| test | fixed | `application-test.yml` 显式写 `beacon: fixed`；要测 drand 的用例自己改成 drand 并把 `base-urls` 指向本地桩；`cancel-guard: 1s` |
| bench | fixed，承诺提前量 5 秒，冻结余量 120 秒 | `application-bench.yml` 显式写 `beacon: fixed`、`cancel-guard: 1s` |
| e2e | fixed，承诺提前量 5 秒，冻结余量 2 秒，取消余量 1 秒 | Makefile 加 `run-e2e`：`FAIRDROP_DRAW_BEACON=fixed FAIRDROP_DRAW_COMMIT_LEAD=5s FAIRDROP_DRAW_FREEZE_MARGIN=2s FAIRDROP_DRAW_CANCEL_GUARD=1s` 再 `make run`。`docs/frontend.md` 的走查说明改成先 `make run-e2e` |

- e2e 不改 `period`：period 是 fixed 链身份的一部分，改了以后，走查时发布的发售回到 `make run` 就取不到随机数（第 12 节）。用 dev 的 30 秒周期，一场走查多等不到 30 秒。
- 走查里「后端是不是用 `run-e2e` 起的」的检查由 draw-web 加：发布后看 `configSnapshot.beacon.chain.source` 是不是 fixed，不是就直接失败，提示用 `make run-e2e`。

## 15. 复算脚本 `--check-drand`

### 15.1 用法

```sh
python3 tools/draw-verify/verify_draw.py --base-url http://127.0.0.1:8080 --drop 1 --log --check-drand
python3 tools/draw-verify/verify_draw.py <目录> --check-drand --drand-url https://api.drand.sh
```

- 先照现在的做完全部复算，都通过了才去 drand。
- 这是脚本唯一访问 drand 的地方。`--base-url` 是从 FairDrop 取公示文件，和 drand 无关。
- 计划和旧说明里写的 `--online` 就是这个选项。改名是因为脚本已经有 `--base-url`，叫 `--online` 容易被当成它。
- `--drand-url` 可以写多次，按顺序试；不写就用 11.2 的四个。

### 15.2 核对什么

1. `configSnapshot.beacon.chain.source` 必须是 `drand`。是 `fixed`：失败，提示「这场用的是本地固定信标，没有 drand 轮次可以核对」。
2. `GET {url}/{chainHash}/info`：`hash`、`genesis_time`、`period` 和快照里的链一致。
3. `GET {url}/{chainHash}/public/{commitment.beaconRound}`：
   - `round` 一致；
   - `randomness` 等于 draw.json 的 `randomness`；
   - `signature` 等于 draw.json 的 `signature`；
   - SHA-256（`signature` 的字节）等于 `randomness`。
4. 成功时多打一行：「drand 第 N 轮一致（{url}）」。

退出码：0 一致；1 复算或核对不一致（含 fixed 链）；2 所有 drand 地址都取不到。现在的脚本出错一律回 1，加 2 是为了分清「对不上」和「连不上」。

只用标准库（`urllib`、`hashlib`、`json`），每个请求超时 10 秒。

### 15.3 公示区显示的复算命令

给前端的固定文本，`{站点地址}` 用 `window.location.origin`，`{id}` 是发售 id：

```sh
python3 tools/draw-verify/verify_draw.py --base-url {站点地址} --drop {id} --log
```

`chain.source` 是 drand 的，命令末尾加 ` --check-drand`。命令下面加一句「脚本在仓库的 `tools/draw-verify/` 下：`git clone <仓库地址>`」，`<仓库地址>` 由 draw-web 换成公开仓库的地址。

## 16. 公告锚定行（R-1，主人 11-30 定）

主人定的：公告正文要能查出事后有没有被改。发布时往公示日志追加一行，带上公告正文的哈希、校验结论和放行记录的哈希，由 ai-rule 通过 `PublishHook` 写。复算脚本核对日志里的公告哈希和公示文件里的正文对得上。

这一节定格式，ai-rule 的说明引用它。本模块做日志和复算脚本这一半，ai-rule 做写入和公示文件那一半（16.5）。ai-rule 还没合时，本模块用手写的公示文件和日志测。

### 16.1 行类型

公示日志 `fd_draw_commit_log` 按 `round_no` 分三种行（取消行由第 23 节加）：

| `round_no` | 行 | `draw_json_sha256` 是什么 | 谁写、什么时候 |
|---|---|---|---|
| ≥ 1 | 抽签承诺行（现有） | `DrawCommitment` 规范 JSON 的 SHA-256 | draw，冻结时 |
| 0 | 公告锚定行 | 锚定对象（16.3）规范 JSON 原文的 SHA-256 | ai-rule，发布时 |
| −1 | 取消行 | 取消记录（23.4）规范 JSON 原文的 SHA-256 | draw，名单承诺以后取消发售时 |

- **表不改。** 列名 `draw_json_sha256` 照旧，对公告锚定行来说它存的是锚定对象的哈希。唯一键 `uk_log_draw (drop_id, round_no)` 保证一场发售最多一行公告锚定行。
- **同一条链。** 三种行共用每个外壳一条的哈希链和同一个 `seq` 序列。一场发售的公告锚定行在发布时写，承诺行在冻结时写，所以公告锚定行的 `seq` 一定更小；取消行在承诺以后写，`seq` 比承诺行大。

### 16.2 哈希输入

- `entryHash` 的公式不变：`prevHash`、`skin`、`seq`、`dropId`、`roundNo`、`drawJsonSha256`、`createdAt` 用 LF 连起来，末尾没有 LF，再算 SHA-256。公告锚定行的 `roundNo` 是 0。所以现有的 `verify_log` 校验整条链时不用改，认得出两种行。
- `createdAt` 是发布时间，截到毫秒，格式和承诺行一样（`2026-12-01T10:00:00.000+08:00`），和锚定对象的 `publishedAt` 是同一个字符串。
- `drawJsonSha256` = SHA-256（锚定对象规范 JSON 原文的 UTF-8 字节）。

### 16.3 锚定对象

规范 JSON：键按字母序，没有空白，UTF-8。ai-rule 用本模块给的 `DrawJson`（16.5）生成，和 `DrawCommitment` 是同一个序列化。复算脚本只对原文算哈希、不重新序列化，所以两边的转义细节对不上也不影响核对。

```json
{"anchorVersion":1,"announcementId":5,"bodySha256":"…","checkId":12,"configHash":"9f2c…","dropId":42,"overrideSha256":null,"publishedAt":"2026-12-01T10:00:00.000+08:00","type":"announcement","verdict":"CONSISTENT","version":3}
```

| 字段 | 值 |
|---|---|
| `type` | 固定 `announcement` |
| `anchorVersion` | 固定 1。以后要改字段，加一，复算脚本认新旧两种 |
| `dropId` | 发售 id |
| `announcementId`、`version` | 发布的那一版公告 |
| `bodySha256` | SHA-256（UTF-8（`title + "\n" + body`）），和 ai-rule 的 `fd_drop_announcement.body_sha256` 一样 |
| `configHash` | 发布时的配置哈希。等于 draw 固定快照写进 `fd_drop.config_hash` 的值，也等于冻结时承诺里的 `configHash` |
| `checkId`、`verdict` | 发布凭的那次校验：`CONSISTENT`、`INCONSISTENT`、`UNDETERMINED` 之一 |
| `overrideSha256` | 没有人工放行是 `null`；有放行是放行记录规范 JSON 的 SHA-256 |
| `publishedAt` | 发布时间，等于这一行的 `createdAt` |

**放行记录**：一个规范 JSON 字符串，`overrideSha256` 是对这个原文算的 SHA-256，公示文件里原样给出（16.4）。只有这五个键，时间格式同上：

```json
{"approvedAt":"…","checkId":12,"fields":["registrationClosesAt"],"reason":"…","requestedAt":"…"}
```

- `fields` 是那次校验里不是 `MATCH` 的项，和 ai-rule 公开接口里的 `override.fields` 一样。
- 不放管理员 id：ai-rule 的公开接口写明「不公开管理员 id」，锚进日志就永远公开了，这里不扩大公开的范围。两人确认（发起人和批准人不是同一个人）由 ai-rule 在库里保证，复算脚本查不了。
- 放行原因是管理员填的自由文本，会永远公开、进哈希链。ai-rule 的放行界面要提示「不要填个人信息」。

### 16.4 公示文件里要有什么、复算脚本怎么核对

公示文件的 `announcement` 一节由 ai-rule 的 `PublicationSection` 提供，**只有下面四个字段**，ai-rule 不另加字段：

```ts
/** JSON.parse(DrawAnnouncementSection.overrideRecord) 的结果 */
interface OverrideRecord {
  checkId: number;
  reason: string;
  fields: string[];
  requestedAt: string;   // 带 +08:00
  approvedAt: string;
}

interface DrawAnnouncementSection {
  /** 锚定对象的规范 JSON 原文。脚本直接对这个字符串算 SHA-256，不重新序列化 */
  anchor: string;
  title: string;
  body: string;
  /** 有人工放行时才有：放行记录的规范 JSON 原文（16.3） */
  overrideRecord?: string;
}
```

`anchor`、`overrideRecord` 都给原文字符串，和 `configSnapshot` 的做法一样：Java 和 Python 的 JSON 序列化在转义上只要有一点不同（放行原因是自由文本，最容易出这种事），重新序列化算出的哈希就对不上。

**页面上显示的，只从这四个字段来。** 校验结论、校验 id、配置哈希从 `anchor` 解析，放行原因、放行项、两个时间从 `overrideRecord` 解析。如果另给一个 `verdict` 或 `reason` 字段，库里改了它，页面显示改过的内容，锚定对象没变，脚本照样通过；R-1 要查的「校验结论、放行记录事后被改」就在显示这一层漏掉了。模型名、提示词版本这类不进锚定对象的信息，不放进公示文件，要看的去 ai-rule 的公开接口。

`bodySha256` 用换行连标题和正文。标题如果能带换行，就能把文字在标题和正文之间挪动、哈希不变，所以 ai-rule 的标题不许有换行（接口校验）。

`verify_draw.py` 的核对分两种模式，按 `draw.json` 的 `status` 选：

- **结果已公布（`PUBLISHED`）**：完整核对，抽签那部分照旧，公告做下面的 1–5。
- **结果还没公布**：只核对公告。粉丝最需要核对公告的是登记期间，那时 `results.csv` 还拿不到，原来的脚本一开头就要求 `PUBLISHED`，跑不起来。这种模式下：
  - 不读三个 CSV（`--base-url` 模式先取 `draw.json`，看了状态再决定取不取）；
  - 先核对 SHA-256（`configSnapshot`）等于顶层的 `configHash`；
  - 做 1、2、4；第 3 条换成 `anchor.configHash` 等于顶层的 `configHash`（发售发布以后就有）；
  - 带 `--log` 时第 5 条只要求锚定行存在、哈希和时间对得上；如果这场已经有承诺行（`COMMITTED` 起），再查锚定行的 `seq` 更小；
  - 没有 `announcement` 时报「结果尚未公布」，和原来一样；
  - 通过时打印「抽签结果还没公布，只核对了公告」。

公示文件有 `announcement` 时：

1. `anchor` 解析出来：`type` 是 `announcement`，`anchorVersion` 是 1，`dropId` 等于这场的发售 id：结果公布以后是承诺的 `dropId`，只核对公告时是 `configSnapshot` 里的 `dropId`；命令行给了 `--drop` 的，也要相等；
2. SHA-256（UTF-8（`title + "\n" + body`））等于 `anchor.bodySha256`，否则报「公告正文和锚定的哈希不符」；
3. `anchor.configHash` 等于 `commitment.configHash`。这一条取代 `ai-rule.md` 第 15 节原来的那条；
4. 放行：
   - `anchor.overrideSha256` 是 null 当且仅当 `overrideRecord` 没有；
   - 有放行时，SHA-256（`overrideRecord` 原文）等于 `overrideSha256`，否则报「放行记录和锚定的哈希不符」；解析出来的 `checkId` 等于 `anchor.checkId`；
   - 没有放行时 `verdict` 必须是 `CONSISTENT`，有放行时不能是 `CONSISTENT`（ai-rule 第 12、13 节的规则）；
   - 有放行时打印「本场公告未通过模型校验，由人工确认」和 `reason`；
5. 带 `--log` 时，日志里 `(dropId, 0)` 正好一行：
   - `drawJsonSha256` 等于 SHA-256（`anchor` 原文）；
   - `createdAt` 等于 `anchor.publishedAt`；
   - `seq` 小于本场承诺行的 `seq`。

公示文件没有 `announcement` 时，带 `--log` 的话，日志里不能有 `(dropId, 0)` 这一行，否则报「日志里有公告锚定行，公示文件没有公告」。

不带 `--log` 时只做 1–4，最后打印一行「没有核对公示日志，公告是否在发布时锚定没有查」。

**和存档比对**（`--log-archive <文件>`）。`verify_log` 只查链本身连不连贯：平台重写了整条链，`--log` 照样通过。16.6 的前提是「有人存过日志」，脚本要能用上这份存档：

- 参数是之前存下的 NDJSON（从 `after=0` 翻页存的，格式和 `/api/draws/log` 一样）；
- 存档里的每一行，在当前日志里同一个 `seq` 上的 `entryHash` 必须一样，否则报「日志第 N 行和存档不一致」；
- 存档比当前日志长也报错（当前日志不能变短）；
- 要配 `--log` 一起用，两种模式都能用。

README 写一段：怎么存日志（`curl` 翻页存成 `log.ndjson`），以后怎么用 `--log-archive` 比。

### 16.5 分工

**本模块做：**

- `DrawJson`（public，平铺的 draw 包里）：两个静态方法，给 ai-rule 生成锚定对象和放行记录的原文：
  - `String canonical(Object value)`：规范 JSON。用和 `DropConfigSnapshot` 同一个 `JsonMapper`（键按字母序），再打开 `ORDER_MAP_ENTRIES_BY_KEYS`，传 `Map` 时键也排序；
  - `String time(Instant instant)`：`+08:00`、到毫秒的时间字符串。
  - `DropConfigSnapshot.json`、`time` 改成调它。快照和承诺都是 record，没有 `Map` 字段，多开的那个开关不影响它们；draw-layering 守着的金样 JSON 和哈希照样不变。
- `CommitLog.appendAnchor(String skin, long dropId, String anchorJson, Instant at)`：
  - public，`@Transactional(propagation = MANDATORY)`，必须在调用方的事务里；
  - `at` 截到毫秒；解析 `anchorJson`，`dropId` 必须等于参数，`publishedAt` 必须等于 `DrawJson.time(at)`，否则抛 `IllegalArgumentException`。行的 `createdAt` 和锚定对象里的 `publishedAt` 由这一步保证是同一个字符串；
  - 写之前把复算脚本会查的几项先查一遍，不对就抛 `IllegalArgumentException`，整次发布回滚。日志只能追加，`(drop_id, 0)` 又有唯一键，一行写错的锚定行永远改不掉，这场的公告就永远核对不过，所以要在写之前挡住：
    - `type` 是 `announcement`，`anchorVersion` 是 1；
    - `overrideSha256` 是 null 或者 64 位小写十六进制；
    - `overrideSha256` 是 null 时 `verdict` 是 `CONSISTENT`，不是 null 时不是 `CONSISTENT`（16.4 第 4 条）；
    - `configHash` 等于这场 `fd_drop.config_hash` 现在的值。同一个发布事务里 `DrawPinHook`（100）已经写好了这一列，它是 draw 自己的列，draw 自己查不算越界。
  - 照冻结的做法：先 `lock(skin)` 锁日志头，再写 `round_no = 0` 这一行（`draw_json_sha256` = SHA-256（`anchorJson` 原文）），更新日志头；
  - 同一场发售写第二次会撞唯一键，异常照常抛出，那是程序错误。
- draw 不定义锚定对象的 Java 类型，只收原文，解析成 `JsonNode` 查上面那几个字段，不认识公告的其他字段。
- `verify_draw.py` 照 16.4 核对。
- `/api/draws/log` 不改：锚定行照常返回，`roundNo` 是 0。前端按 `roundNo` 区分两种行（10.1）。

**ai-rule 做**（派单前的小 PR 改它的说明，引用这一节）：

- 发布门槛通过以后，在同一个发布事务里：
  1. 取一次发布时间 `at`；有放行的，先用 `DrawJson.canonical` 生成放行记录原文；
  2. 用 `DrawJson.canonical` 生成锚定对象原文，`publishedAt` 是 `DrawJson.time(at)`；
  3. 把两段原文存进自己的表，列由 ai-rule 定；
  4. 调 `appendAnchor(skin, dropId, anchorJson, at)`。
- `PublicationSection` 只给出 16.4 的四个字段，`anchor`、`overrideRecord` 原样取存下的原文。
- 标题不许有换行，创建公告时校验（16.4）。
- **ai-rule 因此要依赖 draw-api**：`appendAnchor`、`DrawJson` 和复算脚本的核对都是本模块加的。计划和 `_deps.json` 里 ai-rule 的依赖要加上 draw-api。
- 只在公告被改成 `PUBLISHED` 的那次写。`fairdrop.announcement.required=false` 时，这次发布没有公告被发布就不写。
- 锁的顺序：发布事务先锁发售行（`publishDraft` 的条件更新），再锁日志头。冻结也是先锁发售行，再锁日志头。两边顺序一致，不会死锁。

### 16.6 能查出什么、查不出什么

- **能查出：**
  - 发布以后改了公告正文，不管有没有同时改库里的 `body_sha256`；
  - 改了校验结论；
  - 改了或删了放行记录，包括把人工放行改成「一致」。

  这些都在发布时进了哈希链，改了以后对不上。登记期间用「只核对公告」的模式（16.4）就能查，不用等结果公布。
- **查不出的：**
  - 某段时间里改了、之后又改回来的。只有在改动期间跑过脚本、或者那时存过公示文件和日志的人能发现。
  - 平台重写整条链。前提和现有的日志一样：有人在事后改动之前存过日志（从 `after=0` 翻页存档），再用 `--log-archive` 比；没人留档时查不出。`docs/design.md` 抽签一节已经这么写。
- **锚的是发布时的那一版。** 规矩上发布以后不能再发新一版公告（`ai-rule.md` 第 3 节；新建一版要求发售还是草稿，否则 409 `DROP_NOT_DRAFT`）。这条规矩挡不住直接改库；直接改库的，靠上面的核对查出来。
- **bench 提前截止的边角：** dev 加 bench 下对有公告的发售用 bench 的提前截止，配置会重新固定，第 3 条核对会失败。这只是 bench 工具的边角（`build/draw-layering.md` 4.7）。

## 17. 测试

测试和 e2e 都不访问外网。

**Java：**

1. `DrandBeacon` 单元测试，本地桩用 JDK 的 `com.sun.net.httpserver.HttpServer`：
   - 正常：桩返回第 1000000 轮的真实数据（11.2 的值，存成 `src/test/resources/draw/drand-quicknet-1000000.json`），取到的值和文件一致；
   - 第一个 base 回 500，换第二个；第一个 base 连上不回，读超时以后换第二个；
   - 第一个 base 的 `randomness` 改掉一个字符、或者 `round` 不对：都换下一个；
   - 425：返回 empty；
   - 早于这一轮的产生时间：不发请求（桩计数为 0）；
   - 全部失败以后，退避期内再调不发请求，过了退避期再发；成功以后退避清零；
   - `promised` 是别的链：不发请求；
   - 启动校验：base 个数 × 两个超时之和不小于 25 秒时启动失败。
2. `ConfiguredBeacons` 单元测试：`current()` 按配置；`forChain` 按相等找；找不到返回 empty。
3. 抽签集成测试（test profile 里改成 drand，`base-urls` 指向桩；桩对任何轮次现生成 48 字节随机签名，`randomness` = 它的 SHA-256）。换了配置，这个类用自己的 Spring 上下文，要加 `@DirtiesContext`，跑完就关掉，免得它的登记消费者留在后台抢测试队列（`IntegrationTestBase` 的约定）：
   - 桩全部失败：到点后停在 COMMITTED，`GET /draw` 的 `waitingForRandomness=true`；桩恢复以后自动走到 PUBLISHED，复算脚本（目录模式）通过；
   - **取数时不锁发售行**：桩每个请求停 3 秒；这期间另一个连接执行 `SELECT … FROM fd_drop WHERE id=? FOR UPDATE NOWAIT` 能拿到锁；
   - 快照里是 fixed 链的发售，在 `current` 换成 drand 以后照样用 FixedBeacon 抽完（怎么换 `current` 不限：测试配置、测试里替换 bean 都行）。
   - 同一个用例里，另一场按 fixed 发布、还没冻结的发售，在 `current` 换成 drand 以后走一次 bench 提前截止（`closeForBench`）再读公示：快照里的链还是 fixed。现有的 `DrawIntegrationTest` 跑的时候配置没变，守不住这一条。
4. `/draw/me` 集成测试：8.3 的每一行一个用例，另外：
   - 没登录 401；草稿、已取消（承诺前后取消的都算）、别的外壳 404；
   - **DRAWN 不泄露**：推进到 DRAWN（结果行已经写了、还没公布），响应里没有 `drawResult`、没有 `bucketRank`；
   - WON、WAITLIST 的 `entryRef`、`bucketRank` 和 `results.csv` 里这一行一致；`waitlistPosition = bucketRank − quota`；`won` 和 `bucketRank ≤ quota` 一致；
   - 两个用户各查各的，看不到对方的；
   - 不写库：PENDING 的老发售（`config_snapshot` 为空）查完以后仍为空。
5. 「我的登记」：
   - 一页里同时有没冻结、冻结后入围、冻结后剔除、公布后中签、公布后候补、冻结后取消各一场：每项字段对；SQL 正好 4 条，第 4 条查的是 `fd_draw`，都不含 `COUNT`（这一页有候补，payment 合进来以后是 5 条，见 9.3）；
   - 外壳下没有发售 1 条、这一页为空 2 条，断言不变；
   - 同一场发售，列表里的 `drawResult` 和 `/draw/me` 的 `drawResult` 序列化后相等。
6. 日志过滤：有日志的 `dropId` 返回一行，和不过滤时那一行相同；没有日志的返回空；`dropId=0` 回 400。
7. 架构测试（draw-layering 加的：drop、skin、registration 都不 import draw）照样过。
8. 公告锚定行（`CommitLog.appendAnchor`）：
   - 在事务外调用抛 `IllegalTransactionStateException`；
   - `publishedAt` 和 `at` 对不上、`dropId` 对不上：抛 `IllegalArgumentException`，不写行；
   - `type`、`anchorVersion` 不对，`overrideSha256` 不是 null 也不是 64 位十六进制，有放行却是 `CONSISTENT`、没放行却不是 `CONSISTENT`，`configHash` 和 `fd_drop.config_hash` 不同：都抛 `IllegalArgumentException`，不写行、日志头不变；
   - `DrawJson.canonical` 对 `Map` 和 record 都按键排序；含引号、反斜杠、换行和中文的字符串照 JSON 规则转义；
   - 写进去的行 `roundNo` 是 0，`drawJsonSha256` 是原文的 SHA-256，`entryHash` 按 16.2 算得出来，日志头的 `last_seq`、`last_hash` 跟着更新；
   - 同一场写第二次抛唯一键冲突，日志头不变（事务回滚）；
   - 先写锚定行、再冻结同一场：两行在同一条链上，`?dropId` 返回两行，锚定行在前；把整条日志导出成 `log.ndjson`，配上手写的 `announcement` 一节，复算脚本目录模式带 `--log` 通过。
9. 承诺以后的取消：23.8 的 Java 用例。

**Python**（`tools/draw-verify/test_verify.py`，用 `http.server` 在本进程里起桩）：

- drand 一致：退出码 0；
- `randomness` 不一致、`signature` 不一致、`round` 不一致、`/info` 里的 `period` 不一致：1；
- fixed 链：1，提示不能核对；
- 第一个地址连不上、第二个通：0；
- 都连不上：2。

公告锚定行（16.4），用手写的公示文件和 `log.ndjson`：

- 一致：通过；有放行的打印「由人工确认」和原因；
- 改正文一个字：报「公告正文和锚定的哈希不符」；
- 改 `anchor` 原文（比如把 `verdict` 改成 `CONSISTENT`、`overrideSha256` 改成 null）：带 `--log` 时报日志哈希不符；
- 改 `overrideRecord` 原文里的 `reason`：报「放行记录和锚定的哈希不符」；
- 有放行但 `verdict` 是 `CONSISTENT`、没放行但 `verdict` 不是 `CONSISTENT`：都报错；
- `anchor.configHash` 和承诺的不同：报错；
- 公示文件没有 `announcement`、日志里有这场的锚定行：报错；
- 锚定行的 `seq` 比承诺行大：报错；
- 不带 `--log`：做 1–4，打印「没有核对公示日志」那一行。

只核对公告的模式（`status` 不是 `PUBLISHED`）：

- 有公告、一致：通过，打印「抽签结果还没公布，只核对了公告」；`--base-url` 模式下桩没收到取 CSV 的请求；
- 改正文一个字、改 `overrideRecord`：报错；`anchor.configHash` 和顶层 `configHash` 不同：报错；
- 带 `--log`：没有承诺行时只查锚定行；已经有承诺行的（`COMMITTED`），锚定行 `seq` 更大时报错；
- 没有公告：报「结果尚未公布」。

和存档比对（`--log-archive`）：

- 存档是当前日志的前缀：通过；
- 存档里某一行的 `entryHash` 和当前日志同一个 `seq` 的不同（模拟重写整条链）：报「和存档不一致」；
- 存档比当前日志长：报错。

承诺以后的取消：23.8 的 Python 用例。

## 18. 验收

- `make test` 全过，PR 里列出比基线多的用例；`make web-test` 过；`npm run e2e` 用 `make run-e2e` 起的后端跑过；`python3 -m unittest` 跑 `tools/draw-verify/test_verify.py` 过。
- DrandBeacon 的本地桩测试覆盖：换 base、自洽校验、全部失败停在 COMMITTED、恢复后继续、退避。
- 取随机数不在事务里，有测试。
- 按快照里的链选信标，有测试。
- `/draw/me` 的每种状态有测试；DRAWN 不泄露结果。
- 「我的登记」带 `entryRef`、`drawResult`，SQL 4 条（payment 以后有候补时 5 条）。
- 日志能按 `dropId` 过滤。
- `verify_draw.py --check-drand` 可用，README 有用法。
- 手动冒烟（dev、联网，只做一次）：`make run`（默认 drand），建一场短周期发售跑到公布，`verify_draw.py --base-url … --drop … --log --check-drand` 通过，输出贴进 PR。
- 第 6–10 节写的接口和实现一致；有出入的在 PR「说明里的缺口」里列出。
- `CommitLog.appendAnchor` 和复算脚本的公告核对照第 16 节做了，有测试；ai-rule 还没合，用手写的公示文件测。
- 复算脚本在结果公布前能只核对公告；`--log-archive` 能和存档比对。README 写了两种用法。
- 承诺以后的取消照第 23 节做了：截止按实际轮次的产生时间减 `cancel-guard`，先拿锁再读时钟；承诺后取消的公示文件和两份名单照样能查；取消行进日志；复算脚本有「已取消」模式和「有承诺、取不到公示文件」的检查。23.8 的用例都有。
- `0012-draw-api.sql` 能重复执行，`bench/check-migrations.sh` 通过。

## 19. 要改的文档

- `docs/api.md`「抽签公示与管理」：加 `/draw/me`、「我的登记」的两个字段、日志的 `dropId` 参数；把「draw-api 将提供……`--online` 选项」改成实际做了什么；写明两种时间格式。
- `docs/design.md` 抽签一节：
  - drand 接入（按快照选信标、取数在事务外、自洽校验、不验 BLS、退避、dev 断网、fixed 链参数不能随便改）；
  - 公示日志有两种行（16.1），公告锚定行的哈希输入和锚定对象（16.2、16.3），能查出什么（16.6）。
- `docs/architecture.md`：draw 实现 registration 扩展点这条边。
- `docs/testing.md`：新测试。
- `docs/frontend.md`：走查先 `make run-e2e`。
- `README.md`：「复算一场抽签」加 `--check-drand`、只核对公告的模式、怎么存日志和 `--log-archive`；dev 默认 drand、断网时怎么办。
- `docs/requirements.md`：DRAW-3 改成后端已实现（drand），DRAW-6 改成后端已实现。
- 承诺以后的取消（第 23 节）：
  - `docs/api.md`：取消接口的可选请求体和两个新错误码，`CANCELLED`，取消行；
  - `docs/design.md` 抽签一节：截止怎么定、为什么先拿锁再读时钟、能查出什么和查不出什么（23.7）；
  - `docs/database.md`：`fd_draw_cancellation`；
  - `docs/requirements.md` 5.2：加一条「名单承诺以后，只能在这一轮随机数产生以前取消；取消记录进公示日志」；
  - README「复算一场抽签」：已取消的模式。
- `CHANGELOG.md`。
- `docs/handoff/changes/draw-api.md`，含「用到的模式」；另写一段给课程：面试被问「平台能不能挑结果」怎么答（23.7）。
- 不改 `course/`。

## 20. 对已有表和接口的改动

- 表：新建 `fd_draw_cancellation`（`0012-draw-api.sql`，23.4），已有的表不改。
- 接口：
  - 新接口 `GET /api/drops/{id}/draw/me`；
  - 「我的登记」每项加两个可选字段（只加不改）；
  - `GET /api/draws/log` 加可选参数 `dropId`；
  - 公示日志多一种行：`roundNo` 为 0 的公告锚定行（ai-rule 合了以后才会写）；
  - 公示日志再多一种行：`roundNo` 为 −1 的取消行；承诺以后取消的发售，公示接口和两份名单照样返回，`status` 是 `CANCELLED`；取消接口多两个错误码（第 23 节）。
- 行为：
  - `DrawRunner` 取随机数挪到事务外；
  - 新发布的发售用哪条链由 `fairdrop.draw.beacon` 定，dev 默认 drand；
  - 名单承诺以后，到了这一轮随机数产生前 `cancel-guard` 就不能取消（第 23 节）。
- 配置：新加 `fairdrop.draw.beacon`、`fairdrop.draw.drand.*`、`fairdrop.draw.cancel-guard`；`commit-lead` 和 `freeze-margin` 分别用环境变量 `FAIRDROP_DRAW_COMMIT_LEAD` 和 `FAIRDROP_DRAW_FREEZE_MARGIN` 覆盖；Makefile 加 `run-e2e`。

## 21. 这个模块要支撑的简历条目

**第 2 条（draw-replay）。** 数字的口径不变：抽签用时用 FixedBeacon 测，不含等随机数的时间（计划第五节）。本模块让这一条里的「drand 公开随机数」成真，复算脚本也能去 drand 核对。

面试会追问的，在 draw-core 那几条之外再加：

- 取随机数为什么放在事务外？——外网请求慢或超时的时候，事务会一直锁着发售行，取消、冻结都要等。放在外面，取到以后再开一个短事务按条件更新。
- 服务端不验 BLS，怎么知道随机数是真的？——服务端只查轮次对得上、randomness 是 signature 的 SHA-256，挡住中继出错。真假由任何人用 `--check-drand` 去几个中继核对。BLS 验签要 pairing 库，Python 标准库做不到，照实说。
- 换了随机数源，已经发布的发售怎么办？——链写进了配置快照和配置哈希，取数按快照里的链找实现；配置只影响以后发布的。
- 用户怎么确认自己的结果？——`/draw/me` 给出自己的 entry_ref，在 `results.csv` 里找到这一行，再用脚本复算整份名单。
- 公告事后被改能查出来吗？——发布时把公告正文的哈希、校验结论、放行记录的哈希作为一行写进公示日志，和抽签承诺在同一条哈希链上；事后改了，复算脚本对不上，登记期间就能查，不用等结果公布。查不出的照实说：改了又改回来的，只有当时核对过或存过档的人能发现；控制整个库的平台能重写整条链，要有人存过日志、用 `--log-archive` 比才查得出。
- 平台能不能挑结果（看了随机数不满意就取消）？——照 23.7 最后一段答。

## 22. 说明里的默认做法（主人可以改）

- **被剔除的用户能看到自己被剔除，以及原因代码（不含备注）。** 理由：`exclusions.csv` 本来就公开了 entry_ref 和原因代码，用户拿到自己的 entry_ref 就能查到。不想让用户看到原因的话，要同时去掉 `reasonCode` 和剔除时的 `entryRef`，只留 `outcome=EXCLUDED`：只去掉 `reasonCode`，用户拿 `entryRef` 去 `exclusions.csv` 照样查得到。`entry_ref` 是用保密的 pepper 算的 HMAC，用户自己算不出来。
- **`LOST` 本模块不返回，留给 payment。** 理由见 8.3。
- **dev 默认用 drand**（11.6）。理由：演示的就是真的公开随机数。代价是 dev 断网时，到点的发售会一直停在 COMMITTED，要用 `FAIRDROP_DRAW_BEACON=fixed make run` 起。想让 dev 默认 fixed、联网演示时再切 drand，改 `application-dev.yml` 一行。
- **锚进公示日志的放行记录只有五个键，不含管理员 id**（16.3）：和 ai-rule 公开接口「不公开管理员 id」一致。代价是两人确认没法由复算脚本核对，只能信库里的约束。想让外人也能核对两人确认，可以加两个管理员 id 的哈希，但同一个管理员在不同发售里的哈希相同，等于公开了「是不是同一个人」，所以默认不加。

## 23. 承诺以后的取消（PR #11 审查 S1，协调人 11-30 定）

**问题。** draw-core 里，从承诺（COMMITTED）到公布（PUBLISHED）之间管理员都能取消发售。这一轮的随机数一产生就是公开的，平台又知道每个 entry_ref 对应哪个 user_id，可以先算出谁中签，不满意就取消、重建一场，等于能否决一次结果。取消以后公示接口和两份名单都回 404，承诺从公示页上消失，只剩日志里的一行。

**规则**（协调人定）：

1. 名单承诺以后，到这一轮随机数产生之前，可以取消；随机数产生以后不能再取消，抽签照常公布。
2. 承诺过的发售取消以后，`draw.json` 和两份名单照样能查，`status` 显示已取消；取消原因追加进公示日志。
3. 取消规则在 drop 的取消流程里，经扩展点 `CancelHook` 改（23.2）；draw 实现，不直接改 drop 的代码。drop 那一半也由本模块做：draw-layering 已经派出，不往它里面加（协调人 11-30 定）。

还没承诺的发售（PENDING，包括草稿）照现在的规矩取消：没有公开的承诺，也就没有能否决的结果，不留记录，公示接口照旧 404。

### 23.1 截止时间

- **按这一轮的产生时间判断，不按抽签状态。** drand 的随机数在产生时间就公开了，本服务取到、改成 SEEDED 要晚一点；断网时会一直停在 COMMITTED。按「状态还是 COMMITTED」判断，平台可以在 drand 公开以后、自己取到以前取消。
- **「这一轮」是承诺里的 `beaconRound`**（迟到顺延以后的实际轮次），不是 `originalRound`。产生时间 = `(genesis + (beaconRound − 1) × period) × 1000` 毫秒，链参数取这一行 `fd_draw` 的 `beacon_genesis`、`beacon_period_s`，和 7.1 的公式一样。
- **截止 = 产生时间 − `cancel-guard`**，到了截止（含截止那一毫秒）就拒绝。
  - `cancel-guard` 留给两件事：本机时钟和 drand 网络的时钟差；取消事务拿到锁以后到提交的那几毫秒。
  - 默认 30 秒；test、bench、e2e 用 1 秒（这几个环境的 `commit-lead` 是 5 秒）。
  - 启动校验 `0 < cancel-guard < commit-lead`，不满足就启动失败。小于 `commit-lead` 才保证准时承诺的发售有取消窗口：准时承诺大约在 `freezeAt − freeze-margin`，窗口大约是 `commit-lead + freeze-margin − cancel-guard`。按第 14 节的 e2e 配置，约为 5 + 2 − 1 = 6 秒。
- **时钟用应用的 `Clock`。** `FixedBeacon` 判断「到没到轮次时间」用的也是它。测试用固定的 Clock 时，「还能取消」和「还取不到随机数」用的是同一个时钟。
- **先拿锁，再读时钟。** 对已有承诺的发售，取消事务依次锁发售行、抽签行和日志头。三把锁都拿到以后才读一次 `Clock`、判断截止。锁等待可以很长（InnoDB 默认 50 秒）：在等锁以前判断的话，判断时没过截止，提交时可能已经过了产生时间。拿到锁以后只剩几条写。

### 23.2 drop 那一半：扩展点 `CancelHook`

drop 还没分层，照 `_architecture.md` 第三节的过渡规则，本模块在 drop 包里加接口和调用，PR 里写明。draw-layering 已经派出，不往它里面加（协调人 11-30 定）。签名照 `_architecture.md` 第七节，放在 `com.fairdrop.drop`：

```java
public interface CancelHook {
    void onCancelling(CancellingDrop drop);
}

/** reason 是管理员填的原因，没填是 null。 */
public record CancellingDrop(long id, String skin, DropStatus status, String reason) {}
```

`AdminDropService.cancel` 现在是一条条件 UPDATE，不开事务。改成一个事务：

```java
public DropView cancel(long dropId, String reason) {
    tx.executeWithoutResult(s -> {
        Drop drop = 在事务里锁发售行;                          // draw-layering 4.2 的 lockForUpdate，或者同一条 DropMapper.lockById
        if (drop == null) → 现在 requireExists 回的 404 DROP_NOT_FOUND;
        if (drop.getStatus() 不是 DRAFT、PUBLISHED) → 现在的 409 DROP_NOT_CANCELLABLE，文案不变;
        CancellingDrop view = new CancellingDrop(drop.getId(), drop.getSkin(), drop.getStatus(), reason);
        for (CancelHook hook : cancelHooks) hook.onCancelling(view);
        if (dropMapper.cancel(dropId) != 1) throw new IllegalStateException("取消时发售状态已变");
    });
    return detail(dropId);
}
```

- `AdminDropService` 的构造参数加 `List<CancelHook> cancelHooks`，和 `PublishHook` 一样按 `@Order` 排序。draw 的实现是 100。
- 顺序是锁行、查状态、调钩子、再条件更新。钩子要知道取消前的状态（草稿还是已发布），所以不像发布那样先条件更新。行已经锁住，条件更新必定改到 1 行。
- 钩子的约定同 `PublishHook`（`_architecture.md` 第七节）：加入取消事务，不能 `REQUIRES_NEW`；要锁自己的表时发售行在前；不调模型、不发外部 HTTP。排在 draw（`@Order(100)`）后面的钩子仍在同一事务内运行，此时 draw 已经判过截止。这些钩子不能等锁，也不能做耗时操作。抛 `BizException` 就回滚整个取消，错误码原样回前端。
- 请求体：`AdminDropController.cancel` 收可选的 `CancelForm(String reason)`（`@RequestBody(required = false)`）。`reason` 去掉首尾空白后为空就当 null；最多 200 字，不能有 `\r`、`\n`，否则 400 `INVALID_REQUEST`（`@Size`、`@Pattern`，走现有的校验处理）。不带请求体和现在一样。
- 还没承诺的发售，取消的结果、错误码和文案都和现在一样，差别只是一个事务里多一次加锁读。现有的取消测试不改。

### 23.3 取消时 draw 做什么

`DrawCancelHook implements CancelHook`（`@Component`、`@Order(100)`，包内可见）。drop 的取消事务已经锁了发售行、确认状态是 DRAFT 或 PUBLISHED，然后调它：

1. `SELECT … FROM fd_draw WHERE drop_id = ? AND round_no = 1 FOR UPDATE`。没有这一行（还没冻结；草稿也没有）：直接返回，什么都不做。
2. 状态是 `SEEDED`、`DRAWN`：抛 409 `DRAW_CANCEL_CLOSED`。`PUBLISHED` 时发售已经是 `DRAWN`，drop 自己就回 409 `DROP_NOT_CANCELLABLE`，走不到这里。
3. 状态是 `COMMITTED`（`FROZEN` 和承诺在同一个事务里，看不到）：
   1. `reason` 是 null：抛 400 `CANCEL_REASON_REQUIRED`，文案「名单已经公开承诺，取消要填原因，原因会写进公示日志」；
   2. `commitLog.lock(skin)` 锁日志头；
   3. 读 `at = clock.instant()`，截到毫秒。`at` 不早于截止：抛 409 `DRAW_CANCEL_CLOSED`；
   4. 生成取消记录原文（23.4），插一行 `fd_draw_cancellation`，调 `commitLog.appendCancellation(skin, dropId, recordJson, at)` 追加 `round_no = −1` 的日志行；
   5. `fd_draw.status` 不改，留在 `COMMITTED`。draw-layering 4.4 的待办扫描按发售状态把它滤掉，不会再推进。
4. 返回以后 drop 把发售条件更新成 `CANCELLED`，提交。任何一步抛异常，整个取消回滚：发售还是 `PUBLISHED`，没有取消记录，日志不变。

`DRAW_CANCEL_CLOSED` 的文案：「第 {beaconRound} 轮随机数 {HH:mm:ss} 产生，取消截止到 {HH:mm:ss}。过了截止不能取消，抽签照常公布」，时间按 Asia/Shanghai。

**和取种子的竞争。** 取种子的短事务（第 13 节第 4 步）也是先锁发售行，并且要求发售还是 `PUBLISHED`。取消先提交，取种子影响 0 行；取种子先提交，取消看到 `SEEDED`，回 409。正常走不到这一步：截止早于产生时间，产生时间以前 `FixedBeacon` 不给值、drand 也还没有这一轮。锁的顺序是第二道防线。

### 23.4 取消记录和日志行

**新表**（`db/migrations/0012-draw-api.sql`，`schema.sql` 同步）：

```sql
CREATE TABLE IF NOT EXISTS fd_draw_cancellation (
    drop_id     BIGINT      NOT NULL,
    record_json TEXT        NOT NULL COMMENT '取消记录的规范 JSON 原文；公示日志里这场 round_no = -1 那一行的 draw_json_sha256 是它的 SHA-256',
    created_at  DATETIME(3) NOT NULL COMMENT '等于记录里的 cancelledAt',
    PRIMARY KEY (drop_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '名单承诺以后取消的发售：取消记录原文';
```

- 归 draw：只有 `DrawCancelHook` 写，`DrawPublication` 读。
- 只建新表，和别的迁移谁先合并都没关系（计划第四节）。编号按计划第四节「draw-api 没有预留号，从 0012 往后分配」分给本模块。
- 为什么另建表：日志表只存哈希，原因原文没有地方放；原文又要原样给出，复算脚本才能直接对它算哈希（和 16.4 的 `anchor` 一样，不重新序列化）。不加在 `fd_draw` 上：那是给已有的表加列，列的顺序要和别的迁移排先后。

**取消记录**：规范 JSON，用 `DrawJson.canonical` 生成（16.5），键按字母序，没有空白：

```json
{"beaconRound":12345678,"cancelVersion":1,"cancelledAt":"2026-12-01T19:58:12.345+08:00","commitmentSha256":"…","dropId":42,"reason":"门店临时停业","type":"cancel"}
```

| 字段 | 值 |
|---|---|
| `type` | 固定 `cancel` |
| `cancelVersion` | 固定 1。以后改字段就加一，复算脚本认新旧两种 |
| `dropId` | 发售 id |
| `beaconRound` | 承诺里的 `beaconRound` |
| `commitmentSha256` | 本场承诺行的 `drawJsonSha256`，把这次取消和那一次承诺绑在一起 |
| `reason` | 管理员填的原因 |
| `cancelledAt` | `DrawJson.time(at)`，等于日志行的 `createdAt` |

- 不放管理员 id，理由同 16.3。
- 原因会永久公开、进哈希链。管理端的取消框提示「原因会永久公开，不要填个人信息」。长度和换行由 drop 的请求校验管（23.2：最多 200 字，不能有换行）。

**日志行**：

- `round_no = −1`，`draw_json_sha256` = SHA-256（取消记录原文的 UTF-8 字节），`created_at` = `at`。
- `entryHash` 的公式不变（16.2），`roundNo` 写成 `-1`。现有的 `verify_log` 不用改，认得出这一行。
- 唯一键 `uk_log_draw (drop_id, round_no)` 保证一场最多一行取消行。它在承诺以后写，`seq` 一定比承诺行大。
- `CommitLog.appendCancellation(String skin, long dropId, String recordJson, Instant at)`：包内可见，`@Transactional(propagation = MANDATORY)`。照 `appendAnchor` 的做法锁日志头、写行、更新日志头（`DrawCancelHook` 已经锁过日志头，同一个事务里再锁一次不会等）。追加前校验 `type`、`cancelVersion`、`dropId`、`commitmentSha256`（本场承诺行的哈希）和 `cancelledAt`。取消时间须等于 `DrawJson.time(at)`，并且不早于本场承诺的 `committedAt`。任一项不符就抛 `IllegalArgumentException`，整次取消事务回滚。日志只能追加，写错一行就永远改不掉。

### 23.5 接口

**取消**是 drop 的接口，请求体由本模块加（23.2）：`POST /api/admin/drops/{id}/cancel`，请求体可选 `{"reason": "门店临时停业"}`。

| 状态 | code | 什么时候 |
|---|---|---|
| 200 | — | 取消成功，回 `DropView`（现有） |
| 400 | `INVALID_REQUEST` | 原因超过 200 字或带换行（23.2） |
| 400 | `CANCEL_REASON_REQUIRED` | 名单已经承诺，没填原因（本模块） |
| 409 | `DROP_NOT_CANCELLABLE` | 已抽签、已取消（现有） |
| 409 | `DRAW_CANCEL_CLOSED` | 这一轮随机数已经产生，或者离产生不到 `cancel-guard`（本模块） |

现有的前端不带请求体：草稿和还没承诺的发售照样能取消；已经承诺的回 `CANCEL_REASON_REQUIRED`，前端用现有的错误提示显示文案。取消框加原因输入由 draw-web 做。

**承诺以后取消的发售**，各接口回什么。「承诺以后取消」的判断：发售是 `CANCELLED`，并且有 `fd_draw_cancellation` 行。

| 接口 | 回什么 |
|---|---|
| `GET /api/drops/{id}/draw`、`GET /api/admin/drops/{id}/draw` | 200 `DrawDocument`：`status` 是 `CANCELLED`，有 `commitment`、`cancellation`；`waitingForRandomness` 是 false；没有 `randomness` 和它以后的字段 |
| `entries.csv`、`exclusions.csv` | 200，和取消前一样 |
| `results.csv` | 409 `DRAW_FILE_UNAVAILABLE`（不会有结果） |
| `GET /api/draws/log?dropId=` | 承诺行、取消行；有公告的还有锚定行 |
| `/draw/me` | 404 `DROP_NOT_FOUND`，不变。本人的编号在「我的登记」里照样有（第 9 节），可以拿去 `entries.csv` 里找 |
| 管理端立即冻结、增删剔除 | 不变（10.2 的表） |

承诺以前取消的发售，所有接口都和现在一样回 404。

- `DrawPublication` 里的 `drops.requireVisible(id)` 改成 `drops.requireInActiveSkin(id)`（draw-layering 4.2 加的），再加本模块的判断：草稿 404；`CANCELLED` 并且没有取消记录 404；其他照常。只看有没有取消记录，不看有没有 `fd_draw` 行：本模块合进来以前就在承诺后取消的旧数据（只可能是测试和 dev 的数据）没有取消记录，照旧 404。
- `CANCELLED` 是接口算出来的。`fd_draw.status` 没有这个值，表的 CHECK 不改。

```ts
type DrawStatus = 'PENDING' | 'FROZEN' | 'COMMITTED' | 'SEEDED' | 'DRAWN' | 'PUBLISHED' | 'CANCELLED';

interface DrawDocument {
  // ……10.1 的字段
  /** status 是 CANCELLED 时才有 */
  cancellation?: DrawCancellation;
}

interface DrawCancellation {
  /** 取消记录的规范 JSON 原文（23.4）。脚本直接对这个字符串算 SHA-256；页面上的原因和取消时间从它解析，不另给字段（理由同 16.4） */
  record: string;
}
```

### 23.6 复算脚本

`draw.json` 的 `status` 是 `CANCELLED` 时，脚本走第三种模式「已取消」：

1. 承诺部分照常核对：配置哈希、发布轮次、承诺提前量、冻结和承诺时间、实际轮次和迟到标志；`entries.csv`、`exclusions.csv` 的哈希等于承诺里的 `listHash`、`exclusionHash`。不读 `results.csv`。有公告的照 16.4 核对公告。
2. 解析 `cancellation.record`：`type` 是 `cancel`，`cancelVersion` 是 1，`dropId`、`beaconRound` 等于承诺里的，`commitmentSha256` 等于 SHA-256（承诺的规范 JSON）。
3. 核对记录里的时间满足 `committedAt <= cancelledAt < 第 beaconRound 轮的产生时间`。早于承诺时报「取消记录早于承诺」，等于或晚于产生时间时报「取消记录未早于随机数产生」。脚本只能核对这个区间，平台的 `cancel-guard` 没有写进公示文件。
4. `draw.json` 里不能有 `randomness`、`seed`、`signature`、`seededAt`、`drawnAt`、`publishedAt`、`winnersByBucket`，否则报「已取消的抽签不该有随机数和结果」。
5. 带 `--log`：日志里 `(dropId, −1)` 正好一行；`drawJsonSha256` 等于 SHA-256（`record` 原文），`createdAt` 等于 `cancelledAt`，`seq` 比承诺行大。 验链按 `seq` 排序。第 16.5 节的公告锚定行在调用 `appendAnchor` 前由发布方取时间，日志头在方法内才锁住，并发发布时 `createdAt` 可能随 `seq` 倒退。
6. 通过时打印「取消记录上的时间比第 N 轮随机数产生时间早 X 秒。记录的原因是……」。
7. 不带 `--log`：做 1–4，最后打印「没有核对公示日志，取消记录有没有写进日志没有查」。

另外两条，已有的两种模式也要做：

- 公示文件不是 `CANCELLED`、带 `--log` 时，日志里不能有这场的 `(dropId, −1)`，否则报「日志里有取消行，公示文件不是已取消」。
- `--base-url` 模式下 `GET /draw` 回 404：再取一次 `/api/draws/log?dropId=`。里面有这场的承诺行，就报「公示日志里有这场的承诺，公示文件却取不到」，退出码 1。平台直接改库，把承诺过的发售改成已取消、又不写取消记录，在这里能查出来。

`--log-archive` 照旧，三种模式都能用。

### 23.7 能查出什么、查不出什么

面试被问「平台能不能挑结果」照这一节答，课程也照这一节讲（第 19 节的 changes 文件）。

- **应用时钟准确且信标按时出数时，管理端有取消截止。** 承诺以后能取消的时间是从承诺到「这一轮随机数产生前 `cancel-guard`」。这段时间里随机数还不存在，平台算不出谁中签。过了截止，接口拒绝取消。即便平台拖着不取已公开的随机数，公众也能看到该轮已经出数而公示页仍在等待。
- **取消会留痕。** 承诺过的发售取消以后，公示文件、两份名单、承诺行、取消行都还在，取消原因永久公开。复算脚本可核对取消记录与承诺的哈希，并查出记录上的时间比该轮随机数产生时间早多少秒。公示页从同一份记录取原因。
- **直接改库的：**
  - 把发售改成已取消、不写取消记录：公示文件回 404，但日志里的承诺行还在，`--base-url` 模式报「有承诺、取不到公示文件」（23.6）；
  - 事后改取消原因或时间：哈希对不上；
- **当前日志单独查不出事后补写。** 随机数产生后补一条取消记录，把 `cancelledAt` 写在允许区间内，或者在发售仍为 COMMITTED 时把服务器时钟往回调再走正常取消接口，都可能留下同样的记录。时间由平台填写。若有人在该轮产生后、补写前存过完整日志，就能指出当时还没有这一行。`--log-archive` 只检查存档是当前日志的前缀，末尾追加一行照样通过。要发现这种补写，得人工比较可信的存档时间和 `cancelledAt`，确认存档时已过记录标注的时间，存档里却还没有取消行。
- **FixedBeacon 下这条规则没有意义。** 固定信标的随机数由配置算出，提前就知道。fixed 只用于测试和演示（7.1 已注明）。
- **代价：过了截止就取消不了。** drand 一直取不到的发售（比如 dev 断网，11.6）会一直停在 COMMITTED，也取消不了，只能等网络恢复、走完抽签（第 3 节「取不到就一直等」照旧）。生产上真遇到长时间取不到，要人工处理，这次不做。

面试时的回答：「名单承诺以后，管理端按应用时钟在本轮随机数产生前关闭取消入口。承诺和两份名单仍可查，取消原因随公示文件公开。复算脚本能核对取消记录与承诺是否对得上，以及记录上的时间是否早于该轮产生时间。这个时间是平台写的。平台若在出数后补写，只有在补写前存过日志、能对照存档时间的人才有证据指出来。」

### 23.8 测试

**Java**（抽签集成测试，FixedBeacon，测试里用能拨动的 Clock）：

- 还没冻结的发售取消：和现在一样，没有取消记录，日志不变，公示接口 404。
- 承诺以后、截止以前取消（带原因）：
  - `fd_draw.status` 还是 `COMMITTED`；`fd_draw_cancellation` 有一行，原文能解析，各字段对；日志多一行 `roundNo` −1，`drawJsonSha256`、`entryHash` 照 16.2 算得出来，日志头跟着更新；
  - `GET /draw` 回 `CANCELLED`，有 `commitment`、`cancellation`；两份名单 200，内容和取消前一样；`results.csv` 409；`/draw/me` 404；日志 `?dropId` 返回承诺行和取消行；
  - 把时钟拨过产生时间、跑几轮 `DrawRunner`：还是 `COMMITTED`，没有随机数。
- 截止边界：`at` 等于截止时回 409 `DRAW_CANCEL_CLOSED`，发售还是 `PUBLISHED`，没有取消记录，日志头不变；截止前 1 毫秒能取消。
- `SEEDED`、`DRAWN` 时取消：409 `DRAW_CANCEL_CLOSED`。已公布（发售 `DRAWN`）：409 `DROP_NOT_CANCELLABLE`。
- 承诺以后不带原因：400 `CANCEL_REASON_REQUIRED`，什么都没改。
- 迟到顺延的发售：截止按 `beaconRound` 算，不按 `originalRound`。`originalRound` 已经产生、`beaconRound` 的截止还没到时，能取消。
- **先拿锁再读时钟**：测试里另一个事务先锁住日志头（模拟别的发售正在冻结），这时发取消请求；等锁期间把时钟拨过截止；放锁以后取消回 409，没有取消记录。
- `appendCancellation`：事务外调用抛 `IllegalTransactionStateException`。以下三种情况各自抛 `IllegalArgumentException`，日志行数和日志头均保持原值：`cancelledAt` 与 `at` 不符、`cancelledAt` 与 `at` 一致但比本场 `committedAt` 早 1 毫秒、`commitmentSha256` 不符。取消时间恰等于承诺时间且其余字段合法时可以追加。同一场写第二次撞唯一键，事务回滚。
- 启动校验：`cancel-guard` 为 0，或者不小于 `commit-lead`：启动失败。
- 端到端：把承诺后取消的那一场导出成目录（`draw.json`、两份名单、`log.ndjson`），复算脚本带 `--log` 通过，打印取消那一行。
- **取消钩子**（`CancelHookIntegrationTest`，放 `drop` 的测试包，写法同 draw-layering 的 `PublishHookIntegrationTest`：`@DirtiesContext`，`@Import` 一个 `@Order(150)` 的测试钩子，带模式字段）：
  - 「记录」：取消一场已发布、还没冻结的发售，带原因：钩子收到的 `status` 是 `PUBLISHED`，`reason` 是去掉首尾空白的原因；取消一场草稿、不带请求体：`status` 是 `DRAFT`，`reason` 是 null；
  - 「抛异常」：钩子抛 `BizException.conflict("TEST_HOOK", …)`，接口回 409 `TEST_HOOK`，发售还是原来的状态；
  - 原因 201 字、带换行：400 `INVALID_REQUEST`，钩子没被调；
  - 已取消、已抽签的发售：409 `DROP_NOT_CANCELLABLE`，钩子没被调；不存在：404 `DROP_NOT_FOUND`；
  - 现有的取消测试不改、全过。

**Python**（`test_verify.py`，手写的公示文件）：

- 已取消、一致：通过，打印取消信息；
- `cancelledAt` 比 `committedAt` 早 1 毫秒，报「取消记录早于承诺」。两者相等且还没到产生时间，核对通过。
- `cancelledAt` 等于或晚于产生时间，报「取消记录未早于随机数产生」。
- 改 `record` 里原因的一个字，带 `--log`：报日志哈希不符；`commitmentSha256` 不对：报错；
- 已取消的 `draw.json` 里有 `randomness`：报错；
- `PUBLISHED` 的公示文件、日志里有这场的取消行：报错；
- `--base-url`：桩对 `/draw` 回 404、日志里有这场的承诺行：报「有承诺、取不到公示文件」，退出码 1；日志里也没有：照旧报取不到；
- 不带 `--log`：做 1–4，打印提示行。
