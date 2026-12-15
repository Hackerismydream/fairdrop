# 接口说明

后端只提供 JSON 接口，路径都在 `/api` 下。本机 dev 环境的地址是 `http://127.0.0.1:8080`；前端开发服务器（5173）和 full profile 的 nginx（8081）都把 `/api` 转发到后端。

- 要登录的接口带请求头 `Authorization: Bearer <token>`。token 从 `POST /api/auth/login` 拿，30 分钟有效，每次带着它访问会尝试续满。
- 请求体和响应体都是 JSON。时间是业务时区 Asia/Shanghai 的本地时间，不带时区，比如 `2026-12-20T20:00:00`。
- 分页接口的参数是 `page`（从 1 开始，默认 1）和 `size`（1–100，默认 20），返回 `{"items":[...],"total":N,"page":1,"size":20}`。
- 每个接口的 curl 例子和真实输出见 [getting-started.md](getting-started.md)：[走一遍登录流程](getting-started.md#走一遍登录流程)、[用管理接口建一场发售](getting-started.md#用管理接口建一场发售)、[走一遍登记](getting-started.md#走一遍登记)。
- 健康检查是 `GET /actuator/health`，不在 `/api` 下，dev profile 会列出 db、redis、rabbit 的状态。

## 接口一览

| 方法 | 路径 | 登录 | 说明 |
|---|---|---|---|
| POST | `/api/auth/code` | 否 | 发验证码 |
| POST | `/api/auth/login` | 否 | 验证码登录 |
| POST | `/api/auth/logout` | 是 | 登出，删除 token |
| GET | `/api/users/me` | 是 | 当前用户（手机号打码） |
| POST | `/api/users/me/real-name` | 是 | 绑定实名（演示：只校验证件号格式和校验位） |
| GET | `/api/drops` | 否 | 当前外壳下的发售列表，带服务端时间 |
| GET | `/api/drops/{id}` | 否 | 单场可见发售详情，含款式、当次计算的阶段和服务端时间。草稿、取消或跨外壳返回 404 |
| GET | `/api/drops/{id}/eligibility` | 是 | 按当前外壳的资格规则判断能否登记 |
| GET | `/api/stores` | 否 | 门店列表，只列启用的 |
| GET | `/api/skin` | 否 | 当前外壳（配置项 `fairdrop.skin`），`{"skin":"trendy-toy"}` 或 `{"skin":"sneaker"}`，前端按它选主题和文案 |
| POST | `/api/drops/{id}/registrations` | 是 | 登记，body `{"skuId": 1}`；200 成功或已登记，202 处理中，409 不在登记期或换了款式（`REGISTRATION_SKU_LOCKED`） |
| GET | `/api/drops/{id}/registrations/me` | 是 | 我的登记状态（以数据库为准）；`verifying` 为 `true` 表示这场发售在核对模式 |
| GET | `/api/users/me/registrations` | 是 | 我的登记列表（只有库里的行），落库时间新的在前。参数 `page`（从 1 开始，默认 1）、`size`（1–50，默认 20）。返回 `{"items":[...],"page":1,"size":20,"hasMore":false}`，没有总数，见下文[我的登记列表](#我的登记列表) |
| GET | `/api/admin/drops` | ADMIN | 发售分页列表，含草稿和其他外壳，新建的在前。参数 `status`（可选）、`page`（从 1 开始，默认 1）、`size`（1–100，默认 20）。返回 `{"items":[...],"total":N,"page":1,"size":20}`（0.4.0 之前返回的是数组） |
| POST | `/api/admin/drops` | ADMIN | 新建草稿，发售和款式一起写（一个事务），201。款式可以先传 `[]`；同一场里款式名重复 400 `DROP_SKU_NAME_DUPLICATE` |
| GET | `/api/admin/drops/{id}` | ADMIN | 发售详情，任何状态、任何外壳 |
| PUT | `/api/admin/drops/{id}` | ADMIN | 修改草稿：整体覆盖，款式整组替换；不是草稿 409 `DROP_NOT_DRAFT` |
| POST | `/api/admin/drops/{id}/publish` | ADMIN | 发布 DRAFT → PUBLISHED，提交后预热登记窗口。不是草稿 409 `DROP_NOT_DRAFT`；发布前检查不过 409：`DROP_TIME_INVALID`、`DROP_ALREADY_CLOSED`、`DROP_SKUS_EMPTY`、`DROP_SKU_QUOTA_INVALID` |
| POST | `/api/admin/drops/{id}/cancel` | ADMIN | 取消，可选体 `{"reason":"原因"}`，最多 200 字且不能换行。承诺后必须填原因，并在实际轮次的取消截止前提交。已抽签、已取消 409 `DROP_NOT_CANCELLABLE` |
| GET | `/api/admin/drops/{id}/draw-readiness` | ADMIN | 开抽前检查 |
| GET | `/api/admin/stores` | ADMIN | 门店分页列表，含停用的，按 id 排序。参数 `name`（可选，按名字模糊查，`%` 和 `_` 按普通字符算）、`page`、`size` 同上 |
| POST | `/api/admin/stores` | ADMIN | 新建门店，201；重名（含已停用的）409 `STORE_NAME_TAKEN` |
| GET | `/api/admin/stores/{id}` | ADMIN | 门店详情 |
| PUT | `/api/admin/stores/{id}` | ADMIN | 修改门店：整体覆盖，不改启用状态；重名 409 `STORE_NAME_TAKEN` |
| POST | `/api/admin/stores/{id}/disable` | ADMIN | 停用，用户端门店列表里不再出现；重复停用结果一样 |
| POST | `/api/admin/stores/{id}/enable` | ADMIN | 重新启用 |

管理接口里找不到 id 时回 404（`DROP_NOT_FOUND`、`STORE_NOT_FOUND`）。请求体和查询参数校验失败都是 400 `INVALID_REQUEST`，带 `errors`（字段名和提示）。

## 错误响应

错误响应统一用 Problem Details（`application/problem+json`）。业务错误、参数校验失败、401 和 403 另带一个 `code` 字段给前端判断：

```json
{"type":"about:blank","title":"Unauthorized","status":401,"detail":"请先登录","code":"UNAUTHENTICATED"}
```

Spring MVC 自己处理的错误没有 `code` 字段，前端按 `status` 判断。这类错误包括路径不存在（404）、请求方法不对（405）、查询参数类型不对（比如 `page=abc`，400）等。请求体读不出来的 400 带 `code`：`INVALID_REQUEST_BODY`。

## 错误码

带 `code` 的错误，按 HTTP 状态分组。`detail` 是给人看的中文提示，前端按 `code` 判断。

| HTTP | `code` | 什么时候 |
|---|---|---|
| 400 | `INVALID_REQUEST` | 请求体、查询参数或路径参数校验失败，带 `errors` |
| 400 | `INVALID_REQUEST_BODY` | 请求体读不出来：不是合法的 JSON，字段类型不对（`"skuId":"abc"`），或者整数字段传了小数（`"skuId":1.5`，不会截成 1）。不带 `errors`，`detail` 不回显传进来的值 |
| 400 | `CODE_EXPIRED` | 验证码已过期或没发过 |
| 400 | `CODE_MISMATCH` | 验证码错误 |
| 400 | `CODE_ATTEMPTS_EXCEEDED` | 验证码试错超过 5 次，这个验证码作废 |
| 400 | `ID_NUMBER_INVALID` | 证件号格式或校验位不对 |
| 400 | `SKU_NOT_IN_DROP` | 登记时传的款式不属于这场发售 |
| 400 | `DROP_SKU_NAME_DUPLICATE` | 新建或修改草稿时，同一场发售里款式名重复 |
| 401 | `UNAUTHENTICATED` | 没带 token、token 失效或已登出，或者 token 对应的账号不存在 |
| 403 | `FORBIDDEN` | 不是管理员却访问 `/api/admin` 下的接口 |
| 403 | `REAL_NAME_REQUIRED` | 潮玩外壳：没完成实名就登记。资格检查接口 `GET /api/drops/{id}/eligibility` 不报错，在响应的 `reasonCode` 里返回同一个值 |
| 404 | `DROP_NOT_FOUND` | 发售不存在。用户端接口里，草稿、已取消的和别的外壳的发售也按不存在处理 |
| 404 | `STORE_NOT_FOUND` | 门店不存在 |
| 409 | `ID_NUMBER_ALREADY_BOUND` | 这个证件号已经绑定了别的账号 |
| 409 | `REAL_NAME_ALREADY_VERIFIED` | 当前账号已经实名，不能更换 |
| 409 | `REGISTRATION_NOT_OPEN` | 登记还没开始（按 Redis 时钟；`SYNC_DB` 模式下按应用的时钟） |
| 409 | `REGISTRATION_CLOSED` | 登记已截止（按 Redis 时钟；`SYNC_DB` 模式下按应用的时钟） |
| 409 | `REGISTRATION_SKU_LOCKED` | 登记过以后换了款式。款式以第一次提交的为准。另带扩展字段 `skuId`、`skuName`（他登记的款式），见下文[换款式的 409](#换款式的-409) |
| 409 | `DROP_NOT_DRAFT` | 只有草稿能修改、能发布 |
| 409 | `DROP_TIME_INVALID` | 发布前检查：不满足开放登记 < 登记截止 ≤ 抽签 |
| 409 | `DROP_ALREADY_CLOSED` | 发布前检查：登记截止时间已经过了 |
| 409 | `DROP_SKUS_EMPTY` | 发布前检查：一个款式都没有 |
| 409 | `DROP_SKU_QUOTA_INVALID` | 发布前检查：有款式的名额不大于 0 |
| 409 | `DROP_NOT_CANCELLABLE` | 已抽签或已取消的发售不能再取消 |
| 409 | `STORE_NAME_TAKEN` | 门店重名，停用的门店也算 |
| 429 | `CODE_SEND_TOO_FREQUENT` | 同一手机号 60 秒内再次发码，响应头带 `Retry-After`（秒） |
| 500 | `INTERNAL_ERROR` | 没有处理到的异常，详情只打在服务端日志里 |
| 503 | `SERVICE_BUSY` | 依赖暂时不可用，detail 为「服务繁忙，请稍后重试」，响应头 `Retry-After: 1` |
| 503 | `ASYNC_TIMEOUT` | MVC 异步请求到期，响应头 `Retry-After: 1` |
| 503 | `SMS_NOT_CONFIGURED` | 当前 profile 没有配置短信通道 |
| 503 | `SMS_SEND_FAILED` | prod 短信渠道拒绝或请求失败，验证码失效 |

503 带 `Retry-After` 表示可以在指定秒数后再试。写操作可能已部分生效，默认需用户手动确认重试。登记可以自动用原款式重交一次，去重位和首次受理记录保留第一次的结果。重交得到 202 时还需等过重发冷却，再查名单或按原款式提交。截止后无法补交。登录由用户手动再点，发 token 前可能已消费验证码，提示失效时再获取。短信通道错误没有重试头。

只在 bench profile 下出现的两个见下文[压测 profile 的接口](#压测-profile-的接口)。

## 登记接口的回答

`POST /api/drops/{id}/registrations` 受理以后，响应体是 `{"status":...,"message":...,"dropId":...,"skuId":...,"acceptedAt":...}`：

| HTTP | `status` | 含义 |
|---|---|---|
| 200 | `REGISTERED` | 登记成功。默认的 BROKER_CONFIRM 模式下，表示 RabbitMQ 已经确认收下持久化消息；写进名单还要一小会儿。`SYNC_DB` 模式下表示这一行已经写进库 |
| 200 | `ALREADY_REGISTERED` | 已经登记过，重复提交不会多占名额。款式和受理时间取库里的 |
| 202 | `PROCESSING` | 这次没拿到 broker 的确认，不是失败也不是成功，要按 `GET /api/drops/{id}/registrations/me` 查。`SYNC_DB` 模式不会回 202 |

Redis 切过主以后（核对模式），202 不带 `skuId` 和 `acceptedAt`。202 分哪几种情况、`/me` 的三种状态（`REGISTERED`、`PROCESSING`、`NOT_REGISTERED`）和 `verifying` 字段，见 [design.md 的「202 是什么意思」](design.md#202-是什么意思)。

`SYNC_DB` 模式（见 [design.md 的「三种确认模式」](design.md#三种确认模式)）的响应字段和上面一样，只是少了几种情况：登记接口只回 200 和 4xx，200 的 `skuId`、`acceptedAt` 总是有；`/me` 只有 `REGISTERED` 和 `NOT_REGISTERED`，`verifying` 总是 `false`。登记过以后换款式同样是 409 `REGISTRATION_SKU_LOCKED`，提示和扩展字段里是库里的款式。

### 换款式的 409

```json
{"type":"about:blank","title":"Conflict","status":409,
 "detail":"你在这场发售已经选了「晴空·常规款」，登记后不能更换；登记状态请查看「我的登记」",
 "code":"REGISTRATION_SKU_LOCKED","skuId":1,"skuName":"晴空·常规款"}
```

- `skuId`、`skuName` 是这个人登记的款式：平时是首次受理的款式，库里有行时是库里的。前端直接显示，不用再查 `/me`。
- 款式名取不到时（款式被删了，正常不会），`detail` 写「款式 {id}」，只带 `skuId`。
- 核对模式下库里还没有这个人的行：`detail` 是「你在这场发售已经提交过登记，登记后不能更换款式；最终款式以「我的登记」为准」，不带 `skuId`、`skuName`。Redis 记的首次款式可能是切主之后才记的，不一定是最终落库的那个。
- 0.4.0 及更早的版本里 `detail` 写的是「款式 {id}」，没有这两个扩展字段。

## 我的登记列表

`GET /api/users/me/registrations?page=1&size=20`，要登录：

```json
{"items":[
   {"dropId":2,"dropTitle":"【示例】云朵熊「星夜」系列 首发登记","dropStatus":"PUBLISHED","phase":"OPEN",
    "skuId":3,"skuName":"星夜·常规款","acceptedAt":"2026-11-29T16:20:01.532"},
   {"dropId":1,"dropTitle":"【示例】云朵熊「晴空」系列 首发登记","dropStatus":"CANCELLED","phase":"UNAVAILABLE",
    "skuId":1,"skuName":"晴空·常规款","acceptedAt":"2026-11-29T09:00:00.123"}],
 "page":1,"size":20,"hasMore":false}
```

- 只有库里的行，按落库时间（`created_at`）倒序，同一毫秒的按 id 倒序。去重位在、库里还没有行的（处理中、核对中）不在这里，要看 `GET /api/drops/{id}/registrations/me`。三种确认模式都一样，不查 Redis。
- 只列当前外壳的发售。`dropStatus` 是 `PUBLISHED`、`DRAWN` 或 `CANCELLED`，取消了的也列出来；`phase` 按服务端时钟现算，取消的是 `UNAVAILABLE`。
- 没有总数，`hasMore` 说明还有没有下一页（服务端多取一条判断）。`page` 小于 1、`size` 不在 1–50 之间：400 `INVALID_REQUEST`。
- `skuName` 在款式被删掉时没有。冻结后列出本人的 `entryRef`，有结果时列出与 `/draw/me` 相同的 `drawResult`。没有值的字段省略。
- 外壳没有发售时 1 条 SQL，空页 2 条，非空页 4 条，不发 COUNT。依次查当前外壳的发售、按 `idx_registration_user` 查这一页的登记、查这一页涉及的发售的款式和本人的抽签行，见 [database.md 的 `fd_registration`](database.md#25-fd_registration-登记)。

## 开抽前检查的响应

`GET /api/admin/drops/{id}/draw-readiness` 返回 `ready` 和不满足的原因 `reasons`，另外带截止和静置期、主队列和死信队列的 ready / unacked、Stream 的积压、库里的登记数 `dbRegistrations` 和 Redis 的 `redisBitcount`。判断规则见 [design.md 的「开抽前检查」](design.md#开抽前检查)。`SYNC_DB` 模式下 `deadlinePassed`、`settled` 按应用的时钟判，`redisTime` 照样是 Redis 的时间，`redisBitcount` 一般是 0。

## 压测 profile 的接口

只在 `--spring.profiles.active=dev,bench` 下存在，只用于压测（见 [benchmark.md](benchmark.md)），要 ADMIN：

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/api/admin/bench/drops` | 建一场压测用的发售：开放时间按 Redis 时钟往前推 1 分钟，2 小时后截止，两个款式。参数 `title`（可选） |
| POST | `/api/admin/bench/drops/{id}/close` | 提前截止：截止时间改成 Redis 时钟加 `delayMs`（默认 1000，200–60000），同时更新 Redis 里的登记窗口。`delayMs` 不在范围内 400 `BENCH_DELAY_INVALID`；截止时间已经比这次要改的早 409 `BENCH_ALREADY_CLOSING` |
| POST | `/api/admin/bench/draw-fixtures?users=N` | ADMIN、dev 与 bench 同时启用。无请求体。为 N 个已准备的实名压测用户建两个款式、插入登记并发布一场发售，返回 200 `{"dropId":123,"registrations":10000,"freezeMarginMillis":120000}`。N 为 2–100000 的整数，越界 400 `BENCH_USERS_INVALID`，缺失或非整数 400。库名不符 409 `BENCH_DB_REQUIRED`，已准备的用户不足 409 `BENCH_USERS_NOT_READY`。若批量准备完成时已经截止，发布返回 409 `DROP_ALREADY_CLOSED`，完整草稿留在压测库中。未登录 401 `UNAUTHENTICATED`，普通用户 403 `FORBIDDEN`。 |

`SYNC_DB` 模式下，建压测发售和提前截止使用应用时钟，与登记接口采用相同的阶段判定时钟。

## 抽签公示与管理


公示文件和快照的时间字符串采用 `+08:00`，精确到毫秒。发售列表与「我的登记」的时间按 Asia/Shanghai 解读，不带时区。首轮 `roundNo=1`。公开接口允许匿名访问。管理接口使用 `Authorization: Bearer <token>`。

| 方法与路径 | 请求 | 成功响应 |
|---|---|---|
| GET `/api/drops/{id}/draw` | 无 | 200 公示 JSON，下载时命名为 `draw.json`。发布后即可查询 |
| GET `/api/drops/{id}/draw/entries.csv` | 无 | 200 UTF-8，每行 `entry_ref,bucket_key,seats`，按匿名编号升序 |
| GET `/api/drops/{id}/draw/exclusions.csv` | 无 | 200 UTF-8，每行 `entry_ref,reason_code`，按匿名编号升序 |
| GET `/api/drops/{id}/draw/results.csv` | 无 | 200 UTF-8，每行 `bucket_key,bucket_rank,entry_ref,score,won`，按桶名、数值名次升序，won 为 true 或 false |
| GET `/api/draws/log?after=0` | 可选游标，默认 0，可同时传正整数 `dropId` 过滤 | 200 NDJSON，每行 `{seq,skin,dropId,roundNo,drawJsonSha256,prevHash,entryHash,createdAt}`。`drawJsonSha256` 是本行原文的 SHA-256，轮号 0 对应公告锚定对象，1 对应承诺，−1 对应取消记录。每页最多 500 行，下一页传本页最后一个 seq，空响应表示结束 |
| GET `/api/drops/{id}/draw/me` | 登录，按 token 查本人 | 200 `{dropId,drawStatus,entry,entryRef?,skuId?,skuName?,quota?,drawResult?}`，草稿、已取消、外壳不符回 404 `DROP_NOT_FOUND` |
| GET `/api/admin/drops/{id}/draw` | 无 | 200 同公示 JSON，前端据此显示状态和时间线 |
| POST `/api/admin/drops/{id}/draw` | 无请求体 | 200 同公示 JSON。通过开抽前检查后可提前冻结，已冻结时返回当前进度 |
| GET `/api/admin/drops/{id}/draw/exclusions` | 无 | 200 数组，每项 `{userId,reasonCode,note?,decidedBy}` |
| POST `/api/admin/drops/{id}/draw/exclusions` | JSON `{"userId":23,"reasonCode":"MANUAL","note":"审核确认"}` | 204。userId 为正整数，手工新增允许 MULTI_ACCOUNT、RATE_ABUSE、MANUAL，SCALPER_LEAD 由线索复核写入和撤销。note 可省略，最多 255 字，请填写非个人信息 |
| DELETE `/api/admin/drops/{id}/draw/exclusions?userId=23` | 正整数查询参数 | 204。未冻结时重复删除仍返回 204 |

公示 JSON 随状态增加字段，空字段省略。

- `PENDING` 起含 `status,configSnapshot,configHash,freezeAt,waitingForRandomness`。`configSnapshot` 是可直接保存或计算 SHA-256 的原文字符串。解析后含 `schemaVersion,dropId,skin,opensAt,closesAt,drawAt,paymentWindowMinutes,skus:[{id,name,quota,priceCents?}],commitLeadMillis,beacon:{chain:{source,chainHash,genesis,period},round}`。genesis 为 Unix 秒，period 为秒。
- `COMMITTED` 起含不可变对象 `commitment:{algorithmVersion,dropId,roundNo,configHash,listHash,exclusionHash,entryCount,excludedCount,originalRound,beaconRound,lateCommit,frozenAt,committedAt}`。两个名单 CSV 开放。界面在此状态轮询。`waitingForRandomness` 仅在此时为 true。
- `SEEDED` 起含 `randomness,seed,seededAt`，信标提供签名时有 `signature`。`DRAWN` 增加 `drawnAt`。`PUBLISHED` 增加 `publishedAt,winnersByBucket`，例如 `{"sku:1":2,"sku:2":0}`，同时开放结果 CSV。
- 开抽前检查沿用 `GET /api/admin/drops/{id}/draw-readiness` 的 `ready,reasons,settleAfterCloseMillis`。编辑页建议抽签时间至少为「截止 + 静置期 + 承诺提前量 + 自动冻结余量」。`freezeAt` 是原轮次最晚承诺时间；自动冻结可以提前一个余量开始，倒计时可标「原轮次承诺截止」。复算脚本的 `--check-drand` 选项核对 drand 链和实际出数。
- 名单承诺后取消的场次返回 `CANCELLED`，附 `commitment` 与 `cancellation.record` 原文，`waitingForRandomness=false`。两份名单继续开放，结果文件回 409 `DRAW_FILE_UNAVAILABLE`。承诺前取消的场次公示回 404。
- 公示页按发售取 NDJSON 日志，空正文表示没有记录。页面只在公布、承诺后取消或已有公告时给出复算命令。drand 链还需已有随机数和签名才追加 `--check-drand`。
- `/draw/me` 的 `entry` 在冻结前为 `NOT_FROZEN`，冻结后缺席为 `NOT_ENTERED`。`ENTERED` 附匿名编号及快照中的款式和名额。`EXCLUDED` 附编号与 `drawResult:{outcome:"EXCLUDED",reasonCode}`。公布后入围者得到 `WON` 或 `WAITLIST` 和 `bucketRank`，候补另有 `waitlistPosition=bucketRank-quota`。私有备注始终省略。`LOST` 保留桶内名次，省略候补位次。v2 快照含价格，v1 的原文与哈希保持有效。
- `POST /api/admin/drops/{id}/cancel` 的原因首尾空白去除，全空按缺省处理。非法原因回 400 `INVALID_REQUEST`，承诺后缺少原因回 400 `CANCEL_REASON_REQUIRED`，达到取消截止回 409 `DRAW_CANCEL_CLOSED`。

错误沿用 Problem Details，业务判断读 `code`。

| 状态 | code | 条件 |
|---|---|---|
| 400 | INVALID_REQUEST | 参数越界、请求体字段校验失败 |
| 400 | INVALID_REQUEST_BODY | JSON 或字段类型错误、未知 reasonCode |
| 400 | Spring 默认参数错误 | 路径、查询参数类型不对或缺少必填查询参数，可能没有 code |
| 401 / 403 | UNAUTHENTICATED / FORBIDDEN | 管理路由缺少登录态或 ADMIN 权限 |
| 404 | DROP_NOT_FOUND | 发售不存在、外壳不匹配。公示及状态查询对草稿、承诺前取消的发售回 404，承诺后取消继续公开 |
| 409 | DRAW_NOT_READY | 立即冻结时检查未通过，扩展字段 `reasons` 为中文原因数组 |
| 409 | DRAW_FILE_UNAVAILABLE | 名单尚未承诺或结果尚未公布 |
| 409 | DRAW_NOT_OPEN / DRAW_FROZEN | 发售状态不支持本次写入，或名单已经冻结 |
| 409 | DRAW_ALREADY_EXCLUDED / DRAW_REF_COLLISION | 重复剔除，或本轮匿名编号冲突导致整次冻结回滚 |

## 模型调用管理

以下路径都在 `/api/admin/ai` 下，要求管理员身份。

| GET 路径 | 参数 | 返回 |
|---|---|---|
| `/features` | 无 | features 含可用性与原因、模型、并发、熔断窗口和当天额度；prompts 含 promptId、version、sha256 |
| `/calls` | 可选 feature、status、refType、refKey、evalRunId、promptId、from、to。page 从 1 开始，size 默认 20，最大 100 | items、total、page、size，按 id 倒序，含业务引用、提示词版本、状态、尝试数、四桶 token、金额、估算标志、耗时、起止时间 |
| `/calls/{id}` | 调用 id | 列表字段加 promptSha256、inputSha256、outputSummary；找不到回 404 AI_CALL_NOT_FOUND |
| `/summary` | 可选 feature，必填 from、to，最长 31 天 | calls、byStatus、degradedRate、latencyMs、costYuan、tokens、byPromptVersion |

时间参数用带偏移量的 ISO 时间，范围左闭右开。统计仅对 OK 的耗时取最近秩 P50/P95，降级率的分母是逻辑调用数。金额以元的字符串表示，四位小数，每日成本上限两位。参数无效回 400 INVALID_REQUEST。

bench profile 另提供管理员探针 `POST /api/admin/bench/ai/probe`，请求字段为 feature、runId、n、token，使用 gateway-probe 提示词，返回调用 ID、状态、耗时、次数、成本与复用标志。

## 发售公告

管理接口以 `/api/admin/drops/{dropId}` 为前缀，要求 ADMIN。公告路径中的版本号从 1 起。

| 方法与相对路径 | 请求 | 成功响应 |
|---|---|---|
| GET /announcements | — | 按版本倒序，包含 latestCheck |
| POST /announcements | title、body（标题不能换行） | 201，新版公告 |
| GET /announcements/{version} | — | 公告正文、摘要、状态和 latestCheck |
| POST /announcements/{version}/checks | — | 同步校验，返回 attempt、verdict、reasonCode、fields、configHash、configIsCurrent、aiCall、override |
| GET /announcements/{version}/checks | — | 按 attempt 倒序 |
| POST /announcements/{version}/checks/{checkId}/override | reason，10 到 500 字 | 201，REQUESTED |
| POST /announcements/{version}/checks/{checkId}/override/approve | — | 另一位管理员确认，返回 APPROVED |
| GET /publish-gate | — | required、ready、code、版本、校验编号、结论、放行状态及两个配置哈希 |

发布门槛的 409 依次为 ANNOUNCEMENT_REQUIRED、ANNOUNCEMENT_NOT_CHECKED、ANNOUNCEMENT_STALE、ANNOUNCEMENT_BLOCKED。重复校验返回 CHECK_IN_PROGRESS，被回收的旧请求返回 CHECK_ABORTED。放行只对最新版最新一次已完成的校验有效，重复申请、同人确认及对一致结果申请均返回 409。

公开接口 `GET /api/drops/{dropId}/announcement` 返回版本、正文、摘要、发布时间、配置哈希和 verification。人工放行时，verification.override 含公开原因、时间和逐项名称。不可见发售返回 404 DROP_NOT_FOUND，可见发售没有已发布公告时返回 404 ANNOUNCEMENT_NOT_FOUND。

## 晒单、评论和黄牛线索

帖子和评论的正文去首尾空白后为 1–500 个 Unicode 码点。分页从 1 开始，默认每页 20 条，最多 50 条。

| 路径 | 请求 | 响应 |
|---|---|---|
| GET `/api/drops/{id}/posts` | 公开，page、size | 可见帖子，按 id 倒序 |
| GET `/api/posts/{id}/comments` | 公开，page、size | 可见评论，按 id 正序。父帖不可见回 404 |
| POST 上述任一路径 | 登录并实名，JSON 含 content、UUID 格式 clientRequestId | 新建 201，重试 200。限频 429 带 Retry-After |
| GET `/api/me/posts` | 登录，page、size | 本人发帖和评论，status 为 PUBLISHED、REVIEWING 或 REJECTED |
| GET `/api/admin/moderation/posts` | status、dropId、autoStage、decidedBy、from、to、page、size | 含规则命中、模型结论、自动和最终判定 |
| GET `/api/admin/moderation/reviews` | status 默认为 OPEN，page、size | 人审任务，附管理端帖子详情 |
| POST `/api/admin/moderation/posts/{id}/judge` | decision、expectedStatus、labels | 判定后的帖子。状态已变或重复原结论回 409 |
| POST `/api/admin/moderation/posts/{id}/redispatch` | 无正文 | 204。排队帖重新进入转发扫描 |
| GET `/api/admin/moderation/stats` | from、to | 审核环节、降级、人审、队列积压、降速窗口 |
| GET `/api/admin/moderation/export` | from、to | 管理员下载 NDJSON，Cache-Control 为 no-store |
| GET `/api/admin/drops/{id}/scalper-leads` | 可选 status | 发售、冻结状态、复核汇总、证据列表 |
| POST `/api/admin/drops/{id}/scalper-leads/sync` | 无正文 | 刷新后的列表 |
| POST `/api/admin/drops/{id}/scalper-leads/{leadId}/decision` | EXCLUDE 或 DISMISS、expectedStatus、evidenceLinkId、可选 note | 复核后的线索。名单冻结、证据撤销后尝试剔除或状态冲突回 409 |

公开列表仅含 QUEUED_VISIBLE、VISIBLE 的帖子。原因码 SCALPER_LEAD 表示「关联到黄牛帖，经人工复核」。撤销从线索页操作，手工删除该原因回 409 EXCLUSION_FROM_LEAD。

`GET /api/admin/moderation/stats` 的 `human.rejudgedByStage` 按该次被修改的上一条有效结论计数。管理员首次改动自动终局时计入 RULE、MODEL 或 KEYWORD。管理员改动另一条人工结论时计入 HUMAN，包括模型 UNSURE 经人审后再次改判。

## 中签订单与模拟支付

用户接口要求登录。订单归属校验失败返回 404 `ORDER_NOT_FOUND`。回调使用原始字节的 HMAC-SHA256 验签。时间精确到毫秒，含 +08:00 偏移量。

| 方法与路径 | 响应 |
|---|---|
| GET `/api/orders/me?dropId=&page=&size=` | 本人订单的 `page:{items,total,page,size}` 与生成中的 `pending`。所有页都只返回本人在当前发售范围内尚未落库的预留。page 从 1 开始，size 最大 50，dropId 可省略 |
| GET `/api/orders/{orderNo}` | 单号、发售和款式、来源和轮次、金额、状态、付款截止、递补截止及数据库当前时间 |
| POST `/api/orders/{orderNo}/payments` | 201，支付号、金额、截止时间与 cashierPath。已到期或已进入终态返回 409 ORDER_NOT_PAYABLE |
| POST `/api/orders/{orderNo}/forfeit` | 放弃后返回最新订单。已关单可重试，已付款返回 409 ORDER_ALREADY_PAID |
| POST `/api/payments/callbacks/mock` | X-Mock-Signature 验签；JSON 包含 paymentNo、channelTxnId、amountCents、paidAt。成功返回 200。签名错 401，格式或金额错 400，支付不存在 404 |
| POST `/api/mock-channel/payments/{paymentNo}/succeed` | dev、test、bench 的模拟收银台，202 返回渠道流水号。可传 delayMs、arriveAtMs、repeat、force |
| GET `/api/admin/drops/{id}/orders` | ADMIN，订单按状态计数，退款 pending/succeeded/stuck 计数，附支付及退款记录的分页列表。支持 status、page、size |
| GET `/api/admin/drops/{id}/backfill` | ADMIN，发单与递补截止时间、死信数、各桶游标与名额轮次。slots 每项从 slotNo 起连续 slotCount 个名额，共用该项的轮次和状态。初始连续空位合为一项，released 是名额总数。尚未发单返回 404 ORDERS_NOT_ISSUED |
| POST `/api/admin/outbox/{id}/replay` | ADMIN，重新发送递补消息并等待确认，成功返回 204 |

## 先到先得

公开 GET `/api/drops/{dropId}/fcfs` 返回 serverTime、场次阶段及款式。本人 POST `/api/drops/{dropId}/fcfs/purchases`，传 skuId，200 PURCHASED、202 PROCESSING 均带 orderNo。409 返回 SOLD_OUT、ALREADY_HAS_ORDER 或场次状态。503 的 Retry-After 以秒计。GET 同路径前缀下的 `/me` 给出本人 rejected、compensated。

管理员 GET `/api/admin/drops/{id}/fcfs` 查看递补和可售数量，POST `/api/admin/drops/{id}/fcfs-sales` 提交 opensAt、closesAt、restocks、可选 stockBuckets 和 poolPercent。GET `/api/admin/fcfs-sales/{id}` 查看详情，在该路径后 POST `/cancel` 或 `/reconcile` 取消或对账。

## 粉丝客服

| 方法 | 路径 | 行为 |
|---|---|---|
| GET | /api/cs/status | 公开的功能开关 |
| POST、GET | /api/cs/sessions | 新建、列出本人会话 |
| GET | /api/cs/sessions/{sessionNo} | 本人消息、卡片、状态与服务端时间 |
| POST | /api/cs/sessions/{sessionNo}/messages | 传 clientMessageId 和 text。受理后返回 SSE |
| POST | /api/cs/sessions/{sessionNo}/handoff、/close | 转人工可带 reason，关闭后可新建对话 |
| POST | /api/cs/actions/{actionNo}/confirm、/cancel | 本人显式确认或取消待确认单 |
| GET | /api/admin/cs/sessions、/api/admin/cs/sessions/{sessionNo} | 待人工列表及详情，详情包含注册手机号 |
| POST | /api/admin/cs/sessions/{sessionNo}/resolve | 标为人工已处理 |
| GET | /api/admin/cs/agents | 槽位、挂载数、运行轮次、重启情况 |

消息最多 500 字。成功的流发送 turn、delta，可穿插 tool 和 confirm，以 done 收尾。开流前的失败走 JSON。相同 clientMessageId 在本轮落库后重放回答。会话与确认单均按本人授权，其他账号查询返回 404。详情在断流后也可读取已提交的历史。

内部连接器只监听回环地址。/internal/cs/mcp 认证每次挂载的会话令牌，/internal/ai/v1/messages 认证网关内部令牌。bench 的 /internal/bench/ai/cs/runs/{runId}/counters 返回已登记运行的重复命中数。

`get_fcfs_status` 接收正整数 `dropId`，返回与公开 `GET /api/drops/{dropId}/fcfs` 相同的场次和款式信息。客服根据 `sale.phase` 回答是否开卖，根据 `sale.skus[].soldOut` 回答指定款式是否售罄。只有 `serverTime` 时表示当前没有场次。
