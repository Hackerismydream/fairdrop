# walkfix 改了什么（给写课程的 section 看）

walkfix 是这一轮构建的第一个模块：走查发现的问题修复，加上后面模块要用的公共基础。合进 main 的提交见 `git log --grep walkfix` 和下面「提交」一节。

## 表

- `fd_registration` 加了索引 `idx_registration_user (user_id, created_at)`。schema.sql 里写在最后一个 key；迁移文件是 `db/migrations/0001-walkfix.sql`。
- 新加 `db/migrations/0000-helpers.sql`，建一组 `fd_mig_*` 存储过程，迁移脚本用。
- 没有新表，没有新列。
- `accepted_at` 的列注释按确认模式分开写了（BROKER_CONFIRM、REDIS_STREAM 取 Redis 的 TIME，SYNC_DB 取应用的 Clock），`SHOW CREATE TABLE` 的输出会变。
- 已有的 dev 库要跑一次 `make db-migrate`。

## 接口

- **新接口**：`GET /api/users/me/registrations?page=&size=`
  - 要登录；size 1–50，默认 20；
  - 返回 `{items:[{dropId, dropTitle, dropStatus, phase, skuId, skuName?, acceptedAt}], page, size, hasMore}`，不返回总数；
  - 以库为准，固定 3 条 SQL，不发 COUNT；page、size 不对回 400 `INVALID_REQUEST`。
- **改了**：409 `REGISTRATION_SKU_LOCKED`
  - detail 改成「你在这场发售已经选了「款式名」，登记后不能更换；登记状态请查看「我的登记」」；
  - Problem Details 多了 `skuId`、`skuName` 两个扩展字段；
  - 核对模式下库里没行的那个分支，detail 不变，也不带这两个字段。
- **新错误码**：请求体读不了（不是合法 JSON，或者字段类型不对）回 400 `INVALID_REQUEST_BODY`，detail 是「请求体格式不对：不是合法的 JSON，或者字段的类型不对」。
- **全局行为变化**：`spring.jackson.deserialization.accept-float-as-int=false`。整数字段传小数（比如 `"skuId":1.5`）现在回 400 `INVALID_REQUEST_BODY`，以前会被截成 1。
- 查询参数类型错（`page=abc`）还是 Spring 默认的 400，不带 code，这次没改。

## 行为

- **Redis 重启豁免**（开关 `fairdrop.registration.verify.restart-exemption`，代码里默认 false，`application.yml` 里打开了）：
  - 换了 Redis 进程以后，重启前预热、重启后才开放的发售不再进核对模式；
  - 重启前窗口已经开着的发售照旧进，因为实测里正常重启和崩溃重启在 `INFO` 上分不开；
  - 从节点被提升成主的情况保持原样；
  - 判断条件写在 docs/design.md「一次登记怎么走」里的「切主之后：核对模式」，剩下的缺口写在「已知的不足」。
- `register.lua` 多了一个参数 ARGV[6]（豁免开关），只在内部用。
- 前端「我的登记」页改用新的列表接口；「处理中」只数处理中的。
- 每次登记把这场发售的款式一次查出来，不再按 id 查一个。

## 课程里摘过、这次变了的代码和说法

- **第 12 章 3.7 节**摘的 `register.lua`（从「-- 对照组保持原版做法…」开始）：
  - 第 52 行的注释改成「窗口里没有 runId（加进程身份之前预热的窗口）：认下当前这个」；
  - run_id 对不上的分支多了一条重启豁免的路径；
  - 文件头的注释是新写的。
- **第 12 章 3.7 节末尾**「Redis 正常重启时 run_id 也会变，也会进核对模式…白白多付一次代价」：现在只对重启前窗口已开的发售成立，重启后才开放的不进了。面试追问「Redis 正常重启也会进核对模式吗」照同样的规则答。
- **第 02、03 章**贴的 409 响应（「已经选了款式 1」）：现在写款式名，多了 skuId、skuName。
- **第 06 章**：类型错误的请求体（比如 `"skuId":"abc"`）回 400 `INVALID_REQUEST_BODY`；`"skuId":1.5` 也回 400，不再截断。
- **第 02、09 章**：`application-dev.yml` 里没有 `fairdrop.real-name.pepper` 了，只从环境变量 `FAIRDROP_REAL_NAME_PEPPER` 读。`make run`、`make full-up`、`bench/app.sh` 没设时用 `.env.example` 里的演示值（和以前的值一样）；直接 `mvn spring-boot:run` 要先 export。
- **第 04 章**：`fd_registration` 多了索引 `idx_registration_user`。
- **第 10 章**：「我的登记」页改用列表接口。
- 第 12 章诊断里引过的三处注释按代码改了：RegistrationController（请求线程只把发送交给发送线程池）、RabbitQueueProbe（统计延迟默认 4.23–9.27 秒，collect_statistics_interval=1000 时 4.14–5.33 秒）、schema.sql 的 accepted_at。
- 第 12 章 3.7 节摘的那段 `register.lua` 现在从第 79 行开始；脚本先把 `INFO server` 取一次放进 `server`。
- 注释里去掉了章节号和「后续章节」「这一批」「这一版」这类开发进度用语，改成直接描述代码在做什么。课程里摘的代码注释要照 main 重新核对。

## 公共基础（后面的模块和写课程的 section 都会用到）

- **compose 锁**：跑测试、起应用、跑压测、重启 Redis 之前先拿锁。交互用 `make lock-shell`，脚本用 `bench/with-compose-lock.sh <命令>`。锁是 `~/.cache/fairdrop-compose.lock` 这个目录。
- **数据库迁移**：`make db-migrate`；`bench/check-migrations.sh` 检查全新建库加迁移和现有 schema 一致。
- **测试隔离**：测试基类里的 `RegistrationStateReset` 改名成 `TestStateReset`。

## 测试

- 后端 226 个（53 个单元、173 个集成），以前是 215；另有 `make test-slow` 2 个（真重启主节点、真提升从节点），`make test` 不跑。
- 前端 60 个，以前是 56。
- e2e 走查 1 个，过了。

## 已知的坑

- 别的会话自己手写的 compose 锁（目录里的 started 不是 `ps -o lstart` 的格式）会被 `bench/lib.sh` 当成残留清掉。拿锁一律用 `make lock-shell` 或 `bench/with-compose-lock.sh`，不要自己 mkdir。

- e2e 走查最后会重启 Redis，演练和 slow 测试会重启或 kill 主节点。之后 dev 的种子发售（id 1）下一次登记会进核对模式，要等当前进程受理过一次登记才退出。紧接着再跑 e2e，会在第 07 步失败。前提条件和怎么清掉写在 docs/frontend.md。

## 提交

合进 main 的 6 个提交（main 推到了 60bfecb）：

- 28ff007 注释：去掉开发进度用语，改成直接描述代码在做什么（register.lua 第 52、79 行的注释也在这里改的；CHANGELOG 里写的 51d0492 是变基前的号，以这个为准）
- 054e3d9 公共基础：数据库迁移、compose 锁、compose 在主工作区执行；dev 的实名密钥改为只读环境变量
- a5f4a05 walkfix：重启豁免、我的登记列表、换款式 409 点名款式、请求体 400 带 code
- b354a12 walkfix：「处理中」只数处理中的；记下演练冒烟的结果
- ce498a2 walkfix：重截「我的登记」和换款式的截图；写清走查前要等核对模式退出
- 60bfecb walkfix：compose 锁清残留时不再删掉别人的新锁；三处注释按代码改；写明重启豁免的前提
