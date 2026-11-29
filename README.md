# FairDrop

<div align="center">

<img src="assets/mascot/hero.png" alt="FairDrop 的吉祥物：一张会眨眼的像素签，两侧有撕口，右边一道撕票线；一圈虚线串起摇奖笼、公示板、核销二维码、限量礼盒和秒表" width="560">

**一个限量发售（登记抽签）的 Spring Boot 后端，参考黑马点评从零写。**

用户实名后免费登记，截止后统一抽签，中签的人限时付款，凭核销码到门店提货。<br>
现在写完的是登录、实名、门店和发售的管理、登记链路和一个演示前端；登记链路做过 10 万人的压测和 Redis 切主演练，每个数都链到原始结果。<br>
也是黄同学网站上一门免费后端课程的配套代码。

<!-- 测试数取 docs/testing.md 和 docs/frontend.md 里实跑的数，加了测试一起改 -->
[![Java 17+](https://img.shields.io/badge/Java-17%2B-be123c.svg)](pom.xml)
[![Spring Boot 3.5.16](https://img.shields.io/badge/Spring%20Boot-3.5.16-be123c.svg)](pom.xml)
[![license: MIT](https://img.shields.io/badge/license-MIT-881337.svg)](LICENSE)
[![tests: 215 backend, 56 web](https://img.shields.io/badge/tests-215%20backend%20%C2%B7%2056%20web-fb7185.svg)](docs/testing.md)
[![benchmarks: with provenance](https://img.shields.io/badge/benchmarks-with%20provenance-fb7185.svg)](bench/results)

[快速开始](#快速开始) · [为什么是 FairDrop](#为什么是-fairdrop) · [一次登记](#一次登记) · [压测和切主演练](#压测和切主演练) · [架构](#架构) · [功能](#功能) · [文档](#文档) · [配套课程](#配套课程)

</div>

---

## 为什么是 FairDrop

- **告诉了成功的人都在名单里。** 登记要等 RabbitMQ 确认收下持久化消息，才回「登记成功」；确认不到回 202「处理中」，页面再去查库。Redis 切主演练里，「告诉了成功却不在名单里」的人，这种做法三次都是 [0](bench/results/broker-confirm-drill-run1/summary.json)、[0](bench/results/broker-confirm-drill-run2/summary.json)、[0](bench/results/broker-confirm-drill-run3/summary.json)。黑马点评秒杀的做法（Lua 里 `XADD`，脚本返回就算成功）保留成对照组，同样的演练三次是 [20](bench/results/redis-stream-drill-run1/summary.json)、[113](bench/results/redis-stream-drill-run2/summary.json)、[23](bench/results/redis-stream-drill-run3/summary.json)。
- **洪峰过后名单一条不少。** 每轮 10 万个不同用户各登记一次，并发 50、200、500 下错误和 202 都是 0，截止后库里正好 100000 行（[并发 50](bench/results/broker-confirm-low-c50/summary.json)、[200](bench/results/broker-confirm-c200/summary.json)、[500](bench/results/broker-confirm-c500/summary.json)）。
- **切主以后不再给出错的成功。** 切主丢了去重位的人换个款式再提交：修复前 [1795 人](bench/results/broker-confirm-drill-skuswitch-before1/summary.json)拿到了 200 和新款式，库里却是第一次的款式；加了核对模式以后，三次演练都是 0（[第 1 次](bench/results/broker-confirm-drill-skuswitch-after1/summary.json)、[第 2 次](bench/results/broker-confirm-drill-skuswitch-after2/summary.json)、[第 3 次](bench/results/broker-confirm-drill-skuswitch-after3/summary.json)）。
- **测试连真实的中间件。** 后端 215 个测试里有 164 个集成测试，连 compose 起的 MySQL、Redis 和 RabbitMQ，经 Toxiproxy 断开 broker、加延迟，或者把库改成只读，看登记链路怎么回答（[docs/testing.md](docs/testing.md)）。

还没做好的也写在这里：

- 抽签、付款和递补、到店核销都还没写，按课程的顺序往下做，见[路线图](#路线图)。
- 压测和演练都在一台笔记本上跑，宿主机 CPU 压满了，QPS 是这台机器的上限，测试条件见[压测和切主演练](#压测和切主演练)。
- [CI 配置](.github/workflows/ci.yml)写好了，还没在 GitHub 上跑起来过；上面的测试数是在作者机器上跑的。

## 一次登记

<img src="assets/demo/register-flow.gif" alt="一次登记的过程：登录、实名、登记成功、处理中、已登记、管理端的开抽前检查" width="100%">

动图是用前端走查脚本截的 6 张图拼成的，不是录屏：登录 → 实名 → 登记 → 处理中 → 已登记 → 开抽前检查。46 张截图都在 [docs/screenshots/](docs/screenshots/)，每张截的是什么见 [docs/frontend.md](docs/frontend.md#走查和截图)，截图重截以后用 [`scripts/make_demo_gif.py`](scripts/make_demo_gif.py) 重新拼。页面上的发售、门店和用户都是演示数据。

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
mvn spring-boot:run
cd web && npm ci && npm run dev
```

演示账号：管理员 `13800000000`；普通用户用任意一个 170 开头的 11 位号码，第一次登录时自动注册。dev 环境的验证码直接显示在登录页上。

后端和前端也可以都跑在容器里：`make full-up`（即 `docker compose --profile full up -d --build --wait`），然后打开 http://127.0.0.1:8081 。

从零开始的完整步骤（端口表、种子数据、用 curl 走一遍登录、建发售和登记、起前端）见 [docs/getting-started.md](docs/getting-started.md)，遇到问题见 [docs/faq.md](docs/faq.md)。

## 压测和切主演练

2026-11-28 在作者机器上测。条件：

- 宿主机 Apple M1 Pro 10 核 16GB；
- 中间件在 Colima 虚拟机里，4 vCPU、6GiB；
- 应用和压测客户端都跑在宿主机上（JDK 21，`-Xms2g -Xmx2g`），应用配置全部用默认值；
- 每轮 10 万个不同用户各登记一次。

| 测什么 | BROKER_CONFIRM | REDIS_STREAM（对照组） |
|---|---|---|
| 并发 50：QPS / P99 | 1608 / 86.8ms | 1861 / 83.2ms |
| 并发 200：QPS / P99 | 1462 / 489.5ms | 1861 / 366.1ms |
| 并发 500：QPS / P99 | 1505 / 830.5ms | 1884 / 542.1ms |
| 错误率、202 | 都是 0 | 都是 0 |
| 截止后库里行数 | 每轮正好 100000 | 每轮正好 100000 |
| 切主演练：告诉了成功却不在名单里（三次） | **0、0、0** | **20、113、23** |
| 丢位后换款式：回了 200、款式和库里不一样（2026-11-29，换款式那一轮并发 50） | 修复前 **1795**；修复后三次 **0、0、0** | **313**（一次，不改） |

切主演练的条件：复制链路加 1000ms 延迟（Toxiproxy latency 毒性），并发 200，主轮第 20 秒切主；先禁用 `redis-app` 和 `redis-replication` 两个代理把旧主隔离，再 `docker kill` 它，然后从节点 `REPLICAOF NO ONE`，最后把代理切到新主。除了最后一行，都是 2026-11-28 在加核对模式之前测的。

所有压测档位都把宿主机 CPU 压满了（平均 94%–97%），QPS 是这台笔记本加容器虚拟机的上限，不是 MySQL 或 Redis 的上限。

完整的表、每个数怎么理解、怎么复现，见 [docs/benchmark.md](docs/benchmark.md)；原始结果在 `bench/results/`，过程记录在 [bench/REPORT.md](bench/REPORT.md)。

## 架构

```mermaid
flowchart LR
    browser["浏览器"]
    webfe["前端 web/<br/>Vite :5173，或 full profile 的 nginx :8081"]
    subgraph backend["后端 Spring Boot :8080"]
        ctrl["Controller<br/>拦截器：登录、ADMIN"]
        svc["Service<br/>外壳扩展点"]
        lua["register.lua<br/>窗口、去重"]
        pub["发送线程池<br/>等 broker 确认"]
        consumer["批量消费者"]
        mapper["Mapper<br/>MyBatis-Plus"]
    end
    subgraph infra["docker compose"]
        toxi["Toxiproxy"]
        redis[("Redis 7.4<br/>一主一从")]
        mq[("RabbitMQ 4.3")]
        mysql[("MySQL 8.4")]
    end

    browser --> webfe
    webfe -->|"/api"| ctrl
    ctrl --> svc
    svc --> mapper
    svc --> lua
    svc --> pub
    lua -->|经代理| toxi
    pub -->|经代理| toxi
    toxi --> redis
    toxi --> mq
    mq --> consumer
    consumer -->|批量 INSERT| mysql
    mapper --> mysql
```

- 应用连 Redis 和 RabbitMQ 都经过 Toxiproxy，测试和演练可以在中间断开连接、加延迟、切主。
- 登记名单以 MySQL 里的登记表为准：Redis 只负责判窗口和去重，RabbitMQ 确认收下才告诉用户成功，消费者批量写进库。
- 分层、包结构、中间件、外壳扩展点和登记的时序图见 [docs/architecture.md](docs/architecture.md)；登记链路的每个分支见 [docs/design.md 的「登记链路 v1」](docs/design.md#登记链路-v1)。

## 功能

业务「外壳」可以换。默认外壳是潮玩（`trendy-toy`），以后还有演唱会和校园活动两个外壳。谁能登记、名额怎么分、怎么履约，这三件事做成了接口，每个外壳各写一套实现。


### 已实现

- **登录和鉴权**：短信验证码登录（dev 环境不发短信，验证码放在响应里），token 存在 Redis 里；两个拦截器，默认要求登录，`/api/admin` 下的接口要 ADMIN。
- **实名**：证件号只检查格式和校验位，库里只存 HMAC，一个证件号只能绑一个账号。
- **外壳扩展点**：资格规则、名额分桶、履约方式三个接口。潮玩的资格规则（先实名）已实现，另外两个是骨架。
- **门店管理**：新建、修改、按 id 查、按名字分页模糊查、停用和启用（只停用，不删除）。
- **发售和款式管理**：草稿的新建和修改、发布（条件更新防并发，发布后预热登记窗口）、取消、分页列表、详情。
- **登记链路 v1**：
  - Redis Lua 脚本按 Redis 的时钟判登记窗口，用 BitMap 去重；
  - 等 RabbitMQ 确认收下持久化消息才回「登记成功」，确认不到回 202「处理中」；
  - 批量消费写库、死信队列、库写不进去时退避重试；
  - 开抽前检查：截止、过了静置期、队列和 Stream 都排空才算可以开抽；
  - Redis 切主以后进入核对模式，丢了去重位的人换款式不会再拿到错误的「登记成功」。
- **对照组**：黑马点评秒杀的做法（Lua 里 `XADD`，脚本返回就算成功）保留成 `REDIS_STREAM` 模式，压测和切主演练拿它做对比。
- **同步写库**：最朴素的登记（判阶段、判资格、INSERT，唯一索引一人一签，截止看应用的时钟）保留成 `SYNC_DB` 模式，课程第 10、11 章拿它做基线。
- **压测和切主演练**：压测客户端、Toxiproxy 注入复制延迟和切主的脚本、原始结果，都在 `bench/`。
- **演示前端**：用户端（发售列表、详情和登记、验证码登录、实名、我的登记）和管理端（门店、发售、开抽前检查面板）。

### 计划中

按课程的顺序：

- 发售页缓存：两级缓存，处理穿透、击穿和雪崩
- 可复算抽签：截止后冻结名单，用公开的随机数抽签
- 中签支付与递补：超时关单、支付回调和关单同时到达、一个名额只递补一次
- 先到先得：补上原版秒杀缺的失败路径，把爆款的库存拆成几个桶
- 门店分时提货：按门店、日期、时段管理提货名额，改约和核销码
- 分布式 ID 与分库分表
- 反黄牛：限流和一次性的资格 token
- AI：黄牛帖识别、发售规则一致性检查
- 演唱会、校园两个外壳

每一项的需求编号、库表和流程见 [docs/requirements.md](docs/requirements.md)、[docs/database.md](docs/database.md) 和 [docs/architecture.md](docs/architecture.md)，那里每一条都标了「已实现」或「计划中」。

## 路线图

连载中。FairDrop 跟着配套课程一章章往前写，[计划中](#计划中)的模块按课程的顺序做。做完一个，就从「计划中」挪到「已实现」，在 [CHANGELOG.md](CHANGELOG.md) 里记一条，带上测试；有压测或演练的，结果放进 `bench/results/`。课程写到了哪一章，见[课程目录](https://huangtongxueh.com/fairdrop)。

## 技术栈和版本

| 组件 | 版本 | 说明 |
|---|---|---|
| JDK | 语法基线 17（`maven.compiler.release=17`） | 作者用 JDK 21 编译和运行，CI 和后端镜像也是 21 |
| Spring Boot | 3.5.16 | 写这份代码时 Maven Central 上最新的 3.5 补丁版 |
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

## 目录结构

```
fairdrop/
├── pom.xml
├── Dockerfile                         # 后端镜像（多阶段构建），full profile 用
├── docker-compose.yml                 # MySQL、Redis 主从、RabbitMQ、Toxiproxy；full profile 另起 app 和 web
├── Makefile                           # 常用命令，make help 列出全部
├── .env.example                       # 可配置的环境变量，只有占位值
├── .github/                           # CI（workflows/ci.yml）、pull request 和 issue 模板
├── CHANGELOG.md
├── LICENSE                            # MIT
├── CONTRIBUTING.md、SECURITY.md
├── assets/                            # mascot/ 吉祥物，demo/ README 里的动图
├── scripts/                           # 画吉祥物、拼动图、导出公开仓库快照的脚本
├── bench/                             # 压测和切主演练（只用于压测）：LoadGen.java、脚本、results/ 原始结果、REPORT.md 完整记录
├── docs/                              # 文档，见下文「文档」；screenshots/ 是前端走查的截图
├── docker/
│   ├── mysql/init/00-databases.sql    # 建测试库 fairdrop_test 并授权
│   ├── rabbitmq/20-fairdrop.conf      # 内存水位
│   └── toxiproxy/toxiproxy.json       # 三个代理：redis-app、redis-replication、rabbitmq-app
├── web/                               # 演示前端（React + Vite + Ant Design）；Dockerfile 和 nginx.conf.template 是前端镜像
└── src/
    ├── main/
    │   ├── java/com/fairdrop/
    │   │   ├── FairdropApplication.java
    │   │   ├── auth/                  # 登录：验证码、token、双拦截器、@PublicApi
    │   │   │   └── sms/               # 短信通道（dev 回显 / 未配置时返回 503）
    │   │   ├── user/                  # 用户、当前用户接口、实名绑定（HMAC）
    │   │   ├── store/                 # 门店：用户端列表，管理端增改查、停用和启用
    │   │   ├── drop/                  # 发售、款式、公开列表、资格检查，管理端草稿、发布、取消
    │   │   ├── registration/          # 登记链路 v1：接口、Lua 受理、确认点、批量写库
    │   │   │   ├── broker/            # BROKER_CONFIRM：拓扑、发消息等确认、批量消费者
    │   │   │   ├── stream/            # REDIS_STREAM 对照组：Stream 消费组
    │   │   │   ├── syncdb/            # SYNC_DB：同步写库的登记接口
    │   │   │   └── readiness/         # 开抽前检查
    │   │   ├── skin/                  # 三个扩展点接口 + SkinRegistry，外壳接口 /api/skin
    │   │   │   └── trendytoy/         # 潮玩外壳的实现
    │   │   ├── dev/                   # dev profile 的种子数据
    │   │   ├── bench/                 # bench profile：批量准备压测用户和 token、建发售、提前截止（只用于压测）
    │   │   ├── config/                # 配置项、Clock、拦截器注册
    │   │   └── common/                # 业务异常、统一错误响应、分页结果
    │   └── resources/
    │       ├── application.yml        # 公共配置（不含连接信息）
    │       ├── application-dev.yml    # 本地开发连接信息
    │       ├── application-bench.yml  # 压测：库 fairdrop_bench、Redis db 2、名字带 .bench 的队列
    │       ├── db/schema.sql          # 唯一一份表结构
    │       └── lua/                   # Lua 脚本：验证码校验、登记受理、预热登记窗口、退出核对模式
    └── test/
        ├── java/com/fairdrop/         # 单元测试 + 集成测试（*IntegrationTest）
        └── resources/
            ├── application-test.yml   # 测试库 fairdrop_test、Redis db 1、名字带 .test 的队列
            └── db/test-drop-tables.sql
```

## 测试

```bash
make unit-test      # 只跑单元测试，不需要中间件：mvn test -DexcludedGroups=integration
make test           # 全部测试，会先起中间件：docker compose up -d --wait && mvn test
make web-test       # 前端：lint、类型检查、Vitest
```

后端一共 215 个测试：51 个单元测试，164 个集成测试（类名以 `IntegrationTest` 结尾；参数化测试按每组参数算一个）。集成测试连 compose 起的真实 MySQL、Redis 和 RabbitMQ，用单独的测试库、Redis db 和队列，不碰开发数据；故障注入的测试经 Toxiproxy 断开 broker、加延迟，或者把库改成只读。前端有 56 个 Vitest 测试，另有一个 Playwright 走查脚本。

[CI 配置](.github/workflows/ci.yml)写的是推到 main 和每个 pull request 时跑：后端先跑单元测试，再起中间件跑集成测试；前端跑 lint、类型检查、测试和打包；另外构建两个镜像。这份配置还没在 GitHub 上跑起来过，上面的测试数都是在作者机器上跑的。

测试怎么组织、测试中断后怎么恢复共享的状态、每个故障注入测试的做法和断言，见 [docs/testing.md](docs/testing.md)。

## 文档

| 文档 | 内容 |
|---|---|
| [docs/getting-started.md](docs/getting-started.md) | 从零到跑通：环境、端口表、启动、用 curl 走一遍登录、建发售和登记、起前端、full profile |
| [docs/api.md](docs/api.md) | 接口表、错误响应格式、错误码、登记接口的回答 |
| [docs/design.md](docs/design.md) | 设计取舍、登记链路 v1 的细节和配置项、已知的不足、和黑马点评的差异 |
| [docs/testing.md](docs/testing.md) | 测试的组织、故障注入测试、Toxiproxy 用法、CI |
| [docs/benchmark.md](docs/benchmark.md) | 压测和切主演练的条件、结果和复现命令 |
| [docs/frontend.md](docs/frontend.md) | 演示前端：页面、登记结果的说法、外壳、走查和截图 |
| [docs/faq.md](docs/faq.md) | Maven 镜像、docker-compose、Colima、端口冲突等常见问题 |
| [docs/README.md](docs/README.md) | 产品文档的索引：需求分析、库表设计、架构设计 |
| [bench/REPORT.md](bench/REPORT.md) | 压测和切主演练的完整过程记录 |
| [CHANGELOG.md](CHANGELOG.md) | 版本记录 |
| [CONTRIBUTING.md](CONTRIBUTING.md)、[SECURITY.md](SECURITY.md) | 怎么提 issue 和 pull request、怎么私下报告安全问题 |
| [assets/mascot/README.md](assets/mascot/README.md) | 吉祥物：为什么是一张签、16×16 小图、几张大图是怎么画的 |

## 配套课程

[FairDrop 课程](https://huangtongxueh.com/fairdrop)在黄同学的网站上，免费，面向想补后端能力的校招生，连载中。课程分五个部分：先做需求分析、库表和架构设计，再写出第一批业务接口，然后解决开售洪峰、抽签、付款和递补这些高并发问题，接着换外壳，最后是简历和面试准备。每一章都在上一章的代码上往前走，这个仓库是对照用的参考代码。

## 参考

本项目参考了黑马点评（itheima 的 hm-dianping 教学项目），代码从零新写。只借鉴了通用部分的思路：短信验证码登录、Token + 双拦截器、缓存工具（缓存工具在计划中）。原版的几个已知问题没有带过来，见 [docs/design.md 的「和黑马点评的差异」](docs/design.md#和黑马点评的差异)。

吉祥物和头图是照 16×16 的像素草稿用 image_gen 画的，过程和已知瑕疵见 [assets/mascot/README.md](assets/mascot/README.md)。

## License

[MIT](LICENSE) © 2026 Hackerismydream
