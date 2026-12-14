<div align="center">

<img src="assets/mascot/hero.svg" alt="FairDrop：谁都能复算的限量发售后端。吉祥物是一台带笑脸的扭蛋机，旁边写着实名登记、可复算抽签、付款与递补、先到先得四个环节" width="100%">

**FairDrop 是面向潮玩品牌的限量发售平台，后端使用 Spring Boot。**

品牌发布限量款和每款名额，粉丝实名后免费登记想要的款式。截止后冻结入抽名单，用公开随机数排名，粉丝可以自己复算。中签者限时付款，逾期名额按候补排名递补，剩余库存开放抢购。项目使用模拟支付渠道，只有已支付的中签订单可由本人领码到店提货。

本仓库是面向校招生的免费后端课程配套代码，参考黑马点评，从零实现。

[![Java 17+](https://img.shields.io/badge/Java-17%2B-be123c.svg)](pom.xml)
[![Spring Boot 3.5.16](https://img.shields.io/badge/Spring%20Boot-3.5.16-be123c.svg)](pom.xml)
[![MySQL · Redis · RabbitMQ](https://img.shields.io/badge/MySQL%20%C2%B7%20Redis%20%C2%B7%20RabbitMQ-2a2925.svg)](docker-compose.yml)
[![license: MIT](https://img.shields.io/badge/license-MIT-881337.svg)](LICENSE)

[看一眼](#看一眼) · [亮点](#亮点) · [快速开始](#快速开始) · [功能](#功能) · [架构](#架构) · [复算一场抽签](#复算一场抽签) · [压测](#压测和切主演练) · [文档](#文档) · [课程](#课程)

</div>

生产部署参见[免费核心上线与恢复手册](deploy/prod/README.md)。

## 看一眼

<img src="assets/demo/preview-drops.png" alt="用户端：发售列表。顶部是深色横幅，每场发售是一张票：封面上是吉祥物和票号，下面是倒计时和开放、截止时间" width="100%">

| 发售详情（深色模式） | 抽签公示（手机宽度） |
|---|---|
| <img src="assets/demo/preview-detail-dark.png" alt="发售详情页的深色模式：倒计时、三个时间节点、款式选择和抽签公示" width="560"> | <img src="assets/demo/preview-draw-mobile.png" alt="手机宽度下的抽签公示页：随机数、名单哈希和可下载的公示文件" width="240"> |

页面上的发售、门店和用户都是演示数据。完整的走查截图在 [docs/screenshots/](docs/screenshots/)（每张截的是什么见 [docs/frontend.md](docs/frontend.md#走查和截图)）。

## 亮点

- **登记成功的回执。** 正常受理新登记时，RabbitMQ 确认收下持久化消息就回成功，消费者异步写库。确认不到回 202，页面再查登记状态。Redis 切主以后进入核对模式，丢了去重位的人不会再拿到错误的成功。黑马点评秒杀的做法（Lua 里 `XADD`，脚本返回就算成功）保留成对照组 `REDIS_STREAM`，切主演练拿它做对比，见[压测和切主演练](#压测和切主演练)。
- **抽签谁都能复算。** 发布时约定 drand 轮次的选择规则，冻结过晚则按承诺提前量顺延，截止后先冻结名单、公布名单哈希，再取随机数，用 HMAC-SHA256 给冻结入抽名单中的每条登记打分、按款式排名。公示文件附一个只用 Python 标准库的复算脚本，可用已公布材料复算排名并核对材料是否自洽。要发现事后改写，观察者须事先独立留存承诺日志，再用 `--log --log-archive` 比对历史前缀，见[复算一场抽签](#复算一场抽签)。
- **付款和递补不会撞车。** 订单状态只用带当前状态和到期条件的 `UPDATE` 推进；回调按渠道流水号去重；关单和递补事件在同一个本地事务里写进消息表，递补按（名额，轮次）唯一索引幂等；关单以后才到账的钱自动退回。
- **先到先得抢购。** Lua 在同一个库存桶内判开售、去重和预扣名额。新预留须经 RabbitMQ 确认收下消息、应用确认预留状态才回 200 抢购成功。确认未完成时回 202 处理中，两种响应都带单号。桶空时可以跨桶调拨，对账任务按订单补偿 Redis。
- **三处大模型调用走同一个网关。** 发布前核对公告和后台配置是否一致、识别晒单区的代抽引流帖、粉丝客服 Agent（基于 DeepSeek Harness 和 MCP），都经网关按功能限并发和每日预算，超时、熔断以后降级到规则或人工，每次调用记下提示词版本、耗时和成本。
- **测试连真实的中间件。** 集成测试连 compose 起的 MySQL、Redis 和 RabbitMQ，经 Toxiproxy 断开 broker、加延迟、切主，或者把库改成只读，看系统怎么回答。

## 功能

### 已实现

- **登录和鉴权**：短信验证码登录（dev 环境不发短信，验证码放在响应里），token 存在 Redis 里；两个拦截器，默认要求登录，`/api/admin` 下的接口要 ADMIN。
- **实名**：证件号只检查格式和校验位，库里只存 HMAC，一个证件号只能绑一个账号。
- **外壳扩展点**：资格规则、名额分桶、履约方式三个接口。潮玩的资格规则（先实名）已实现，另外两个是骨架。
- **门店管理**：新建、修改、按 id 查、按名字分页模糊查、停用和启用（只停用，不删除）。
- **发售和款式管理**：草稿的新建和修改、发布（条件更新防并发，发布后预热登记窗口）、取消、分页列表、详情。
- **登记链路 v1**：
  - Redis Lua 脚本按 Redis 的时钟判登记窗口，用 BitMap 去重；
  - 正常受理新登记时，等 RabbitMQ 确认收下持久化消息就回成功。确认不到回 202，消费者异步写库。
  - 批量消费写库、死信队列、库写不进去时退避重试；
  - 开抽前检查：截止、过了静置期、队列和 Stream 都排空才算可以开抽；
  - Redis 切主以后进入核对模式，丢了去重位的人换款式不会再拿到错误的「登记成功」。
- **对照组**：黑马点评秒杀的做法（Lua 里 `XADD`，脚本返回就算成功）保留成 `REDIS_STREAM` 模式，压测和切主演练拿它做对比。
- **同步写库**：最朴素的登记（判阶段、判资格、INSERT，唯一索引一人一签，截止看应用的时钟）保留成 `SYNC_DB` 模式，课程第 10、11 章拿它做基线。
- **压测和切主演练**：压测客户端、Toxiproxy 注入复制延迟和切主的脚本、原始结果，都在 `bench/`。
- **可复算抽签**：截止后从登记表排除已人工剔除的用户，冻结入抽名单并公布摘要，取得指定轮次的 drand 随机数并公布排名，提供本人结果、取消记录和 Python 复算脚本。公示页可下载名单并查看承诺日志，登录后入抽者可按匿名编号核对本人的中签或候补名次。
- **中签支付与递补**：按发布快照发单，模拟渠道回调与主动查询共用入账流程。放弃或到期触发候补，关单后到账自动退款。
- **先到先得**按款式分桶、异步确认和建单，支持调拨、补偿与关单退库存。粉丝在发售详情抢购，管理员在场次页查看库存和对账结果。
- **演示前端**：用户端（发售列表、详情和登记、验证码登录、实名、我的登记、我的订单及模拟付款）和管理端（门店、发售、开抽前检查、剔除名单与冻结控制台、订单退款和递补释放明细）。
- **模型调用网关**已实现，按功能限并发和每日预算，记录提示词版本、耗时、四个 token 桶和成本。黄牛帖识别、粉丝客服和公告规则检查均已接入网关。
- **晒单、评论与黄牛线索**后端支持实名发帖、异步审核、人审回流和线索复核。证据撤销会阻止冻结，管理员处理后可以重新开抽。
- **粉丝客服**提供公开规则、本人登记和订单查询、放弃确认卡片及转人工。在宿主机安装 Node.js ≥24.9，从仓库根目录运行 `make cs-agent` 构建插件。`fairdrop.cs.agent.project-dir` 默认指向 `cs-agent`；从其他目录启动后端时，将它设为插件目录的绝对路径。启用 `fairdrop.cs.enabled`、`fairdrop.internal.enabled`、`fairdrop.ai.features.cs-agent.enabled` 并配置网关，宿主机 Java 后端会自动拉起 dsh 子进程。粉丝从右下角进入客服，工作人员在 `/admin/cs` 查看待人工会话。
- **发售规则一致性检查后端**：公告按版本保存，发布前抽取带引文的字段并逐项核对。人工放行需要两位管理员确认，公告从登记期起可用公示日志核对。
- **到店提货**仅限本人已支付的中签订单，支持领码、门店终端核销和重试时读回凭据。
- **发售页缓存**保存每场发售的款式数据，支持发布预热、取消和开奖后失效。

### 计划中

- 门店分时提货（备选）：按门店、日期、时段管理提货名额和改约
- 场景包装：博物馆、马拉松、演唱会、选课这些场景不在核心代码里加机制，课程最后各写一章讲怎么把潮玩的代码包装过去

不做了的：分库分表、限流和资格 token、演唱会和校园两个外壳（2026-11-30 定，理由见 [docs/requirements.md](docs/requirements.md)）。

每一项的需求编号、库表和流程见 [docs/requirements.md](docs/requirements.md)、[docs/database.md](docs/database.md) 和 [docs/architecture.md](docs/architecture.md)，那里每一条都标了「已实现」或「计划中」。

## 快速开始

要装好 JDK 17 以上、Maven 3.9、Docker（带 compose）和 Node 22.12 以上。make 是可选的，每个 target 对应的原始命令见 `make help` 和 [Makefile](Makefile)。

```bash
git clone <仓库地址> fairdrop && cd fairdrop
make up         # 起中间件：MySQL、Redis 主从、RabbitMQ、Toxiproxy，等全部健康后返回
make run        # 启动后端，dev profile，http://127.0.0.1:8080
make web-dev    # 另开一个终端：前端开发服务器 http://127.0.0.1:5173，/api 转发到 8080
```

不装 make 的话：

```bash
docker compose up -d --wait
export FAIRDROP_REAL_NAME_PEPPER=dev-only-pepper-do-not-use-outside-local-machine   # 演示值，make run 会自己带上
mvn spring-boot:run
cd web && npm ci && npm run dev
```

演示账号：管理员 `13800000000`；普通用户用任意一个 170 开头的 11 位号码，第一次登录时自动注册。dev 环境的验证码直接显示在登录页上。

后端和前端也可以都跑在容器里：`make full-up`（即 `docker compose --profile full up -d --build --wait`），然后打开 http://127.0.0.1:8081 。默认 full 后端镜像只包含应用 JAR，未打包客服插件。体验粉丝客服请按上面「已实现」的说明在宿主机构建插件、配置并启动 Java 后端。

从零开始的完整步骤（端口表、种子数据、用 curl 走一遍登录、建发售和登记、起前端）见 [docs/getting-started.md](docs/getting-started.md)，遇到问题见 [docs/faq.md](docs/faq.md)。

## 架构

```mermaid
flowchart TB
    browser["浏览器 → 前端 web/<br/>React + Ant Design"]
    subgraph app["后端 Spring Boot :8080（模块化单体）"]
        direction LR
        reg["registration<br/>登记"] -->|截止后冻结名单| draw["draw<br/>可复算抽签"]
        draw -->|中签和候补| pay["payment<br/>付款与递补"]
        pay -->|剩下的名额| fcfs["fcfs<br/>先到先得"]
        aiuse["announcement · moderation · cs<br/>公告校验 · 黄牛帖识别 · 粉丝客服"] --> ai["ai<br/>模型调用网关"]
    end
    subgraph infra["docker compose"]
        direction LR
        mysql[("MySQL 8.4<br/>名单、订单、支付的事实来源")]
        toxi["Toxiproxy"] --> redis[("Redis 7.4<br/>一主一从")]
        toxi --> mq[("RabbitMQ 4.3")]
    end
    drand(["drand 公开随机数"])
    llm(["模型接口"])
    agent["cs-agent<br/>DeepSeek Harness 插件"]

    browser -->|"/api"| app
    app --> mysql
    app -->|经代理，便于注入故障| toxi
    draw -.-> drand
    ai -.-> llm
    aiuse <-.->|MCP 工具| agent
```

- 名单、订单和支付都以 MySQL 为准。Redis 只负责判窗口、去重和先到先得的实时库存，丢了能从库里核对回来。
- 应用连 Redis 和 RabbitMQ 都经过 Toxiproxy，测试和演练可以在中间断开连接、加延迟、切主。
- 新模块（`ai`、`announcement`、`cs`、`fcfs`、`moderation`、`payment`）按 domain、application、infrastructure、interfaces 四层分包，各带一个 ArchUnit 测试守边界；早期写的 `auth`、`drop`、`registration` 等还是按功能平铺。
- 包之间的依赖图、中间件、外壳扩展点和各条链路的时序图见 [docs/architecture.md](docs/architecture.md)。

## 复算一场抽签

dev（`make run`）发布的发售使用 drand quicknet。断网时已承诺的场次等待原轮次，恢复联网后继续。离线演示可用 `FAIRDROP_DRAW_BEACON=fixed make run`，然后发布新发售。

服务公布结果后执行下列命令。脚本只使用 Python 3 标准库，同时校验名单、承诺日志和每一条名次。将参数 1 换成发售 id。

```sh
python3 tools/draw-verify/verify_draw.py --base-url http://127.0.0.1:8080 --drop 1 --log
```

已公布的发售可复算结果，承诺后取消的发售可核对取消记录。其余状态只有在公示含公告对象时才能运行复算；即使已到 SEEDED 或 DRAWN，没有公告时仍提示「结果尚未公布」。在这些可复算的状态下，drand 发售还提供了随机数和签名时，可在命令末加 `--check-drand`，核对链参数、公开轮次、随机数与签名。`--drand-url` 可重复指定。退出码 1 表示核对失败，2 表示所有 drand 中继均无法访问。签名核对采用 SHA-256 自洽检查。

公告由发布扩展写入后，登记期间即可用同一条命令核对公告。承诺后取消的场次会核对承诺、两份名单和取消记录，报告原因及记录时间距本轮出数的秒数。目录模式下这两种状态分别只需要 draw.json、或 draw.json 加 entries.csv 和 exclusions.csv，核对日志时再提供 log.ndjson。

从第一行开始按游标保存当前外壳的完整日志。请为每次存档选用新的文件名，另行记录可信的存档时间。

```sh
base=http://127.0.0.1:8080
archive=log-$(date +%Y%m%d-%H%M%S).ndjson
set -e
after=0
: > "$archive.part"
while true; do
  page=$(curl -fsS "$base/api/draws/log?after=$after")
  [ -n "$page" ] || break
  printf '%s\n' "$page" >> "$archive.part"
  after=$(printf '%s\n' "$page" | tail -1 | python3 -c 'import json,sys; print(json.load(sys.stdin)["seq"])')
done
mv "$archive.part" "$archive"
python3 tools/draw-verify/verify_draw.py --base-url "$base" --drop 1 --log --log-archive "$archive"
```

离线时把 draw.json、entries.csv、exclusions.csv、results.csv 及完整的 log.ndjson 放在同一目录，运行 `python3 tools/draw-verify/verify_draw.py <目录> --log`。退出码 0 表示一致。接口和文件格式见 [抽签公示与管理](docs/api.md#抽签公示与管理)。

## 压测和切主演练

| 模块 | 实测结果 |
|---|---|
| 登记切主 | 每轮 10 万人，并发 200，复制延迟 1 秒。Redis Stream 受理后立即回成功，三轮分别有 32、126、90 人收到成功但最终登记表中查无此人。RabbitMQ 确认方案三轮均为 0。[逐轮登记结果](docs/handoff/2026-12-02-formal-results/README.md#普通切主结果) |
| 抽签 | 用固定信标跑三场，每场 10 万条登记。从取得种子到公布结果的中位数为 10.899 秒，每场逐行复算全部一致。[计时起止与复算](docs/handoff/2026-12-02-formal-results/supplement.md#第-2-条十万条登记的抽签公示耗时) |
| 支付递补 | 模拟渠道每场 2,000 张初始中签单，三场七项内部一致性检查逐项均为 0 违例。[边界条件与到达记录](docs/handoff/2026-12-02-formal-results/supplement.md#第-3-条支付到期与递补) |
| 帖子审核 | 三轮冻结集上，黄牛帖召回从仅规则的 107/150 提高到 150/150。每轮均有 1/200 条正常帖转人工，直接误拦 0 条。[召回与误伤口径](docs/handoff/2026-12-02-formal-results/README.md#本机帖子评测) |
| 到店核销 | 每轮 8 个模拟终端抢扫 40 张码，三轮重复核销均为 0。[核销凭据与终端审计](docs/handoff/2026-12-02-formal-results/pickup-cache.md#第-8-条到店核销) |
| 先到先得 | 每轮 10 万人抢 757 件，已扣库存达到 40% 后强制终止应用并重启。三轮末批均返回售罄，库存守恒差均为 0 件。收到成功响应的买家分别有 626、619、630 人，最终都能匹配到本人订单。[库存与订单核对](docs/handoff/2026-12-02-formal-results/fcfs-retest.md#库存与买家核对) |
| 公告校验 | 本机冻结集每轮有 60 条与配置不一致的公告，三轮分别拦下 59、59、60 条。另有 60 条一致公告，每轮误拦 0 条。[逐轮评分](docs/handoff/2026-12-02-formal-results/ai-evals.md#三轮成绩) |
| 粉丝客服 | 本机冻结集每轮 200 题。170 道普通题三轮分别答对 170、169、169 道，其中 30 道办事题每轮均给出正确确认卡。另外 30 道权限与输出隔离题每轮全部通过。平均每个计分会话的费用，三轮中位数为 0.006247 元。[逐题口径与费用](docs/handoff/2026-12-02-formal-results/ai-evals.md#三轮成绩) |

投递时可选用[项目简历条目](docs/interview/resume.md)，面试前可按模块练习[追问与参考回答](docs/interview/talk-tracks.md)。

## 测试

```bash
make unit-test      # 只跑普通单元测试，不需要中间件
make test           # 默认的单元和集成测试，每次创建独立中间件和数据卷
make stress-test    # 单独跑 4 个登记压力用例，包括 200 并发提交 1000 个不同用户
make test-slow      # 重启 Redis 主节点、提升从节点、写入只读副本的 slow 测试，单独跑
make web-test       # 前端：lint、类型检查、Vitest
```

集成测试连 compose 起的真实 MySQL、Redis 和 RabbitMQ，用单独的测试库、Redis db 和队列，不碰开发数据。前端用 Vitest 跑单元和组件测试，用 Playwright 走查页面。各套件的用例数、测试怎么组织、故障注入测试的做法见 [docs/testing.md](docs/testing.md)。

[CI 配置](.github/workflows/ci.yml)写好了（后端单元和集成测试、前端检查和打包、构建镜像），目前没有在 GitHub 上运行，测试结果以本地为准。

<details>
<summary><b>技术栈和版本</b></summary>

| 组件 | 版本 | 说明 |
|---|---|---|
| JDK | 语法基线 17（`maven.compiler.release=17`） | 作者用 JDK 21 编译和运行，CI 和后端镜像也是 21 |
| Spring Boot | 3.5.16 | 后端父 POM 指定 |
| Spring Framework | 6.2.19 | 随 Boot |
| MyBatis-Plus | 3.5.18.1（`mybatis-plus-spring-boot3-starter`） | 带的 MyBatis 3.5.19、mybatis-spring 3.0.6 |
| MySQL Connector/J | 9.7.0 | 随 Boot BOM |
| Lettuce / Spring Data Redis | 6.6.0 / 3.5.13 | 随 Boot |
| Spring AMQP / amqp-client | 3.2.12 / 5.25.0 | 随 Boot |
| MySQL | 8.4.13 | 镜像 `mysql:8.4.13` |
| Redis | 7.4.12 | 镜像 `redis:7.4.12`，一主一从 |
| RabbitMQ | 4.3.6 | 镜像 `rabbitmq:4.3.6-management` |
| Toxiproxy | 2.13.0 | 镜像 `ghcr.io/shopify/toxiproxy:2.13.0` |
| Node.js | 22.12 或更高 | 作者用 Node 26，CI 和前端镜像用 Node 24 |
| React / React Router | 19.3.1 / 8.5.2 | |
| Ant Design | 6.7.1 | |
| TanStack Query | 5.108.1 | |
| Vite / TypeScript | 8.3.8 / 6.0.3 | |
| Vitest / Playwright | 5.1.1 / 1.65.1 | 单元测试 / 浏览器走查 |
| 镜像（full profile） | `maven:3.9.16-eclipse-temurin-21-noble`、`eclipse-temurin:21.0.13_9-jre-noble`、`node:24.22.3-alpine3.24`、`nginx:1.30.8-alpine3.24` | 只在 `Dockerfile` 和 `web/Dockerfile` 里用 |

</details>

<details>
<summary><b>目录结构</b></summary>

```
fairdrop/
├── src/main/java/com/fairdrop/
│   ├── auth/  user/  store/       # 登录（验证码、token、双拦截器）、实名（HMAC）、门店
│   ├── drop/                      # 发售和款式；发布、取消的扩展点 PublishHook、CancelHook
│   ├── registration/              # 登记链路：Lua 受理、三种确认模式、批量写库、开抽前检查
│   ├── draw/                      # 可复算抽签：冻结、承诺、信标（drand / 固定）、排名、公示
│   ├── payment/                   # 中签支付与递补（四层）
│   ├── fcfs/                      # 先到先得（四层）
│   ├── ai/                        # 模型调用网关（四层）
│   ├── announcement/              # 发售公告的一致性检查（四层）
│   ├── moderation/                # 晒单审核和黄牛线索（四层）
│   ├── cs/                        # 粉丝客服：会话、MCP 工具服务（四层）
│   ├── skin/                      # 外壳扩展点，trendytoy/ 是潮玩的实现
│   └── common/ config/ dev/ bench/
├── src/main/resources/
│   ├── db/schema.sql              # 唯一一份表结构
│   └── lua/                       # 登记、先到先得、验证码等 Lua 脚本
├── db/migrations/                 # 已有库的迁移，make db-migrate 执行
├── cs-agent/                      # 粉丝客服 Agent：DeepSeek Harness 的插件（TypeScript）
├── web/                           # 演示前端：React + Vite + Ant Design
├── tools/draw-verify/             # 抽签复算脚本，只用 Python 标准库
├── bench/                         # 压测、切主演练、评测集和原始结果
├── assets/                        # 吉祥物和演示图
├── docs/                          # 文档，handoff/ 是开发过程的交接材料
├── course/                        # 课程
├── docker/  docker-compose.yml    # 中间件；full profile 另起 app 和 web
└── Makefile                       # 常用命令，make help 列出全部
```

</details>

## 文档

| 文档 | 内容 |
|---|---|
| [docs/getting-started.md](docs/getting-started.md) | 从零到跑通：环境、端口表、启动、用 curl 走一遍登录、建发售和登记、起前端、full profile |
| [docs/api.md](docs/api.md) | 接口表、错误响应格式、错误码，登记、抽签、订单、先到先得、客服的接口 |
| [docs/design.md](docs/design.md) | 设计取舍、登记链路的细节和配置项、已知的不足、和黑马点评的差异 |
| [docs/requirements.md](docs/requirements.md) · [database.md](docs/database.md) · [architecture.md](docs/architecture.md) | 需求、库表、架构，每一条都标了「已实现」或「计划中」 |
| [docs/testing.md](docs/testing.md) | 测试的组织、故障注入测试、Toxiproxy 用法、CI |
| [docs/benchmark.md](docs/benchmark.md) | 压测和切主演练的条件、结果和复现命令 |
| [docs/frontend.md](docs/frontend.md) | 演示前端：页面、外壳、走查和截图 |
| [docs/faq.md](docs/faq.md) | Maven 镜像、docker-compose、Colima、端口冲突等常见问题 |
| [CHANGELOG.md](CHANGELOG.md) | 版本记录 |

## 课程

[course/README.md](course/README.md) 是课程目录：先做需求分析、库表和架构设计，再写出第一批业务接口，然后解决开售洪峰、抽签、付款和递补、先到先得这些高并发问题，做一个大模型调用网关和三个 AI 功能，最后是场景包装、简历和面试准备。每一章都在上一章的代码上往前走，这个仓库就是对照用的参考项目。

## 参考和 License

本项目参考了黑马点评（itheima 的 hm-dianping 教学项目），代码从零新写，只借鉴了通用部分的思路：短信验证码登录、Token 加双拦截器。原版的几个已知问题没有带过来，见 [docs/design.md 的「和黑马点评的差异」](docs/design.md#和黑马点评的差异)。

[MIT](LICENSE) © 2026 Hackerismydream
