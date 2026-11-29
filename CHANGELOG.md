# 版本记录

按功能分的版本，记录每一版加了什么、改了什么。版本号是功能上的里程碑，没有打 git tag；`pom.xml` 和 `web/package.json` 里的版本号还是 `0.1.0-SNAPSHOT` 和 `0.1.0`。

## [未发布]

### 新增

- 开源用的文件：根目录 `LICENSE`（MIT，`Copyright (c) 2026 Hackerismydream`）、`CONTRIBUTING.md`（怎么跑起来、怎么跑测试、提交信息的格式）、`SECURITY.md`（在 GitHub 上用 Security Advisory 私下报告），`.github/ISSUE_TEMPLATE/` 加了功能建议模板和 `config.yml`。README 末尾「版权所有，保留所有权利」改成 MIT。
- 吉祥物：一张会眨眼的像素签，`assets/mascot/` 放 16×16 小图、给站点用的像素数据 `pixel-snippet.ts` 和三张 image_gen 画的大图，过程和瑕疵见 `assets/mascot/README.md`；`scripts/render_mascot.py` 画小图，`scripts/mascot_palette.py` 做大图的缩放和换色。
- `assets/demo/register-flow.gif`：用 `docs/screenshots/` 里 6 张走查截图拼的一次登记的动图，`scripts/make_demo_gif.py` 生成。
- 第三种确认模式 `SYNC_DB`（同步写库），课程第 10、11 章的基线：请求线程里判阶段、判资格后 INSERT 一行，提交了才回 200；一人一签靠 `(drop_id, user_id)` 唯一索引，重复的回「已登记」，换款式 409；截止和受理时间看应用的 `Clock`。不用 Redis 去重，不走 MQ，不回 202。开抽前检查在这个模式下按应用的时钟判截止，管理端面板的提示跟着改；压测脚本多一个模式值。
- 根目录 `Dockerfile`（后端，多阶段构建）和 `web/Dockerfile`（前端，node 构建、nginx 提供静态文件并反代 `/api`）。
- `docker-compose.yml` 加了可选的 `full` profile，把后端 `app` 和前端 `web` 也跑在容器里；不带 profile 时的行为不变。
- `Makefile`：`up`、`down`、`full-up`、`test`、`unit-test`、`integration-test`、`run`、`package`、`web-dev`、`web-build`、`web-test`、`bench` 等入口。
- GitHub Actions CI：后端单元测试和集成测试、前端 lint、类型检查、测试和打包、两个镜像的构建。
- pull request 模板和 issue 模板，`.env.example`、`.editorconfig`、`.gitattributes`。
- 文档：`docs/getting-started.md`、`docs/api.md`、`docs/design.md`、`docs/testing.md`、`docs/benchmark.md`、`docs/frontend.md`、`docs/faq.md`。

### 改动

- README 改成项目首页，原来的接口说明、命令走查、设计取舍、测试和压测细节挪进 `docs/`。

## [0.4.0] 管理端和演示前端 - 2026-11-29

### 新增

- 门店管理接口：新建、修改、按 id 查、按名字分页模糊查、停用和启用。门店只停用、不删除，`fd_store` 加了 `enabled` 列。
- 发售管理接口：草稿的新建和修改（发售和款式在一个事务里写）、发布、取消、分页列表、详情。发布和取消都是条件更新，发布前检查时间、截止、款式和名额，发布后预热登记窗口。
- 统一的分页结果；查询参数和路径参数校验失败也回 400 `INVALID_REQUEST`，和请求体校验失败同一种格式。
- 外壳接口 `GET /api/skin`；`/me` 加了 `verifying` 字段，区分核对模式下的处理中和未登记。
- 演示前端 `web/`（React + Vite + Ant Design）：用户端的发售列表、详情和登记、验证码登录、实名、我的登记；管理端的门店、发售、开抽前检查面板。每种登记结果都有对应的说法。
- 前端测试（Vitest）和 Playwright 走查脚本，走查截图放在 `docs/screenshots/`。
- 产品文档：需求分析、库表设计、架构设计。

### 改动

- 管理端的发售列表 `GET /api/admin/drops` 改成分页返回 `{"items":[...],"total":N,"page":1,"size":20}`，之前返回数组。
- 外壳接口加了路径变形的测试，经真实 HTTP 发原样的路径。

## [0.3.0] 压测、切主演练和核对模式 - 2026-11-29

### 新增

- `bench` profile：批量准备压测用户和 token，建发售和提前截止的管理接口。只能和 dev 一起开。
- 压测脚本和结果：两种确认模式各 10 万人登记，并发 50、200、500。
- Redis 切主演练：复制链路加延迟，主轮中途隔离旧主、切到新主，对账「告诉了成功却不在名单里」的人数；另做了「丢位后换款式」的演练和不切主时的 A/B。
- 压测和演练的完整记录 `bench/REPORT.md`。

### 修复

- Redis 切主丢了去重位以后，换款式的提交不再回 200「登记成功」：执行脚本的 Redis 进程换了（切主、重启），这场发售进入核对模式，只按库里的行回答成功；队列排空、过了静置期以后按库重建去重位和首次受理记录，再退出核对模式。

## [0.2.0] 登记链路 v1 - 2026-11-28

### 新增

- 登记接口：Redis Lua 脚本按 Redis 的时钟判登记窗口，用 BitMap 去重，记下首次受理的款式和时间。
- 两种确认模式：`BROKER_CONFIRM`（默认，RabbitMQ 确认收下持久化消息才回成功，确认不到回 202）和 `REDIS_STREAM`（对照组，Lua 返回就算成功）。
- 批量消费写库，唯一索引兜底；坏消息进死信队列。
- 开抽前检查 `GET /api/admin/drops/{id}/draw-readiness`：截止、静置期、队列和 Stream 都排空才算可以开抽。
- `GET /api/drops/{id}/registrations/me`，以数据库为准查自己的登记。
- RabbitMQ 也经 Toxiproxy 连，集成测试覆盖 broker 断开、确认超时、不可路由。

### 改动

- 重发的款式和受理时间以首次受理为准，登记以后换款式回 409 `REGISTRATION_SKU_LOCKED`。
- 重发加冷却：同一个人一个确认超时内最多发一条消息。
- 发消息挪出请求线程：有界线程池，从受理那一刻算截止，连接被 broker 阻塞时直接 202。
- 库整体写不进去时退避重试，已确认的登记不再进死信。

## [0.1.0] 项目基线 - 2026-11-28

### 新增

- Maven 工程：Spring Boot 3.5.16、MyBatis-Plus 3.5.18.1。
- docker compose 开发环境：MySQL、Redis 一主一从、RabbitMQ、Toxiproxy，端口只绑 127.0.0.1。
- 表结构和 dev 种子数据：门店、用户、发售、款式、登记五张表。
- 外壳扩展点：资格规则、名额分桶、履约方式三个接口，潮玩外壳的资格规则（先实名）。
- 短信验证码登录、token、双拦截器、管理接口鉴权。
- 实名绑定：证件号只存 HMAC，一证一号。
