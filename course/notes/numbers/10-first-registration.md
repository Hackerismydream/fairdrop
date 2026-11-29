# 第 10 章「第一版登记」的数字出处和实际跑的命令

这份是写作用的过程材料，读者不看。章在 [../../chapters/10-first-registration.md](../../chapters/10-first-registration.md)。

## 怎么跑的

- 2026-11-29。章里绝大多数请求是在照读者工程搭的小工程 reader10 上跑的（端口 18084）。reader10 是第 09 章的 reader09 加上这一章正文让读者写的全部内容：`BizException.forbidden`、`Registration`、只有 `findOne` 的 `RegistrationMapper`、`RegistrationStatus`、`SyncDbRegistrationService`、没有 `@Conditional` 那一行的 `SyncDbRegistrationController`，以及从参考项目复制的 `SyncDbRegistrationServiceTest`。在临时目录里，不进仓库。实名密钥照第 09 章的办法，每次启动用 `openssl rand -base64 48` 现生成，只放在启动它的那个子 shell 的环境变量里。
- 参考项目用当时的 main 打成 jar，`java -jar ... --spring.profiles.active=dev --server.port=18082 --fairdrop.registration.ack-mode=SYNC_DB` 启动，同样的请求跑了一遍（46 到 49 号），结果和 reader10 一样，只有用户 id、受理时间不同。2.8 节的 `draw-readiness` 是在这个实例上查的。4.2 节两种 `mvn spring-boot:run` 写法是在参考项目源码上用 18083 端口各起了一次。
- 中间件是几个 worker 共用的那一套 compose，不是我起的，没有重建、没有重启、没有清库。
- 章里的命令写成读者工程的样子（8080 端口），请求体和响应一字没改。日志贴出来时去掉了每行开头的时间、进程号、线程名和类名；线程名里带着实际的端口 18084，正文只说「名字形如 `http-nio-8080-exec-8`」。
- 手机号都用 `1391010` 开头，和别的章、别的 worker 的数据分开。证件号都是 `11010520001010` 开头、按 GB 11643 算出校验位的示例号码。
- 发售 11 到 17 号是这一章用管理接口建的，标题都以「【10】」开头：11 号是 2026-12-24 开始登记的潮玩发售（款式 14 号），12 到 16 号是截止演示，17 号建好以后改成了 `DRAWN`。

## 用到的手机号和用户

| 手机号 | 用户 | 用在哪 |
|---|---|---|
| 13910100001 | 46 | 参考项目（18082）上的整条流程：没实名 403、实名、登记、我的登记、再登记、换款式、别的发售的款式、2 号 409、3 号 404、11 号 409、不传款式、款式传字符串 |
| 13910100002 | 47 | 参考项目上同一个账号同时发 10 个登记，按状态码数：`10 200`，库里 1 行 |
| 13910100003 | 48 | 参考项目上，没实名的账号登记已截止的 2 号，回 403 |
| 13910100004 | 49 | 参考项目上同一个账号同时发 10 个登记，按响应体的 `status` 数：9 个 `ALREADY_REGISTERED`、1 个 `REGISTERED`，库里 1 行 |
| 13910100101 到 13910100140 | 50 到 89 | 截止演示（下面单列）；80 号登记 17 号（`DRAWN`）回 409；81 号在 17 号改成 `DRAWN` 之前登记过一次；83 到 88 号是 4.1 节的错误写法；89 号是 4.2 节 `-D` 写错时的那次登记 |
| 13910100201 | 90 | reader10 上的整条流程（第一节、2.4 到 2.8 节、第三节），2.6 节两次重复登记的 SQL 日志 |
| 13910100202 | 91 | reader10 上同一个账号同时发 10 个登记（2 号款式），按 `status` 数：9 个 `ALREADY_REGISTERED`、1 个 `REGISTERED`，库里 1 行（49 号） |
| 13910100203 | 92 | reader10 上，没实名时登记已截止的 2 号回 403（2.3 节的 predict）；实名以后用正文那条 `seq 1 10 \| xargs` 命令同时发 10 个登记（2.6 节），库里 1 行（105 号） |

## 数字出处

| 数字 | 章里哪一节 | 出处 |
|---|---|---|
| 90 号的响应：403、实名 200、`REGISTERED`、`acceptedAt` 2026-11-29T15:09:11.544、我的登记、`ALREADY_REGISTERED` | 一；2.7；第三节 | reader10，90 号依次发的请求；实名用的姓名是「周九」、证件号 `110105200010100056` |
| 库里 46 号那一行，`created_at` 15:09:11.629 | 2.5 | `docker exec fairdrop-mysql-1 mysql ... -e "SELECT ... WHERE drop_id = 1 AND user_id = 90"` |
| `CAST('2026-12-01 11:59:59.9996' AS DATETIME(3))` 是 12:00:00.000，`.9994` 是 11:59:59.999 | 2.4；图 `10-truncate-millis` | 正文那条命令原样跑的输出。另外用临时表 INSERT `'2026-12-01 11:59:59.999600'` 也存成了 12:00:00.000。当时的 `sql_mode` 是 `ONLY_FULL_GROUP_BY,STRICT_TRANS_TABLES,NO_ZERO_IN_DATE,NO_ZERO_DATE,ERROR_FOR_DIVISION_BY_ZERO,NO_ENGINE_SUBSTITUTION`，没有 `TIME_TRUNCATE_FRACTIONAL` |
| 2 号 409 `REGISTRATION_CLOSED`、11 号 409 `REGISTRATION_NOT_OPEN`、3 号 404、99999 号 404 | 2.4；第三节第 7 步 | 90 号在 reader10 上；2 号带的是它自己的款式，所以能走到判登记期 |
| predict：没实名的账号登记已截止的发售回 403 | 2.3 | reader10 上 92 号（实名之前）登记 2 号；参考项目上 48 号同样回 403 |
| 重复登记的 SQL：INSERT 后面没有 `Updates`，接着一条 SELECT | 2.6 | reader10 另起一个实例（18085），`mvn spring-boot:run "-Dspring-boot.run.arguments=--server.port=18085 --logging.level.com.fairdrop.registration=debug --logging.level.com.fairdrop.drop=debug --logging.level.com.fairdrop.user=debug"`，90 号再登记一次 1 号款式。这次也验证了 `spring-boot.run.arguments` 里几个参数用空格分开可以；正文的命令去掉了端口那一个 |
| 换款式 409 `REGISTRATION_SKU_LOCKED`，提示里是「款式 1」 | 2.6；第三节第 5 步 | 90 号登记 2 号款式 |
| 10 个并发：9 个 `ALREADY_REGISTERED`、1 个 `REGISTERED`，库里 1 行 | 2.6 的 predict 和命令输出；三、第 8 步；五、第一问 | 92 号，正文那条命令原样跑（端口 18084）。91 号、49 号各跑过一次，结果一样；47 号按状态码数是 `10 200` |
| 不传款式、款式传 0 的两个 400 | 2.8 | 90 号 |
| `"skuId":"abc"` 回 400 `Failed to read request` | 2.8 | 90 号；参考项目上 46 号也一样 |
| `"ackMode":"SYNC_DB"` | 2.8 | 参考项目 18082，管理员（1 号，`13800000000`）的 token 查 `/api/admin/drops/1/draw-readiness`，用 `grep -o` 取出那一段 |
| 12 个用例都通过 | 2.9；第三节第 10 步 | reader10 上 `mvn test -Dtest=SyncDbRegistrationServiceTest`；正文贴的是最后几行，去掉了耗时和时间 |
| 一次成功登记的 12 行 SQL 日志 | 2.10 | 截止演示里 62 号那一次（reader10，16 号发售），线程名全是同一个 |
| 截止演示：收下的最后三条 60、61、62 号，`accepted_at` 都在 15:11:00 之前、`created_at` 都在之后 | 2.10；图 `10-clock-gap`；五、第五问 | 16 号发售，15:11:00.000 截止。用 50 到 89 号的 token，在一个保持连接的 HTTP 连接上一个接一个地发（不并发），从截止前 0.6 秒开始，每个间隔 20 毫秒，发到截止以后。50 到 62 号收下，63 到 89 号回 409。正文只贴了 `ORDER BY accepted_at DESC LIMIT 3` 的三行，没有写收下了几个、每个用了多久 |
| MySQL 的时钟比应用快 91 到 96 毫秒 | 2.10；图 `10-clock-gap`；五、第五问 | 16 号收下的 13 条，每条拿 `created_at` 减去日志里这条 INSERT 的 `Parameters` 那一行和 `Updates: 1` 那一行的时间（应用的时钟，毫秒），得到一个区间；13 个区间的交集是 91 到 96 毫秒。机器是 Apple M1 Pro 的笔记本，应用直接跑在 macOS 上，MySQL 跑在 Colima 的虚拟机里（`colima status`：macOS Virtualization.Framework，aarch64，runtime docker；`docker context ls` 当前是 colima）。参考项目上同样跑过一次（15 号发售，15:07:00 截止，59 到 62 号 `created_at` 在截止后），交集是 89 到 94 毫秒。这个差会慢慢变：更早一点的 90 号那一行，两列只差 85 毫秒 |
| 两个 `Clock.fixed` 当成两台实例：差 1 毫秒判的结果不一样 | 2.10 | 参考项目的 `oneMillisecondBeforeClosing_isAccepted_andThatInstantIsTheAcceptedTime` 和 `closingInstantAndLater_are409Closed_andNothingIsWritten` 两个用例，reader10 上跑通过 |
| 4.1：先查再插、不接重复键，六次里 500 的个数 8、0、2、9、2、1，库里每次 1 行 | 4.1；五、第一问 | reader10-wrong（reader10 的 `register` 改成先 `findOne`，查到就回已登记，查不到再 `insert`，不 catch），83 到 88 号各一次，同一个账号同时发 10 个。500 的响应体和日志是 88 号那次的 |
| 4.2：`-Dfairdrop.registration.ack-mode=SYNC_DB` 时还是 `BROKER_CONFIRM`，我的登记是 PROCESSING | 4.2 | 参考项目源码 `mvn spring-boot:run -Dfairdrop.registration.ack-mode=SYNC_DB`（18083），89 号登记回 `REGISTERED`，马上查是 `PROCESSING`；换成 `-Dspring-boot.run.arguments=--fairdrop.registration.ack-mode=SYNC_DB` 以后 `draw-readiness` 的 `ackMode` 是 `SYNC_DB` |
| 4.3：`"status":"DRAWN","phase":"CLOSED"` | 4.3 | 17 号（截止 2026-11-30 15:14），先让 81 号登记一次，再用 `UPDATE fd_drop SET status = 'DRAWN' WHERE id = 17` 改成已抽签；80 号登记回 409 `REGISTRATION_CLOSED`。正文的 `grep -o` 是在 reader10 上原样跑的 |
| 4.4：去掉 `truncatedTo` 以后 `acceptedTime_isCutToMilliseconds...` 失败，`expected: 2026-12-01T11:59:59.999`、`but was: 2026-12-01T11:59:59.999999999` | 4.4 | reader10 复制一份、删掉 `.truncatedTo(ChronoUnit.MILLIS)`，跑同一个测试类：12 个里 1 个失败 |

## 没有写进章里的

- 截止演示前两次（12、13 号）是 40 个线程同时等到同一刻再发，应用一下子收到 40 个请求，处理到它们的时候已经过了截止，全部 409。这两次说明的是并发下的排队，和这一章要讲的现象无关，也会带出延迟，没有用。14 号那次连接闲置太久被重置，作废。
- `"skuId":1.5` 会被当成 1 号款式（Jackson 默认把小数截成整数），回的是正常的登记结果。不是这一章的内容，报告里提了。
- 请求从发出到收到响应用了多久、每秒能处理多少个，章里都没有写，留给第 11 章统一压测。

## 组件里的数据

`widgets/10-registration-flow.html` 里的用户 id（90、92）、发售和款式、受理时间（15:09:11.544、15:27:47.632、15:24:34.452）、行号（46、105）和响应，都取自上面 reader10 的真实输出。「同一个人同时登记」那条路的响应框是 2.6 节那条命令的输出，甲、乙两个请求各自的响应没有单独记，组件里没有写；换款式和截止以后那两次没有记下受理时间，组件里不写具体时刻。
