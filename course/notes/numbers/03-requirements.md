# 第 03 章「需求分析」的输出出处和写法上的取舍

这份是写作用的过程材料，读者不看。章在 [../../chapters/03-requirements.md](../../chapters/03-requirements.md)。

机器和软件同第 02 章（[02-setup.md](02-setup.md)）。参考项目是 main 的 `4c1275f`（`src/` 最后一次改动是 `72f0d59`），dev profile，确认模式是默认的 BROKER_CONFIRM。应用端口用的是 18081，章里写成 8080。

## 输出出处

| 章里哪一节 | 输出 | 怎么跑的 |
|---|---|---|
| 一、三 | 200 次并发登记：1 个 REGISTERED、155 个 ALREADY_REGISTERED、44 个 PROCESSING | 2026-11-29 13:54，手机号 13900030002，user id 19，证件号 310115200003030029（按 GB 11643 算的校验位），1 号种子发售、款式 1。命令和章里一字不差，只有端口不同 |
| 三 | 「作者另跑了一次是 1、173、26」 | 13:51，手机号 13900030001，user id 18。那一次的命令多记了 HTTP 状态码（`curl -w " HTTP%{http_code}"`，经 `sh -c`），状态码是 174 个 200、26 个 202；响应体里的 status 是 1 个 REGISTERED、173 个 ALREADY_REGISTERED、26 个 PROCESSING。两次库里都是 1 行 |
| 三 | `SELECT COUNT(*)` 是 1，带 MySQL 的密码警告 | 14:03 用 `docker exec fairdrop-mysql-1 ...` 跑的（第 02 章说后面各章都用这个容器名）。`docker exec` 不带 `-t` 没有 TTY，mysql 客户端打的是制表符分隔的格式，和读者在终端里看到的一样；换成 `docker compose exec` 会分配 TTY，打出来是带边框的表格 |
| 三 | 「我的登记」REGISTERED、换款式 409 | 13:55 前后，同一个用户 |
| 三 | 开抽前检查 ready=false，「还差 163 小时 2 分」 | 13:57，管理员 13800000000。中间几段用 `...` 省掉了，章里写明了 |
| 三 | 再发布一次 1 号发售回 409 DROP_NOT_DRAFT | 13:57，发布是带状态条件的更新，失败不改库 |
| 4.5 | 400 ID_NUMBER_INVALID「证件号格式或校验位不正确」 | 没有真跑，照 `UserService` 里的原文写的 |

PROCESSING 为什么出现：重复的请求到达时，Redis 里的去重位已经在、库里还没有这一行、又在冷却期里，就回 202 不重发（`docs/requirements.md` 4.2 节的图）。章里只说「到达时第一次登记还没写进库」，没讲去重位和冷却期，那是第 12 章的内容。

## 别处来的数字

- 「一组 26 场的演唱会，登记总数 4,956,164」：`docs/requirements.md` 1.3 节引的香港01 报道，章里带了链接，也照原文写了「看不出每秒有多少」。
- 「登记期一般开一两个小时」：`docs/requirements.md` 5.1 节的说法，没有出处，章里和图里都只当一般情况写。
- 2.1 节的「1000 件、10 万人」是举例，章里写了「比如」。

## 和 docs/requirements.md 不一样的地方

- 故事 1 的第二条验收条件，`docs/requirements.md` 写的是「拿到 200 时，这条登记已经被 broker 确认收下」，这是做法；章里改成了「告诉了用户登记成功，这条登记就一定会出现在名单里」，用什么做到留给第 05、10、12 章。第 10 章的基线是 SYNC_DB，第 12 章才换成 broker 确认。
- 需求清单里的「已实现／计划中」说的是参考项目，章里只在组件和「跑起来验证」里用，读者自己的需求文档不分这两种。
- 非功能需求的表把 `docs/requirements.md` 5.2 到 5.4 节合在一起，每行加了「怎么验」和章号；「怎么保证」那一列（BitMap、Redis TIME、broker 确认）没有搬。
- 「截止点只有一个」怎么验，照 `RegistrationIntegrationTest.afterDeadline_registrationIsRejected_evenForSomeoneAlreadyRegistered` 的做法写（建一场 3 秒后截止的发售）。
- 「待定」的几条（候补深度、递补截止时间等）没有写进章里。

## 没验的

故事 4 的草稿、并发发布两条要新建发售，会改共用库里发售的 id，没有跑；「截止以后一律拒绝」要等截止，也没有跑。章里写了它们在第 07、12 章验。
