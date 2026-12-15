# 版本记录

按功能分的版本，记录每一版加了什么、改了什么。从 1.0.0 起打 git tag，`pom.xml` 和 `web/package.json` 里的版本号跟着改；0.x 是功能上的里程碑，没有 tag。

## [1.0.0] 第一个公开版本 - 2026-12-15

从登记到提货整条链路做完：实名登记、可复算抽签、中签付款与递补、先到先得、门店核销，加上三处大模型调用（公告核对、代抽帖识别、粉丝客服）和演示前端。还没做的：按时段预约提货、按距离查门店、门店店员角色，见 [docs/requirements.md](docs/requirements.md) 里标「计划中」的条目。

### 球鞋外壳（2026-12-15）

- **后端**：加外壳 `sneaker`，资格规则（先实名）、分桶（每个鞋码一个 SKU）和履约方式和潮玩一样。默认外壳还是 `trendy-toy`。dev 种子数据按当前外壳生成，球鞋外壳下是一场 42 码 2 双、43 码 3 双、每双 699 元的示例发售，和课程里的例子一致。
- **前端**：加 `web/src/skins/sneaker.ts`。用户端原来写死的「款式」改为取外壳的 `skuNoun`，潮玩外壳下显示的文字不变。外壳可以带商品图（`art.photos`），球鞋的发售封面用 4 张生成的鞋图，潮玩的封面不变。
- **示例数据**：加 `make demo-data`（`scripts/demo_data.py`），全部走接口，造出登记中、未开始、已开奖三场发售。
- **README**：改成从球鞋店讲起，加简历写法、课程入口和新截图；删掉 `assets/demo/` 下三张旧的潮玩预览图。

### 吉祥物换成扭蛋机（2026-12-14）

- **吉祥物**：从 12-01 定的签换成扭蛋机，和主站 FairDrop 书封上的扭蛋机是同一个角色。`scripts/render_mascot.py` 换了格子和色板（七个字母，和主站 `pixel.ts` 同名同色），重新生成 `sprite.png`、`sprite-blink.png`、`pixel-snippet.ts`；`mascot.svg`、`mark.svg`、`hero.svg` 按原来的办法手写重画，`mascot.png` 重新导出。为什么换、为什么罩子和机身一样宽，见 `assets/mascot/README.md`。
- **前端**：`web/public/favicon.svg` 换成新的 `mark.svg`；潮玩外壳的封面图形（`trendy-toy.ts` 的 `art.mark`）重画成扭蛋机，四种图形色改成玻璃、机身、玫红球和描边。图形颜色除了取外壳的四种颜色，现在也能直接写 `#rrggbb`，蓝球、金色胶囊和高光用的就是固定颜色。`docs/screenshots/` 和 `assets/demo/` 里的截图还没重拍，封面上还是签。

### 文档清理、新吉祥物和新配色（2026-12-01）

- **文档**：删掉第四版计划已经砍掉或并入别的模块的旧说明（ids、payment-core、backfill、ai-post、antiscalper、shard-*、concert-*、campus-*、旧的 cache 和 pickup）、旧计划 `_plan.md`、11-29 的交接和旧流程脚本；`_plan.md` 里仍然有效的取数规矩搬进 plan-v4 第五节。requirements、database、architecture 的状态和代码对齐，演唱会、校园外壳和分库分表的设计正文删掉、改写成「不做」，包依赖图按 `import` 重画。
- **吉祥物**：`assets/mascot/` 下 `image_gen` 画的三张大图换成手写的 SVG（`mascot.svg`、`mark.svg`、`hero.svg`），16×16 像素小图不变。
- **前端**：潮玩外壳从紫粉渐变改成「暖纸上的票根」：暖白底、墨色字、玫红主色；发售卡片和横幅做成票的样子，封面和品牌标换成吉祥物，数字和哈希统一用等宽字体。只改了外壳 token、`SkinMark` 和样式，文案、路由、role 和 aria 不变。`docs/screenshots/` 还没重拍。
- **README** 重写：头图、亮点、新界面预览、新架构图；「计划中」去掉已经砍掉的几项。

### 先到先得

新增发售场次、库存分桶、异步建单、关单退库存、故障核对和用户及管理员页面。数据库迁移为 0005。

### 粉丝客服

新增基于 dsh 的客服对话、本人订单查询、放弃确认卡片和站外人工处理。Messages 中继经网关计费，支持会话恢复、dev 桩和独立冻结集。

### ai-rule 发售公告校验

管理端可创建公告版本、校验、申请和批准放行。发布事务保存公告及放行记录的哈希，并追加第 0 轮公告锚定行。dev、bench 和测试默认允许无公告发布。已有数据库运行 `make db-migrate`。

### ai-moderation 帖子审核与线索复核后端

实名发帖和评论接入异步审核。新增人审、统计、回流导出与线索复核接口，冻结前检查读取当前证据和剔除名单。旧库执行 0008 迁移。提供帖子评测和五段桩演练脚本。

### draw-web 抽签公示和开抽控制台

发售详情与公示页展示承诺、信标、公开名单、日志和复算命令。用户可查本人编号、中签和候补位次。管理员可编辑冻结前的剔除名单、手动冻结，或填写公开原因取消发售。

### 中签支付与递补

v2 快照固定价格，支持模拟付款、主动查询、退款、主动放弃、到期关单和候补按名次接力。新增支付边界演练与七项对账。

用户端可查看订单、在开发收银台模拟付款或确认放弃。管理端可录入款式价格，查看订单流水、递补轮次和已释放名额区间。

### dep-timeouts 前端：服务繁忙（503 加 Retry-After）

- 前端只按「503 带 `Retry-After`」认「过一会儿可以再试」，不看 `code`；不带 `Retry-After` 的 503 当一般错误。只有 401 才清登录态。
- 查询只对 503 带 `Retry-After` 和网络错误自动重试，最多两次，间隔按 `Retry-After`（最多 10 秒）。500 和不带 `Retry-After` 的 503 不再重试。写操作照旧不自动重试。
- 登记回 503 带 `Retry-After`：按钮倒计时以后用第一次提交的款式自动再交一次，每次点击只自动一次，从点击到本轮请求结束锁住款式和按钮，离开本场发售取消待发重试，从浏览器后退缓存返回也要重新点击。自动重试拿到 202 的，过了重发冷却（3 秒）还是处理中就提示按原来的款式再交；拿到 409 已截止的，写「刚才那次没有确认成功，登记已截止」。202 之后查「我的登记」遇到 503 或者名单仍在核对时接着查。
- 取当前用户（`/api/users/me`）出错不再当成「不是管理员」「没实名」：管理端、用户端页头、实名页显示「服务繁忙，稍后再试」和「重试」。
- 登录回 503 不自动重试，提示「服务繁忙，请稍后再点登录；提示验证码失效的话，再重新获取验证码」。
- 前端测试从 60 个变成 99 个。说明见 `docs/frontend.md`「服务繁忙（503）」。

### 依赖超时与登记重试

Redis 暂时不可用、MySQL 无法取连接时回 503 `SERVICE_BUSY` 并给出一秒重试提示。查不到身份时公开页可匿名访问，受保护接口保留登录态。登记压测核对补登后每人的记录，把 503 和其他错误分开统计。MVC 异步超时单列 `ASYNC_TIMEOUT`。

### draw-api 公共信标与本人结果

dev 发布使用 drand quicknet；本人结果和登记列表给出匿名编号、结果及候补位置。公告锚定、承诺与取消共用日志链。承诺后取消保留公示和两份名单。旧库执行 `make db-migrate`，浏览器走查用 `make run-e2e`。

### draw-core 可复算抽签后端

发布时固定轮次和配置，截止后冻结并承诺匿名名单。FixedBeacon 到点后按款式排出中签和完整候补，结果公布后可用 Python 标准库复算四个文件及承诺日志。新增表与 API 见 database.md 第 4.2 节与 api.md「抽签公示与管理」。旧库执行 `make db-migrate`。requirements.md 第 4.4 节、architecture.md 第 7.2 节标题去掉了“计划中”，database.md 第 4.2 节把原来三个单表小节汇入六表对照表。课程目录没有引用这些旧锚点。

抽签压测已接入窗口第二段。三个固定种子分别启动应用，记录数据库取种到公布的用时范围。独立复算、四类篡改和提前观察承诺的证据随每次运行保存。

### bench-scaffold 统一压测窗口

- `bench/window.sh` 编排三轮模式对照、A/A、MySQL 半核对照和 Redis 切主演练。每次记录运行条件、逐人对账及成本，完成的配对可以续跑。
- `bench/summarize.py --window <名字>` 从结果文件生成带字段来源的指标索引。旧报告保留当时的构建和数字。
- 准备压测只重建压测库，开发库迁移由 `make db-migrate` 显式执行。

### ai-gateway 模型调用网关

新增结构化调用与独立守卫接口，按请求预留和结算预算，按功能熔断、限并发。迁移 `0006-ai-gateway.sql` 建立调用记录与每日预算两张表。管理员可以查可用性、分页记录、单条详情和时间段统计。bench profile 提供桩探针和六段演练。

### walkfix：走查问题修复和公共基础

开工时在 main 上实跑的测试数（基线）：后端 `make test` 215 个，前端 `make web-test` 56 个。做完以后：后端 226 个（单元 53、集成 173），另有 2 个 slow 测试默认不跑；前端 60 个。

新增：

- **数据库迁移**：`db/migrations/NNNN-<模块 id>.sql` 和 `make db-migrate`，对 `fairdrop`、`fairdrop_bench` 按文件名顺序执行全部迁移，每个文件都能重复执行（`0000-helpers.sql` 里是查 `information_schema` 再改的几个存储过程）。`schema.sql` 仍然是最终形态。`bench/prepare.sh` 开头先跑迁移。`bench/check-migrations.sh` 按 git 里旧版的 `schema.sql` 建临时库、跑两遍迁移，和按当前 `schema.sql` 新建的库逐表比 `SHOW CREATE TABLE`。第一个迁移 `0001-walkfix.sql` 给 `fd_registration` 加索引 `idx_registration_user (user_id, created_at)`，并把 `accepted_at` 的列注释从「受理时间（服务端时钟）」改成按确认模式分开写（`BROKER_CONFIRM`、`REDIS_STREAM` 取 Redis 的 `TIME`，`SYNC_DB` 取应用的 `Clock`）。约定见 `docs/database.md` 第 1 节。
- **compose 锁**：`$HOME/.cache/fairdrop-compose.lock`（一个目录，里面记持有进程的 pid 和启动时刻、命令、拿锁时间；先在临时目录里写好，再用 `rename(2)` 改名成锁目录），每 10 秒再试、最多等 30 分钟，持有进程不在了自动清掉。`make test`、`make integration-test`、`make test-slow`、`make e2e`、`bench/app.sh start` 和 bench 下动 compose 的脚本都先拿锁。`make lock-shell` 打开一个拿着锁的子 shell；`bench/with-compose-lock.sh <命令>` 拿着锁跑一条命令。见 `docs/testing.md` 的「compose 锁」。
- **compose 在起容器的那个目录里执行**：`make up`、`down`、`full-up` 和 bench 脚本先找到正在跑的容器是从哪个目录起的（容器的 compose 标签），在那里执行 compose。从 git worktree 里调也不会换掉挂载路径、重建容器。
- **`GET /api/users/me/registrations`**：「我的登记」列表，只有库里的行，落库时间新的在前，`{items, page, size, hasMore}`，没有总数；固定三条 SQL、不发 COUNT。见 `docs/api.md` 的「我的登记列表」。
- **重启豁免**：开关 `fairdrop.registration.verify.restart-exemption`（代码里默认 `false`，`application.yml` 里是 `true`）。打开时，执行脚本的 Redis 进程换了，但它是重启出来的、没当过从节点，而且发售在它启动之后才开放，就不进核对模式。依据是 `bench/redis-identity.sh` 的实测（`bench/results/redis-identity/result.txt`），写在 `docs/design.md`「切主之后：核对模式」。
- **slow 测试**：`@Tag("slow")`，surefire 默认排除，`make test-slow` 单独跑。现在两个：真的重启 Redis 主节点、真的把从节点提升成主。
- `TestStateReset`（原来的 `RegistrationStateReset`）按前缀列表清 Redis db 1，另把 Toxiproxy 的 `redis-app` 恢复成启用、指向 `redis-master`；单元测试 `TestDropTablesTest` 检查 `test-drop-tables.sql` 和 `schema.sql` 的表对得上、删表顺序和建表顺序相反。
- 演练冒烟：`bench/drill.sh BROKER_CONFIRM 1000 5 200 30000 local-smoke --sku-switch`，结果在 `bench/results/local-*`，不进 git；脚本最后检查切主落在主轮当中、没有丢人、没有款式对不上、进过核对模式，写进 `checks.txt`，没过退出码非 0。

行为变化：

- **Redis 重启以后，重启后才开放的发售不进核对模式**（前提是开关打开，默认打开）。重启前窗口已经开着的发售照旧进；已截止、未开放的本来就不受影响；从节点被提升成主时照旧全部进。
- **换款式的 409 点名款式**：`detail` 从「你在这场发售已经选了款式 1，……」改成「你在这场发售已经选了「晴空·常规款」，登记后不能更换；登记状态请查看「我的登记」」，Problem Details 多了扩展字段 `skuId`、`skuName`（加法，旧字段不变）。三种确认模式都一样；核对模式下库里还没有行的分支照旧不点名、不带这两个字段。前端登记面板直接用 `skuName` 显示，不再为这个去查 `/me`。
- **请求体读不出来时回 400 `INVALID_REQUEST_BODY`**：以前不是合法 JSON、字段类型不对（`"skuId":"abc"`）时 400 没有 `code`；现在带 `code`，`detail` 是「请求体格式不对：不是合法的 JSON，或者字段的类型不对」。
- **`"skuId":1.5` 回 400 `INVALID_REQUEST_BODY`**：以前 Jackson 把它截成 1，照常登记。关掉了 `spring.jackson.deserialization.accept-float-as-int`，所有接口的整数字段都一样。
- **实名 HMAC 密钥只从环境变量读**：`application-dev.yml` 里不再写死 `fairdrop.real-name.pepper`。`make run`、`make full-up`、`bench/app.sh` 没设 `FAIRDROP_REAL_NAME_PEPPER` 时带上 `.env.example` 里的演示值（和以前写死的值一样）；直接 `mvn spring-boot:run` 要先 `export`，没设就启动失败并说明怎么设。
- 前端「我的登记」页的主体改成上面的列表，「加载更多」翻页，已取消的标出来；上方是登记中的发售里还在处理、在核对的。账号卡片的「已登记」是已加载的条数，后面还有时写成「20+」。
- 每次登记查款式改成一次查出这场发售的全部款式（判款式属于这场发售，也给 409 取名字），原来是按主键查一个款式。
- 代码注释里的开发进度用语（「后续章节」「这一批」「这一版」、章号）改成直接描述代码在做什么。
- 三处和代码对不上的注释按代码改了：`RegistrationController` 的「请求线程发完消息就归还给 Tomcat」（请求线程只把发送交给发送线程池）；`RabbitQueueProbe` 的「默认配置下管理 API 最长约 5 秒还显示 0」（默认配置 4.23–9.27 秒，约 5 秒是设了 `collect_statistics_interval = 1000` 以后的数）；`schema.sql` 里 `accepted_at` 的注释和列注释（按确认模式分开写）。

给课程会话：

- **起 compose、起 dev 应用、跑测试、重启 Redis、切主之前先拿 compose 锁**：`make lock-shell` 打开一个拿着锁的子 shell，在里面做，`exit` 放锁。`make test` 这类入口自己会拿；锁被占着时会打印谁拿着、每 10 秒再试。
- **已有的开发库要跑一次 `make db-migrate`**，`fd_registration` 才有新索引和新的 `accepted_at` 列注释。第 04 章讲 `fd_registration` 的索引时，要知道多了 `idx_registration_user (user_id, created_at)`。
- **第 12 章**里「Redis 正常重启时 run_id 也会变，也会进核对模式，这时其实没有丢数据，只是白白多付一次代价」（3.7 节末尾）要改：开关打开时，重启后才开放的发售不进，重启前已经开着的照旧进（实测分不清正常关机和崩溃）。3.7 节摘的 `register.lua` 那一段（`-- 对照组保持原版做法…` 开头）变了：`run_id` 不同时多了重启豁免的分支，`window[3]` 为空那一行的注释改成「窗口里没有 runId（加进程身份之前预热的窗口）：认下当前这个」（提交「注释：去掉开发进度用语，改成直接描述代码在做什么」，rebase 到 6b884a3 之后是 `51d0492`，合并前再 rebase 的话以提交说明为准）。 `restartedBeforeOpening` 上面的注释多了三行（豁免的前提：旧进程在当前进程启动之前就停了；从备份提前起好的备用实例切过去也会被豁免，这种拓扑要关开关），摘的那一段内容没变、行号往后挪了三行。
- 第 02、03 章贴的 409 响应体，`detail` 现在写款式名，多了 `skuId`、`skuName`。第 02 章摘的 `application-dev.yml` 里没有 `fairdrop.real-name.pepper` 了；第 09 章讲「HMAC 密钥只从环境变量读」时，参考项目现在也做到了。第 06 章写到的「类型不对的 400 没有 code」「`1.5` 被截成 1」已经改了。
- 文档没有改已有的标题，只加了新标题：`docs/api.md` 的「换款式的 409」「我的登记列表」，`docs/frontend.md` 的「我的登记」，`docs/testing.md` 的「slow 测试」「compose 锁」。grep 过 `course/` 里指向 `docs/` 的链接，没有受影响的。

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
