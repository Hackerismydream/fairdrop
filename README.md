# FairDrop：限量发售后端

一门后端课程的项目代码。场景是「限量发售」：

- 用户免费登记，截止后统一做一次谁都能复算的公平抽签；
- 中签的人限时付款，超时递补给下一位；
- 最后凭核销码到附近门店按时段提货；
- 小批量的款走先到先得。

业务「外壳」可以换。默认外壳是潮玩（`trendy-toy`），后续还会做演唱会和校园活动。三个扩展点做成了接口：谁能登记、名额怎么分、怎么履约。

> **参考声明**：本项目参考了黑马点评（itheima 的 hm-dianping 教学项目），代码从零新写。
> 只借鉴了通用部分的思路：短信验证码登录、Token + 双拦截器、缓存工具（缓存工具在后续章节实现）。
> 原版的几个已知问题没有带过来，见下文[和黑马点评的差异](#和黑马点评的差异)。

## 当前进度

项目基线（第 0 章）：

- Maven 工程
- docker compose 开发环境
- 表结构和 dev 种子数据
- 外壳扩展点：潮玩的资格规则已实现，另外两个只有骨架
- 短信验证码登录、双拦截器、管理接口鉴权
- 实名绑定（只存哈希）

登记链路 v1（第 3 章「登记洪峰与截止对账」的代码），见下文[登记链路 v1](#登记链路-v1第-3-章)：

- 登记接口：Redis Lua 判窗口和去重，broker 确认收下持久化消息后才算成功，确认不到返回 202
- 两种确认模式可切换：BROKER_CONFIRM（正式方案）和 REDIS_STREAM（对照组，原版点评的做法）
- 批量消费落库、死信队列
- 开抽前检查接口
- 压测和 Redis 切主演练：脚本和原始结果在 `bench/`，结论见下文[压测和切主演练的结果](#压测和切主演练的结果)

管理接口（课程「第一个 CRUD」「发售和款式的管理」两章的代码），见下文[用管理接口建一场发售](#用管理接口建一场发售)和[管理接口的设计](#管理接口的设计)：

- 门店：新建、修改、按 id 查、分页列表（按名字模糊查）、停用和启用（只停用，不删除）
- 发售和款式：新建和修改草稿、发布（条件更新防并发，发布后预热登记窗口）、取消、分页列表、详情

演示前端（`web/`），见下文[前端](#前端)：

- 用户端：发售列表、详情和登记（每种登记结果都有对应的说法）、验证码登录、实名、我的登记
- 管理端：门店、发售（草稿、发布、取消）、开抽前检查面板

还没有的：抽签、支付与递补、先到先得、门店分时提货、缓存、分库分表、分布式 ID、AI 部分。这些在后续章节一章章加上。

## 技术栈和版本

| 组件 | 版本 | 说明 |
|---|---|---|
| JDK | 语法基线 17（`maven.compiler.release=17`） | 本机用 JDK 21 编译和运行也可以 |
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

## 目录结构

```
fairdrop/
├── pom.xml
├── docker-compose.yml                 # MySQL、Redis 主从、RabbitMQ、Toxiproxy
├── bench/                             # 压测和切主演练（只用于压测）：LoadGen.java、脚本、results/ 原始结果
├── course/                            # 课程文档：00-overview.md（项目总览）、03-registration.md（登记洪峰与截止对账）
├── docs/                              # 产品文档；screenshots/ 是前端走查的截图
├── docker/
│   ├── mysql/init/00-databases.sql    # 建测试库 fairdrop_test 并授权
│   ├── rabbitmq/20-fairdrop.conf      # 内存水位
│   └── toxiproxy/toxiproxy.json       # 三个代理：redis-app、redis-replication、rabbitmq-app
├── web/                               # 演示前端（React + Vite + Ant Design），见「前端」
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
    │   │   │   └── readiness/         # 开抽前检查
    │   │   ├── skin/                  # 三个扩展点接口 + SkinRegistry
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
    │       └── lua/                   # verify_login_code.lua、register.lua
    └── test/
        ├── java/com/fairdrop/         # 单元测试 + 集成测试（*IntegrationTest）
        └── resources/
            ├── application-test.yml   # 测试库 fairdrop_test、Redis db 1、名字带 .test 的队列
            └── db/test-drop-tables.sql
```

## 环境要求

- JDK 17 或更高（作者用的是 JDK 21）
- Maven 3.9
- Docker 和 docker compose（Docker Desktop、Colima 都可以；作者用的是 Colima）。每个容器都设了内存上限：MySQL 768MB、Redis 每个 384MB、RabbitMQ 512MB、Toxiproxy 64MB
  - 实测占用：5 个容器刚起来、没有负载时，`docker stats` 的读数合计约 350MB
  - 测试条件：2026-11-28，Apple M1 Pro，Colima 0.10.3 虚拟机 4 vCPU、6GiB（`docker info` 显示约 5.8GiB）
  - 各容器读数：MySQL 202MB、RabbitMQ 133MB，两个 Redis 和 Toxiproxy 各约 4MB

## 一键起环境

```bash
docker compose up -d --wait     # 等所有容器健康后返回
docker compose ps
```

> 有的机器上 docker 没装 compose 插件，只有独立的 `docker-compose` 命令（比如用 Homebrew 装的），用法一样：`docker-compose up -d --wait`。

compose 的项目名固定为 `fairdrop`。MySQL 首次启动时会自动执行两个脚本：

1. `docker/mysql/init/00-databases.sql`：建测试库。
2. `src/main/resources/db/schema.sql`：在 `fairdrop` 库上建表。

这两个脚本**只在数据卷为空时执行**。改了表结构之后要连数据卷一起重建：

```bash
docker compose down -v && docker compose up -d --wait
```

停掉环境：`docker compose down`。数据卷保留，加 `-v` 才会删。

### 端口表

所有端口只绑 `127.0.0.1`。

| 服务 | 宿主机端口 | 容器内 | 账号 | 说明 |
|---|---|---|---|---|
| MySQL | 13306 | 3306 | fairdrop / fairdrop | 库：`fairdrop`（开发）、`fairdrop_test`（测试） |
| Redis 主 | 16379 | 6379 | 无密码 | 直连主节点 |
| Redis 从 | 16380 | 6379 | 无密码 | 只读，经 Toxiproxy 复制主节点 |
| RabbitMQ AMQP | 15673 | 5672 | fairdrop / fairdrop | 没有 guest 账号 |
| RabbitMQ 管理界面 | 15674 | 15672 | fairdrop / fairdrop | http://localhost:15674 |
| Toxiproxy API | 8474 | 8474 | — | 管理代理和注入故障 |
| Toxiproxy `redis-app` | 26379 | 26379 | — | **应用默认连这个**，后面是 Redis 主 |
| Toxiproxy `redis-replication` | 不映射 | 26380 | — | 只在容器网络里给从节点用 |
| Toxiproxy `rabbitmq-app` | 26381 | 26381 | — | **应用默认连这个**，后面是 RabbitMQ 的 5672；管理 API 不经代理 |
| 应用 | 8080 | — | — | — |

## 跑测试

```bash
docker compose up -d --wait
mvn test
```

> `~/.m2/settings.xml` 配了公司内网镜像、下载很慢或卡住的话，换一份只连 Maven Central 的 settings 跑，写法见[常见问题](#常见问题)。下面的命令都一样，加上 `-s <settings 文件>` 就行。

一共 189 个测试：33 个单元测试，156 个集成测试（类名以 `IntegrationTest` 结尾；参数化测试按每组参数算一个）。其中管理接口占 73 个：`AdminStoreIntegrationTest` 30 个、`AdminDropIntegrationTest` 36 个、单元测试 `PublishRulesTest` 7 个。还是 90 个测试的时候，在作者机器上删掉 `target/` 之后跑一次 `mvn test` 用了 117 秒，含编译（2026-11-29，Apple M1 Pro，compose 已起好，依赖已下载）；加了管理接口的测试之后没有重新计时。前端加了 26 个集成测试：`SkinApiIntegrationTest` 24 个（外壳接口不用登录，带上路径花招也进不了管理接口；其中 8 个用真实 HTTP 发原样的路径，经过 Tomcat 自己的 URL 处理，MockMvc 测不到这一层），`MyRegistrationVerifyingIntegrationTest` 2 个（`/me` 的 `verifying` 字段）。故障注入的测试要等确认超时、重发冷却、消费者重连、核对模式的静置期，占了大部分时间。

集成测试起真实端口的 Tomcat，用 MockMvc 或 HTTP 调接口；MySQL、Redis、RabbitMQ 都是 compose 起的真实实例：

- MySQL 用 `fairdrop_test` 库。每个测试上下文启动时先删表，再按 `schema.sql` 重建，所以测的就是仓库里这份表结构。
- Redis 用 db 1。手机号每次随机生成，重复跑不会撞上 60 秒的发码冷却。
- RabbitMQ 用名字带 `.test` 的交换机和队列。开发应用开着时跑测试，两边不会互相消费；但两边经过的是同一个 Toxiproxy 代理 `rabbitmq-app`，测试注入的断开和延迟，开发应用也会碰上。
- 每个测试上下文启动时清掉 Redis db 1 的 `reg:*` 和测试队列（`RegistrationStateReset`）。表重建后发售 id 从 1 重新开始，不清的话上一轮的登记窗口会冒充新发售的。
- 都不碰开发数据。

登记测试会临时改三样共享的东西，都在 `finally` 里改回来；每个测试上下文启动时，`RegistrationStateReset` 也会先把后两样改回去。开发应用开着的话，会和测试一起受影响。测试被强行中断、没来得及恢复时，手动执行：

| 改了什么 | 恢复命令 |
|---|---|
| Toxiproxy 的 `rabbitmq-app` 代理（禁用、加延迟、加 timeout 毒性） | `curl -s -X POST localhost:8474/reset`（所有代理重新启用、毒性全部去掉） |
| MySQL 全局 `read_only`（用 root 改，开发库也会只读） | `docker exec fairdrop-mysql-1 mysql -uroot -pfairdrop-root -e 'SET GLOBAL read_only = OFF'` |
| RabbitMQ 内存水位（临时调到 1MB，触发内存告警） | `docker exec fairdrop-rabbitmq-1 rabbitmqctl eval 'vm_memory_monitor:set_vm_memory_high_watermark(element(2, application:get_env(rabbit, vm_memory_high_watermark))).'` |

后两条要求容器名是 compose 默认的 `fairdrop-mysql-1`、`fairdrop-rabbitmq-1`，测试里的 `RabbitBroker` 也是按这个名字 `docker exec` 的。

只跑单元测试（不需要起 compose）：

```bash
mvn test -DexcludedGroups=integration
```

## 启动应用

```bash
docker compose up -d --wait
mvn spring-boot:run                    # 默认带 dev profile
# 或者
mvn -DskipTests package
java -jar target/fairdrop-0.1.0-SNAPSHOT.jar --spring.profiles.active=dev
```

启动日志里有这两行：

```
当前外壳：trendy-toy（资格规则 TrendyToyEligibilityPolicy，分桶 TrendyToyQuotaBucketing，履约 TrendyToyFulfillmentMethod）
dev 种子数据就绪：门店 4 家，管理员手机号 138****0000，登记中的潮玩发售 id=1
```

健康检查：`curl localhost:8080/actuator/health`，会列出 db、redis、rabbit 的状态。

**不带 profile 启动会直接失败**，这是故意的。公共配置里没有任何连接默认值，免得哪台机器忘了设 profile，就带着 dev 账号和 dev 验证码回显跑起来。dev 以外的环境要提供下面这些环境变量，还要接入真实的短信通道（实现 `SmsGateway`）：

| 环境变量 | 用途 |
|---|---|
| `FAIRDROP_DB_URL`、`FAIRDROP_DB_USER`、`FAIRDROP_DB_PASSWORD` | MySQL |
| `FAIRDROP_REDIS_HOST`、`FAIRDROP_REDIS_PORT` | Redis |
| `FAIRDROP_RABBITMQ_HOST`、`FAIRDROP_RABBITMQ_PORT`、`FAIRDROP_RABBITMQ_USER`、`FAIRDROP_RABBITMQ_PASSWORD` | RabbitMQ |
| `FAIRDROP_RABBITMQ_MANAGEMENT_URL` | RabbitMQ 管理 API，开抽前检查用来查队列深度 |
| `FAIRDROP_REAL_NAME_PEPPER` | 实名 HMAC 的密钥，至少 32 个字符 |

### 种子数据

dev profile 每次启动都会检查一遍种子数据，缺什么补什么，重复启动不会重复插入：

- 4 家虚构的示例门店（上海）；
- 1 个管理员，手机号 `13800000000`（配置项 `fairdrop.dev.admin-phone`）；
- 1 场登记中的潮玩发售，两个款式。开放时间取启动时刻的整点往前 1 小时，截止时间是开放后 7 天。

发售时间不写死在 SQL 里，所以任何时候 clone 下来跑，都有一场登记中的发售。

### 走一遍登录流程

dev profile 不发真实短信，验证码直接放在响应的 `devCode` 字段里，并附一句 `devNotice` 说明仅限 dev。验证码在任何环境都不打日志。

```bash
# 1. 发验证码（同一手机号 60 秒内再发会返回 429 和 Retry-After）
curl -s -H 'Content-Type: application/json' -d '{"phone":"13912345678"}' localhost:8080/api/auth/code
# {"cooldownSeconds":60,"expiresInSeconds":300,"devCode":"194408","devNotice":"仅限 dev 环境：..."}

# 2. 登录（新手机号自动注册），拿到 token
curl -s -H 'Content-Type: application/json' -d '{"phone":"13912345678","code":"194408"}' localhost:8080/api/auth/login
# {"token":"Ofqx...","expiresInSeconds":1800,"user":{"id":2,"nickname":"用户_setc5v","role":"USER",...}}

# 3. 用 token 访问需要登录的接口
curl -s -H "Authorization: Bearer <token>" localhost:8080/api/users/me
curl -s -H "Authorization: Bearer <token>" localhost:8080/api/drops/1/eligibility
# {"dropId":1,"skin":"trendy-toy","eligible":false,"reasonCode":"REAL_NAME_REQUIRED",...}

# 4. 登出，之后同一个 token 返回 401
curl -s -X POST -H "Authorization: Bearer <token>" localhost:8080/api/auth/logout
```

管理员用 `13800000000` 按同样的步骤登录，然后访问 `GET /api/admin/drops`。建门店、建发售见下一节。

### 用管理接口建一场发售

这一版给 `fd_store` 加了一列 `enabled`。之前建的开发库数据卷里没有这一列，查门店的 SQL 会因为找不到列而失败。二选一：

- `docker compose down -v && docker compose up -d --wait`：重建数据卷，开发数据全部清掉；
- 保留数据，只加这一列：`docker exec fairdrop-mysql-1 mysql -ufairdrop -pfairdrop fairdrop -e "ALTER TABLE fd_store ADD COLUMN enabled BOOLEAN NOT NULL DEFAULT TRUE AFTER close_time"`。

下面的输出是 2026-11-29 按顺序跑出来的。开发库里原来只有种子数据（发售 1，门店 1–4），id 以你实际拿到的为准。示例里的时间要换成比你跑的时候晚的时间：截止时间已经过了的草稿，发布时回 409 `DROP_ALREADY_CLOSED`。时间都是业务时区（Asia/Shanghai）的本地时间，不带时区。

```bash
# 0. 按「走一遍登录流程」第 1、2 步用 13800000000 登录，把管理员 token 存进变量
ADMIN=<管理员 token>

# 1. 新建草稿。草稿可以先不带款式（"skus":[]），发布时才要求至少一个
curl -s -X POST -H "Authorization: Bearer $ADMIN" -H 'Content-Type: application/json' \
  -d '{"title":"【示例】云朵熊「星夜」系列 首发登记","opensAt":"2026-12-20T20:00:00","closesAt":"2026-12-27T20:00:00","drawAt":"2026-12-27T21:00:00","paymentWindowMinutes":30,"skus":[]}' \
  localhost:8080/api/admin/drops
# HTTP 201，响应体：{"id":2,"title":"【示例】云朵熊「星夜」系列 首发登记","skin":"trendy-toy","status":"DRAFT","phase":"UNAVAILABLE",
#   "opensAt":"2026-12-20T20:00:00","closesAt":"2026-12-27T20:00:00","drawAt":"2026-12-27T21:00:00","paymentWindowMinutes":30,"skus":[]}

# 参数不合法：400，errors 里列出每个字段（字段之间的先后关系也算一个「字段」；顺序不固定）
curl -s -X POST -H "Authorization: Bearer $ADMIN" -H 'Content-Type: application/json' \
  -d '{"title":"","opensAt":"2026-12-20T20:00:00","closesAt":"2026-12-20T19:00:00","drawAt":"2026-12-27T21:00:00","paymentWindowMinutes":30,"skus":[{"name":"A","totalQuota":0}]}' \
  localhost:8080/api/admin/drops
# {"type":"about:blank","title":"Bad Request","status":400,"detail":"请求参数不合法",...,"code":"INVALID_REQUEST",
#  "errors":[{"field":"opensAtBeforeClosesAt","message":"开放登记时间要早于登记截止时间"},{"field":"title","message":"标题不能为空"},
#            {"field":"skus[0].totalQuota","message":"名额要大于 0"}]}

# 2. 没有款式就发布：409，状态还是草稿
curl -s -X POST -H "Authorization: Bearer $ADMIN" localhost:8080/api/admin/drops/2/publish
# {"type":"about:blank","title":"Conflict","status":409,"detail":"至少要有一个款式才能发布",...,"code":"DROP_SKUS_EMPTY"}

# 3. 修改草稿，补上款式。修改是整体覆盖，款式整组替换
curl -s -X PUT -H "Authorization: Bearer $ADMIN" -H 'Content-Type: application/json' \
  -d '{"title":"【示例】云朵熊「星夜」系列 首发登记","opensAt":"2026-12-20T20:00:00","closesAt":"2026-12-27T20:00:00","drawAt":"2026-12-27T21:00:00","paymentWindowMinutes":30,"skus":[{"name":"星夜·常规款","totalQuota":500},{"name":"星夜·夜光隐藏款","totalQuota":20}]}' \
  localhost:8080/api/admin/drops/2
# {"id":2,...,"status":"DRAFT",...,"skus":[{"id":3,"name":"星夜·常规款","totalQuota":500},{"id":4,"name":"星夜·夜光隐藏款","totalQuota":20}]}

# 4. 发布：DRAFT → PUBLISHED。事务提交之后把登记窗口预热进 Redis
curl -s -X POST -H "Authorization: Bearer $ADMIN" localhost:8080/api/admin/drops/2/publish
# {"id":2,...,"status":"PUBLISHED","phase":"UPCOMING",...,"skus":[{"id":3,...},{"id":4,...}]}
docker exec fairdrop-redis-master-1 redis-cli HGETALL 'reg:{2}:window'
# opensAtMs 1797768000000 / closesAtMs 1798372800000 / runId 71f3da23...（2026-12-20 20:00 和 12-27 20:00，+08:00）

# 5. 用户端列表里出现了（不用登录）
curl -s localhost:8080/api/drops
# {"serverTime":"2026-11-29T08:34:05.47495","drops":[{"id":2,...,"status":"PUBLISHED","phase":"UPCOMING",...},{"id":1,...,"phase":"OPEN",...}]}

# 6. 已发布的不能再改：409，登记窗口保持不变
curl -s -X PUT -H "Authorization: Bearer $ADMIN" -H 'Content-Type: application/json' \
  -d '{"title":"【示例】云朵熊「星夜」系列 首发登记","opensAt":"2026-12-20T20:00:00","closesAt":"2026-12-28T20:00:00","drawAt":"2026-12-28T21:00:00","paymentWindowMinutes":30,"skus":[{"name":"星夜·常规款","totalQuota":500}]}' \
  localhost:8080/api/admin/drops/2
# {"type":"about:blank","title":"Conflict","status":409,"detail":"只有草稿能修改，这场发售现在是 PUBLISHED",...,"code":"DROP_NOT_DRAFT"}

# 7. 管理端分页列表，按状态过滤
curl -s -H "Authorization: Bearer $ADMIN" 'localhost:8080/api/admin/drops?status=PUBLISHED&size=1'
# {"items":[{"id":2,...}],"total":2,"page":1,"size":1}
```

要取消就 `POST /api/admin/drops/2/cancel`：草稿和已发布的都能取消，取消后用户端列表里没有了，登记接口回 404。

门店也一样：

```bash
# 新建
curl -s -X POST -H "Authorization: Bearer $ADMIN" -H 'Content-Type: application/json' \
  -d '{"name":"FairDrop 五角场店（示例）","x":121.5140,"y":31.2990,"address":"上海市杨浦区（示例地址）","openTime":"10:00","closeTime":"22:00"}' \
  localhost:8080/api/admin/stores
# HTTP 201，响应体：{"id":5,"name":"FairDrop 五角场店（示例）","x":121.514,"y":31.299,"address":"上海市杨浦区（示例地址）","openTime":"10:00:00","closeTime":"22:00:00","enabled":true}
# 同名再建一次：409 STORE_NAME_TAKEN，「已经有叫「FairDrop 五角场店（示例）」的门店了（含已停用的）」

# 按名字模糊查。中文参数要 URL 编码（-G --data-urlencode），直接写进 URL 的话 Tomcat 回 400
curl -s -G -H "Authorization: Bearer $ADMIN" --data-urlencode 'name=五角场' localhost:8080/api/admin/stores
# {"items":[{"id":5,...,"enabled":true}],"total":1,"page":1,"size":20}

# 停用：用户端门店列表里就没有它了；管理端照样查得到，POST .../5/enable 恢复
curl -s -X POST -H "Authorization: Bearer $ADMIN" localhost:8080/api/admin/stores/5/disable
# {"id":5,...,"enabled":false}
curl -s localhost:8080/api/stores
# 只剩种子数据的 4 家（id 1–4）
```

普通用户的 token 调这些接口是 403，不带 token 是 401。

### 接口一览

| 方法 | 路径 | 登录 | 说明 |
|---|---|---|---|
| POST | `/api/auth/code` | 否 | 发验证码 |
| POST | `/api/auth/login` | 否 | 验证码登录 |
| POST | `/api/auth/logout` | 是 | 登出，删除 token |
| GET | `/api/users/me` | 是 | 当前用户（手机号打码） |
| POST | `/api/users/me/real-name` | 是 | 绑定实名（演示：只校验证件号格式和校验位） |
| GET | `/api/drops` | 否 | 当前外壳下的发售列表，带服务端时间 |
| GET | `/api/drops/{id}/eligibility` | 是 | 按当前外壳的资格规则判断能否登记 |
| GET | `/api/stores` | 否 | 门店列表，只列启用的 |
| GET | `/api/skin` | 否 | 当前外壳（配置项 `fairdrop.skin`），`{"skin":"trendy-toy"}`，前端按它选主题和文案 |
| POST | `/api/drops/{id}/registrations` | 是 | 登记，body `{"skuId": 1}`；200 成功或已登记，202 处理中，409 不在登记期或换了款式（`REGISTRATION_SKU_LOCKED`） |
| GET | `/api/drops/{id}/registrations/me` | 是 | 我的登记状态（以数据库为准）；`verifying` 为 `true` 表示这场发售在核对模式 |
| GET | `/api/admin/drops` | ADMIN | 发售分页列表，含草稿和其他外壳，新建的在前。参数 `status`（可选）、`page`（从 1 开始，默认 1）、`size`（1–100，默认 20）。返回 `{"items":[...],"total":N,"page":1,"size":20}`（这一版之前返回的是数组） |
| POST | `/api/admin/drops` | ADMIN | 新建草稿，发售和款式一起写（一个事务），201。款式可以先传 `[]`；同一场里款式名重复 400 `DROP_SKU_NAME_DUPLICATE` |
| GET | `/api/admin/drops/{id}` | ADMIN | 发售详情，任何状态、任何外壳 |
| PUT | `/api/admin/drops/{id}` | ADMIN | 修改草稿：整体覆盖，款式整组替换；不是草稿 409 `DROP_NOT_DRAFT` |
| POST | `/api/admin/drops/{id}/publish` | ADMIN | 发布 DRAFT → PUBLISHED，提交后预热登记窗口。不是草稿 409 `DROP_NOT_DRAFT`；发布前检查不过 409：`DROP_TIME_INVALID`、`DROP_ALREADY_CLOSED`、`DROP_SKUS_EMPTY`、`DROP_SKU_QUOTA_INVALID` |
| POST | `/api/admin/drops/{id}/cancel` | ADMIN | 取消，草稿和已发布的都能取消；已抽签、已取消 409 `DROP_NOT_CANCELLABLE` |
| GET | `/api/admin/drops/{id}/draw-readiness` | ADMIN | 开抽前检查 |
| GET | `/api/admin/stores` | ADMIN | 门店分页列表，含停用的，按 id 排序。参数 `name`（可选，按名字模糊查，`%` 和 `_` 按普通字符算）、`page`、`size` 同上 |
| POST | `/api/admin/stores` | ADMIN | 新建门店，201；重名（含已停用的）409 `STORE_NAME_TAKEN` |
| GET | `/api/admin/stores/{id}` | ADMIN | 门店详情 |
| PUT | `/api/admin/stores/{id}` | ADMIN | 修改门店：整体覆盖，不改启用状态；重名 409 `STORE_NAME_TAKEN` |
| POST | `/api/admin/stores/{id}/disable` | ADMIN | 停用，用户端门店列表里不再出现；重复停用结果一样 |
| POST | `/api/admin/stores/{id}/enable` | ADMIN | 重新启用 |

管理接口里找不到 id 时回 404（`DROP_NOT_FOUND`、`STORE_NOT_FOUND`）。请求体和查询参数校验失败都是 400 `INVALID_REQUEST`，带 `errors`（字段名和提示）。

错误响应统一用 Problem Details（`application/problem+json`）。业务错误、参数校验失败、401 和 403 另带一个 `code` 字段给前端判断：

```json
{"type":"about:blank","title":"Unauthorized","status":401,"detail":"请先登录","code":"UNAUTHENTICATED"}
```

Spring MVC 自己处理的错误没有 `code` 字段，前端按 `status` 判断。这类错误包括路径不存在（404）、请求方法不对（405）、请求体不是合法 JSON（400）等。

## 前端

`web/` 是一个演示前端，用户端（先按手机屏幕设计）和管理端都在里面。它只用后端现有的接口，抽签、支付、提货和 AI 都还没有，前端也没有这些页面。

### 怎么跑

要求 Node 22.12 或更高（作者用的是 Node 26）。先按上文起好 compose 和后端（dev profile，8080 端口），再：

```bash
cd web
npm ci
npm run dev                            # http://127.0.0.1:5173
```

- Vite 把 `/api` 转发到 `http://127.0.0.1:8080`，后端在别处时设环境变量 `FAIRDROP_API`。浏览器只访问 5173，后端不用开 CORS。
- npm 源在 `web/.npmrc` 里固定为 `https://registry.npmjs.org/`，`package-lock.json` 里的包都从这个源下载。

演示账号：

- 管理员：`13800000000`（dev 种子数据）。
- 普通用户：任意一个 170 开头的 11 位号码，第一次登录时自动注册。
- 验证码：dev 环境下直接显示在登录页上，标着「仅开发环境」。同一个号码 60 秒内只能获取一次，按钮上有倒计时。
- 实名：演示版只检查证件号的格式和校验位。一个证件号只能绑定一个账号，换账号就要换一个证件号。走查脚本里的 `demoIdNumber()` 会生成格式正确、地区码明显是假的号码。

### 页面

| 页面 | 路径 | 内容 |
|---|---|---|
| 发售列表 | `/` | 按未开始、登记中、已截止筛选。倒计时按服务端时间走：用 `/api/drops` 返回的 `serverTime` 校准本机时钟 |
| 发售详情和登记 | `/drops/:id` | 时间安排、登记须知、选款式、提交登记，下面是「我的登记」 |
| 登录 | `/login` | 手机号和验证码，60 秒冷却 |
| 实名认证 | `/me/real-name` | 姓名和证件号 |
| 我的登记 | `/me` | 每场发售里自己的登记状态，以数据库为准 |
| 发售管理 | `/admin/drops` | 按状态筛选；草稿可以编辑、发布，草稿和已发布的可以取消 |
| 新建、编辑发售 | `/admin/drops/new`、`/admin/drops/:id/edit` | 可以只存草稿，也可以保存并发布；时间都按北京时间填 |
| 门店管理 | `/admin/stores` | 新建、修改、按名字查、停用和启用 |
| 开抽前检查 | `/admin/readiness`、`/admin/drops/:id/readiness` | 每 3 秒自动刷新，详见下文 |

`/admin` 下的页面只对管理员开放。普通用户打开这些页面会看到 403 提示，接口也会返回 403。

### 登记结果的说法

提交登记时，按钮只在请求进行中禁用，防的是一次点击发出两个请求。重复登记和换款式都交给后端判断，前端不拦。登记成功之后按钮还能再点，再点得到的就是后端的回答。每种回答在页面上的说法：

| 接口回答 | 页面上 |
|---|---|
| 200 `REGISTERED` | 登记成功。200 表示消息已经可靠送达，写进名单还要一小会儿。下面的「我的登记」先显示处理中，再自动变成已登记 |
| 200 `ALREADY_REGISTERED` | 已经登记过，重复提交不会多占名额。款式和受理时间以名单为准 |
| 202 `PROCESSING` | 已受理，正在写入名单，这不是失败。页面自动查 `/me`，直到出结果：前 10 秒每秒查一次，30 秒内每 2 秒一次，之后每 5 秒一次。出结果后显示「处理完成：已登记」 |
| 202，没有 `skuId` | 核对模式（Redis 切过主或重启过）。显示「已受理，系统正在核对」，不显示款式，同样自动查 `/me` |
| 409 `REGISTRATION_SKU_LOCKED` | 登记后不能换款式。款式按 `/me` 显示，也就是第一次提交的那个（核对模式下按库里的） |
| 403 `REAL_NAME_REQUIRED` | 需要先实名，有「去实名」按钮，实名完成后回到这场发售 |
| 409 `REGISTRATION_NOT_OPEN`、`REGISTRATION_CLOSED` | 还没开始或者已经截止 |
| 其他（网络错误、5xx 等） | 不能说明成功还是失败，请到「我的登记」查看 |

每种结果下面都列出接口的原始回答：HTTP 状态码，加上成功响应里的 `status` 或错误响应里的 `code`（没有 `code` 的错误只显示状态码），方便对照上文的接口说明。

「我的登记」用 `/me` 返回的 `verifying` 字段区分核对模式：

- 核对模式下的 `PROCESSING` 显示「处理中 · 核对中」，不显示款式。
- 核对模式下的 `NOT_REGISTERED` 显示「名单里暂时没有 · 系统核对中」，并说明：刚提交过的话，记录可能还在路上；没提交过的话，可以直接登记。

### 开抽前检查面板

面板最上面先给结论：「可以开抽」或「还不能开抽」，后面列出后端给的原因。下面几张卡片依次是：

- 截止和静置期：两项各自是否满足，按 Redis 时钟计算。
- 登记名单：大字显示库里的登记数，开抽以它为准。旁边的 Redis BITCOUNT 标着「只用于监控，不参与判断」，并写明比库里多几个或少几个。
- 主队列、死信队列：ready 和 unacked。
- Stream：pending、未投递、死信这三个数。当前不是 REDIS_STREAM 模式时也显示，因为一样要排空。

数字是 0 时显示绿色，大于 0 时显示橙色，查询失败时显示「—」和错误信息。

### 外壳

后端加了一个不用登录的 `GET /api/skin`，返回配置项 `fairdrop.skin`，比如 `{"skin":"trendy-toy"}`。前端按这个 id 选外壳。

- 潮玩外壳的文案、主题色（浅色和深色两套 Ant Design token）和封面图形，都在 `web/src/skins/trendy-toy.ts` 里。
- 加一个外壳只需在 `web/src/skins/` 下加一个文件，默认导出一个 `Skin`，`id` 和后端的 `fairdrop.skin` 一致。`index.ts` 会自动收进来。
- 后端返回的 id 在前端找不到时，退回潮玩外壳，并在页脚说明。

### 登录状态和隐私

- token 放在 sessionStorage 里，关掉标签页就退出登录。
- 任何接口返回 401 时，前端清掉 token，跳到 `/login?expired=1&redirect=<原页面>`。
- 前端不往 console 打印验证码和 token：ESLint 的 `no-console` 设成报错，单元测试和走查脚本也会检查 console 输出。
- 顶栏和「我的登记」里的手机号，用的是后端打过码的版本。

### 可用性

- 375px 宽的屏幕上没有横向滚动，走查脚本截每张图时都会检查。
- 深色模式跟随系统设置。
- 能用键盘完成全部操作：有「跳到正文」链接，焦点有明显的描边，表单项都有标签。

### 脚本

| 命令 | 做什么 |
|---|---|
| `npm run dev` | 开发服务器，5173 端口 |
| `npm run lint` | ESLint，警告也算失败。`no-console` 和 `@typescript-eslint/no-deprecated` 都设成报错（Ant Design 6 改了名的旧属性不能用） |
| `npm run typecheck` | `tsc -b --noEmit` |
| `npm test` | Vitest + Testing Library，共 55 个测试。登录页、登记面板、开抽前检查面板，加上时间、服务端时钟、登记结果映射、外壳、接口客户端、管理端导航 |
| `npm run build` | 类型检查后打包到 `web/dist/` |
| `npm run e2e` | Playwright 走查，同时截图，见下文 |

### 走查和截图

`npm run e2e` 用真实的 Chromium 把下面两个流程走一遍，每一步截 1280px 和 375px 两种宽度的图，存到 `docs/screenshots/`：

- 用户端：登录（用键盘操作）→ 没实名就登记，被拒绝 → 实名 → 登记成功 → 马上再点一次，得到处理中，页面自动变成已登记 → 换款式，得到 409。
- 管理端：新建门店 → 新建发售并发布 → 截止前看一次开抽前检查 → 等截止和静置期过去，再看一次。

准备工作：

- 起好 compose 和后端（dev profile）。
- 第一次跑之前执行 `npx playwright install chromium`。
- Vite 没起的话，Playwright 会自己起一个。已经起了的话，设 `FAIRDROP_WEB=http://127.0.0.1:5173`。

走查会往开发库里写数据：几个 170 开头的演示用户、一家示例门店、一场几分钟后截止的示例发售。要等这场发售截止、静置期过去，所以跑一次要几分钟。

脚本里有两处专门为截图做的安排，接口本身没有改：

- **处理中**：消费端收到消息就凑批写库（见配置项 `consumer.receive-timeout` 和 `batch-max-wait`），处理中一闪就过去了，截不到。脚本另开一个 MySQL 会话，用 `LOCK TABLES fd_registration READ` 拿住读锁几秒。这期间消费端写不进库，登记接口照常返回 202，锁放开后就落库。设 `FAIRDROP_E2E_SLOW_CONSUMER=0` 可以关掉。
- **核对模式**：脚本最后执行 `docker restart fairdrop-redis-master-1`。Redis 的 `run_id` 一变，后端就进入核对模式，脚本截下核对中的登记结果和「我的登记」。设 `FAIRDROP_E2E_VERIFY=0` 可以关掉。

管理员号码 60 秒内只能获取一次验证码。连着跑两次时，脚本按 `Retry-After` 等冷却结束。

截图的文件名是 `<序号>-<页面>-<宽度>[-dark].png`：

| 序号 | 截的是 |
|---|---|
| 01 | 发售列表（另有深色） |
| 02 | 发售详情，未登录 |
| 03、04 | 登录页；获取验证码后，显示 dev 验证码和冷却倒计时 |
| 05 | 没实名就登记：403 和「去实名」 |
| 06 | 实名认证 |
| 07、08 | 立刻再点得到 202 处理中；自动变成「处理完成：已登记」（08 另有深色） |
| 09 | 换款式：409，显示第一次提交的款式 |
| 10 | 我的登记 |
| 11、12 | 门店管理；新建门店 |
| 13、14 | 新建发售；发布后的发售管理 |
| 15 | 新发售登记成功：200 |
| 16、17 | 开抽前检查，截止前和截止后（都另有深色） |
| 18、19 | 核对模式下的登记结果和「我的登记」 |

## 设计要点

### 表结构

`src/main/resources/db/schema.sql` 一共五张表。表名都加了 `fd_` 前缀，因为 `user` 是 MySQL 关键字，`drop` 是保留字。

| 表 | 主要字段 |
|---|---|
| `fd_user` 用户 | 自增 id、手机号（唯一）、昵称、角色 USER/ADMIN、`real_name_hash`（唯一，允许 NULL） |
| `fd_store` 门店 | 名称（唯一）、x（经度）、y（纬度）、地址、营业开始和结束时间、是否启用 `enabled` |
| `fd_drop` 发售 | 标题、外壳、开放时间、截止时间、抽签时间、付款窗口分钟数、状态 |
| `fd_drop_sku` 发售款式 | 发售 id、款式名、总名额 |
| `fd_registration` 登记 | 发售 id、用户 id、款式 id、受理时间；`(drop_id, user_id)` 唯一索引 |

几个取舍：

- **发售状态只记生命周期**（DRAFT / PUBLISHED / DRAWN / CANCELLED）。「未开始 / 登记中 / 已截止」不落库，由服务端时钟和开放、截止时间现算。这样不需要定时任务去翻状态，也就不会出现定时任务晚跑几秒、截止后还能登记的问题。
- **时间统一用业务时区 Asia/Shanghai**。应用里所有「现在」都来自同一个 `Clock` bean；MySQL 容器的 `default-time-zone` 也是 `+08:00`。
- **登记表有两个时间**：`accepted_at` 是 Redis 受理时的时间，`created_at` 是落库时间。登记走「受理 → MQ → 批量落库」，两者会不同；判断是不是截止前登记的，只看 `accepted_at`。
- **不建外键**：后续要按 user_id 分库分表，外键跨不了分片。
- **用 CHECK 约束兜底**：比如开放时间早于截止时间、名额大于 0、经纬度在 Redis GEO 的合法范围内。

### 外壳扩展点

`com.fairdrop.skin` 下有三个接口。每个外壳为每个接口各提供一个实现，`skin()` 返回外壳 id。

| 接口 | 作用 | 潮玩的实现 | 这一批的状态 |
|---|---|---|---|
| `EligibilityPolicy` | 谁能登记 | 完成实名才能登记 | 已实现，资格检查接口和登记接口在用 |
| `QuotaBucketing` | 名额怎么分桶 | 按款式分，之后改成「款式 × 门店」 | 骨架；抽签、先到先得两章用 |
| `FulfillmentMethod` | 怎么履约 | 到店提货 `STORE_PICKUP` | 骨架；门店分时提货一章用 |

`SkinRegistry` 按配置 `fairdrop.skin` 选实现，默认值是 `trendy-toy`。配置的外壳缺少任何一个实现，或者有两个实现，应用启动时就失败，错误信息里会列出可选的外壳。

加一个外壳的做法：新建 `skin/<外壳>/` 包，为三个接口各写一个 `@Component` 实现，然后改配置 `fairdrop.skin=<外壳 id>`。

### 登录和鉴权

- **验证码**：
  - 6 位，用 `SecureRandom` 生成，5 分钟有效。
  - 同一手机号 60 秒内只能发一次：用 `SET NX EX` 一条命令同时完成判断和记录。
  - 校验和删除在一个 Lua 脚本里原子完成，用过即失效。
  - 最多试错 5 次，超过后这个验证码作废。
  - 三个 key 用 `{手机号}` 作 hash tag，在 Redis Cluster 下落在同一个 slot。
- **Token**：
  - 32 字节随机数，base64url 编码。
  - 在 Redis 里存成 Hash，记录用户 id、昵称、角色。
  - HSET 和 EXPIRE 放在同一个 MULTI 里，不会留下没有过期时间的 token。
  - 有效期 30 分钟，每次带 token 访问都会续满。
- **双拦截器**：
  - 第一层 `TokenRefreshInterceptor` 拦所有请求，从不拦截。带了有效 token 就续期，并把用户放进 ThreadLocal；`afterCompletion` 里清理 ThreadLocal。
  - 登记接口是异步的（返回 `CompletableFuture`）。请求线程交出去时 `afterCompletion` 不会被调用，所以在 `afterConcurrentHandlingStarted` 里也清一次。异步结果回来后的二次分派（ASYNC）不再查 token、不再判登录：第一次分派已经判过了。
  - 第二层 `LoginRequiredInterceptor` 默认要求登录，只有标了 `@PublicApi` 的接口放行。
- **管理接口**：
  - 路由在 `/api/admin` 下的接口一律要求 ADMIN，不看 `@PublicApi`。
  - 判断依据是 Spring 匹配上的路由模板，不是原始 URL。`/api;x=1/admin/drops`、`/api//admin/drops` 这类写法照样会路由到管理接口，按字符串前缀判断就会被绕过；测试里专门覆盖了这几种写法。
  - 角色在登录时写进 token，改了角色要重新登录才生效。
- **实名**：
  - 证件号先检查格式和校验位，再算 `HMAC-SHA256(服务端密钥, 证件号)` 存进 `real_name_hash`。证件号和姓名明文都不落库，校验失败的响应里也不回显证件号。
  - 不用普通 SHA-256，是因为身份证号的取值空间小，库被拖走后可以逐个枚举还原；HMAC 的密钥不进数据库。
  - 唯一索引保证一证一号；更新条件带 `real_name_hash IS NULL`，保证一号只能实名一次。
  - 演示限制：没有接第三方实名核验服务，只能挡住手误，挡不住编造的号码。

### 管理接口的设计

门店和发售各三层，每层只做一件事：

| 层 | 门店 | 发售和款式 | 做什么 |
|---|---|---|---|
| Controller | `AdminStoreController` | `AdminDropController` | 把请求变成参数（Bean Validation 在这一层），把返回值变成响应 |
| Service | `StoreService` | `AdminDropService` | 事务和规则：什么状态能做什么、错误码 |
| Mapper | `StoreMapper` | `DropMapper`、`DropSkuMapper` | 只有 SQL |

几个取舍：

- **门店只停用、不删除**：后续章节的提货预约、核销记录会按 `store_id` 引用门店，表之间又没有外键（要分库分表）。删了门店，这些记录就查不到门店名和地址了。停用还能恢复，删除不能。代价是停用的门店仍然占着名字（门店名唯一），而且多了一列，开发库要迁移（见上文[用管理接口建一场发售](#用管理接口建一场发售)）。
- **400 和 409 分开**：
  - 400：请求本身不合法。必填、长度、取值范围用 Bean Validation 校验，和表上的 VARCHAR 长度、CHECK 约束保持一致：漏拦的话，数据库拒绝写入，用户拿到的是 500。字段之间的先后关系（营业开始早于结束，开放 < 截止 ≤ 抽签）写成请求对象上的 `@AssertTrue`，走同一个 400。
  - 409：请求没问题，和数据现在的状态冲突，比如重名、不是草稿、发布前检查不过。
- **唯一性交给唯一索引**：门店名、同一场发售里的款式名都是撞上 `uk_store_name`、`uk_drop_sku_name` 之后再转成 409 / 400，不先查一遍「有没有同名的」。两个请求同时查，都查不到，接着都插入，先查后插挡不住。
- **状态变化都是条件更新**：`UPDATE fd_drop SET status = 'PUBLISHED' WHERE id = ? AND status = 'DRAFT'`，影响 1 行才算这一次改成了。判断和修改在同一条语句里，同时来的请求被 InnoDB 行锁排成队，后一个看到的是前一个改完的状态。先 SELECT 状态、在 Java 里判断、再 UPDATE 的话，两个请求可能都读到 DRAFT。改草稿（`AND status = 'DRAFT'`）和取消（`AND status IN ('DRAFT', 'PUBLISHED')`）也一样。测试里 10 个请求同时发布同一场草稿，1 个 200、9 个 409。
- **发布先改状态、再检查**：在同一个事务里，先做上面的条件更新拿到行锁，再按库里的数据检查：时间先后、截止时间还没过（应用的 `Clock`）、至少一个款式、每个款式名额大于 0。检查不过就抛异常，整个事务回滚，状态还是草稿。反过来先检查后更新，检查完、更新前，草稿可能刚被别人清空了款式。
- **事务边界**：
  - 新建草稿：一行发售加 N 行款式，`@Transactional`。款式写入失败（款式名重复），前面写进去的发售跟着回滚。
  - 改草稿：条件更新、删掉旧款式、插入新款式，`@Transactional`。失败时原来的标题和款式都还在。
  - 发布：用 `TransactionTemplate`，因为预热 Redis 要放在事务提交之后，边界得写在方法中间。拆成同一个类里的另一个 `@Transactional` 方法不行：类内部调用不经过 Spring 的代理，注解不生效。
  - 取消，以及门店的所有写操作：都只有一条 SQL，一条语句本身是原子的，不开事务。
  - 测试把 `@Transactional` 去掉试过：两个事务测试都会失败。
- **发布后预热登记窗口**：沿用登记链路的 `RegistrationGate.warm`，登记链路本身没改。放在提交之后：Redis 不归数据库事务管，回滚了也撤不回来。预热失败只记一条 warn，发布照样成功：库里已经是 PUBLISHED，这时报错的话，管理员重试只会拿到「不是草稿」。第一次有人登记时，`tryAccept` 会从库里把窗口补上。
- **已发布的发售整场不能改**：登记按 Redis 里预热好的窗口判时间，改库里的时间 Redis 不会跟着变；款式和名额是用户登记时选的。要改只能取消了重建。
- **取消不动 Redis**：登记接口每次先按库里的状态判断发售是否可见，取消之后直接 404，走不到 Redis。预热过的窗口留着，到期自己过期。
- **分页没用 MyBatis-Plus 的分页插件**：插件要另加依赖，而且没配好时 `selectPage` 不报错，只会悄悄返回全部行、`total` 为 0。现在一页就是两条 SQL，一条 COUNT，一条 `LIMIT ? OFFSET ?`，写在 Mapper 里。`size` 最大 100。
- **代价**：
  - 取消和登记之间有一个很短的空档：取消提交前已经通过了可见检查的登记，照样会被受理、落库。
  - `total` 和这一页是两条语句查的，中间有人新建的话，两者可能差一行。
  - OFFSET 翻得很深会慢，MySQL 要先数过前面的行。管理端数据少，这一版不处理。
  - 发布时判断「截止时间还没过」用的是应用本机的时钟，登记判窗口用的是 Redis 的时钟。两边差几秒的话，离截止只剩几秒时发布的发售，可能一发布就截止了。
  - 改草稿是先删旧款式再插新款式。两个管理员同时改两场 id 相邻的草稿时，删除在索引上加的间隙锁可能互相等待，MySQL 判成死锁、回滚其中一个，现在会回 500，重试一次就好。没有测。

## 登记链路 v1（第 3 章）

第 3 章「登记洪峰与截止对账」的第一版代码，包括登记接口、两种确认模式、批量落库和开抽前检查。压测和 Redis 切主演练的数字见本节最后的[压测和切主演练的结果](#压测和切主演练的结果)。

### 一次登记怎么走

```
POST /api/drops/{dropId}/registrations   {"skuId": 1}
 │
 ├─ 发售对当前外壳可见、款式属于这场发售、用户存在      否 ─► 404 / 400
 ├─ 外壳资格规则（潮玩：完成实名）                      否 ─► 403，不占去重位
 ├─ register.lua：用 Redis 的 TIME 判窗口，SETBIT 去重，记下首次受理的款式和时间
 │     （执行脚本的 Redis 进程换过：进核对模式，下面三种结果都不按 Redis 说成功，见「切主之后：核对模式」）
 │     还没开放 / 已截止 ──────────────────────────────────────► 409
 │     新登记（去重位 0 → 1）：记首次受理，开始重发冷却 ──────┐
 │     去重位本来就是 1，这次换了款式 ─────────────────────────► 409 REGISTRATION_SKU_LOCKED
 │     去重位本来就是 1，款式一样 ─► 查库：有行 ─► 200「你已经登记过这场发售」（款式、时间取库里的）
 │                                       没行，冷却期内 ─► 202（不重发）
 │                                       没行，冷却已过 ─┤（上次没确认上，按首次受理的款式和时间重发）
 │                                                       ▼
 │       截止时刻 = 这次脚本返回 + confirm-timeout；请求线程把发送交给有界线程池，不等发送也不等确认
 │       发送线程：建连、拿通道、写进 socket；写之前已过截止时刻或连接被 broker 阻塞 ─► 不发
 │           截止前确认 ─► 200「登记成功」
 │           nack / 被退回 / 到点没确认 / 发不出去 / 池满 / 连接被阻塞 ─► 202「处理中，请稍后查看」
 ▼
队列 fairdrop.registration ─► 批量消费者：每批最多 500 条，凑一批最多等 1 秒
    ─► 一条多行 INSERT，(drop_id, user_id) 唯一索引兜底，重复的算已存在
    ─► 语句返回（自动提交）之后才 ack
    ├─ 数据类错误（DataIntegrityViolationException）─► 逐条写，只有坏行 nack ─► 死信队列 fairdrop.registration.dlq
    ├─ 其他错误（连不上、超时、死锁、只读 1290、磁盘满……）─► 整批退避重试，200ms 起翻倍、封顶 5 秒，不进死信
    └─ 消息格式不对 ─► nack ─► 死信队列
```

- **窗口用 Redis 的时钟判**：开放、截止时间预热进 Redis（启动时预热已发布、没截止的发售；漏了的在第一次有人登记时从数据库补上）。脚本里 `redis.call('TIME')`，所有应用实例看的是同一个钟。截止时间不含：`now == closesAt` 已经算截止。
- **先判窗口再判去重**：截止后一律拒收，去重位已经在的人也一样。这样截止之后不会再有新消息进队列，开抽前检查才站得住。
- **一人一签用 BitMap**：偏移量就是用户 id（稠密的自增编号），`SETBIT` 返回旧值，判断和记录是同一条命令。BitMap 的大小按最大用户 id 算，用户 id 到 1000 万时约 1.2MB（按 1 位一个用户算出来的，没有实测）。
- **首次受理记录**：去重位只说明「受理过」，不说明受理的是哪个款式。新登记时同一个脚本里 `HSET reg:{dropId}:first <userId> "<skuId>:<受理毫秒>"`。之后的重发、「已登记」的回显、`/me` 的 PROCESSING 都用这一份，不用这次请求带来的款式和时间；这次请求换了款式，一律 409 `REGISTRATION_SKU_LOCKED`。不这样做的话，A 款的消息还在队列里排着时改选 B 款，重发 B 款拿到确认、回 200「登记成功 B」，库里留下的却是先落库的 A。
  - 这个 Hash 每个受理过的用户占一个字段，比 BitMap 大得多。实测（2026-11-28，Redis 7.4.12，`MEMORY USAGE <key> SAMPLES 0`，字段是用户 id 1..N，值是 `"<款式 id>:<13 位毫秒>"`，超过 512 个字段后是 hashtable 编码）：1000 人 64,312 字节，10 万人 7,172,984 字节；同样 10 万人的 BitMap 是 16,448 字节。更大的规模没有测。截止 30 天后和窗口、去重位一起过期。
- **切主之后：核对模式**（只有 BROKER_CONFIRM）：首次受理记录和去重位都在 Redis 里，切主时新主会少掉最近几百毫秒的写入。这些人换一个款式再提交，新主把这次当成新登记，确认后回 200「登记成功 B」，库里留下的却是先落库的 A：A 要么已经落库，要么还在队列里排在 B 前面。修复前的演练里，1795 个丢了去重位的人换款式，1795 人都是这样。新主自己分不清「真的新」和「丢了」，所以换了 Redis 进程之后，Redis 说的「新登记」和首次受理记录都不拿来回答成功：
  - **怎么发现换了进程**：登记窗口里记着 `runId`，是这场发售的数据一直写在哪个 Redis 进程上。脚本每次先读 `INFO server` 里的 `run_id`，和它不一样（切过主，或者重启过），就把 `runId` 改成当前进程、`verifySince` 记成现在，这场发售进入核对模式。核对期间又切了一次主也一样重记。预热不改这两个字段；窗口不在、库里却已经有这场发售的登记时，预热直接从核对模式开始。
  - **核对模式下怎么回答**：新登记照常发消息，确认了也只回 202，不带款式和时间，不查库。去重位已经在的提交先查库：有行就按行回答，款式一样 200「已登记」，不一样 409、提示里是库里的款式；没有行时，换了款式 409、不点名款式，款式一样照常重发（冷却期内不发），确认了也只回 202。`/me` 不回显 Redis 里的款式。库里的一行写进去就不会再变，它就是最终款式。
  - **怎么退出**：`RegistrationVerifyRecovery` 每 5 秒检查一次：窗口记的是当前进程、从 `verifySince` 起过了 `settle-after-close`、主队列和死信队列都排空（和开抽前检查同一套查法）。满足了就按库把去重位和首次受理记录重建一遍（覆盖），再由 `verify_leave.lua` 核对 `verifySince` 和进程都没变之后删掉 `verifySince`。退出之后又按 Redis 回答。
  - 为什么不只是「新登记先查库」：A 还在队列里没落库时，查库查不到，B 照样拿到 200。别的做法和不选的原因见 [第 3 章课程文档](course/03-registration.md) 2.5 节「切主之后：核对模式」。
- **重发冷却**：同一个人一个 `confirm-timeout` 内最多发一条消息。新登记时同一个脚本里 `SET reg:{dropId}:resend:<userId> 1 PX <confirm-timeout>`，冷却从首次发送就开始；去重位已经在、库里没行时，脚本 `SET ... NX PX <confirm-timeout>`，拿到才重发，拿不到直接 202。冷却期内上一条要么还在等确认、要么已经在队列里，再发一条没有用；队列积压时不限的话，同一个人每点一次就多一条持久化消息。实测一个冷却 key 占 72 字节，到点自己过期。
- **受理时间是 Redis 的时间**：Lua 返回的时间随消息一起走，落库成 `accepted_at`；`created_at` 是落库时间。重发带的是首次受理的时间。
- **请求线程既不等确认，也不发送**：接口返回 `CompletableFuture`。发送在有界线程池里做（`publisher.threads` 个线程，队列 `publisher.queue-capacity`，都满了直接 202）。原因是 `CachingConnectionFactory` 在一把锁里新建连接：连接断了、新连接又握手不回时，并发的请求会在这把锁上排队，每个都要耗完 amqp-client 默认 10 秒的握手超时，Tomcat 线程被一起占住。
- **截止时刻从受理那一刻算**：截止时刻 = `register.lua` 返回时的 `System.nanoTime()` + `confirm-timeout`，计时在交给线程池之前就开始。排队、建连、握手、等确认都算在里面，到点没确认就是 202，之后才回来的确认不改结果。发送线程在消息写进 socket 之前再看一次：已经过了截止时刻，或者 broker 正阻塞着发消息的连接，就不发了（日志里有一行「登记消息放弃发送」）。`confirm-timeout` 必须小于 `spring.mvc.async.request-timeout`，否则启动失败。
- **broker 阻塞发消息的连接时直接 202**：内存或磁盘到了水位，broker 会对发消息的连接发 `connection.blocked`。代码在发消息的连接上挂了 `BlockedListener`，收到之后新的登记不再往这条连接里写，直接 202；收到 `connection.unblocked`、连接关闭或重建时清掉这个状态。

### 两种确认模式

配置项 `fairdrop.registration.ack-mode`：

| 模式 | 什么时候告诉用户成功 | 去重位已经在 | 怎么落库 |
|---|---|---|---|
| `BROKER_CONFIRM`（默认） | broker 确认收下持久化消息之后；Redis 切过主之后（核对模式）只有库里有行才说成功 | 换了款式 409；先查库：有行算已登记，没行且冷却已过，按首次受理的内容重发并等确认，冷却期内 202 | RabbitMQ 批量消费者 |
| `REDIS_STREAM`（对照组） | Lua 脚本返回就算，没有核对模式 | 换了款式 409；否则直接回已登记，款式和时间取首次受理记录 | 同一个 Lua 里 XADD，消费组 XREADGROUP 批量读 |

对照组就是原版黑马点评秒杀的做法（Lua 里 `XADD stream.orders`，脚本返回就算下单成功）。用户看到「成功」时，这条登记只在 Redis 主节点的内存里。主节点在复制和落盘之前宕机，用户看到了成功，库里却没有这条登记。切主演练实测过：对照组三次分别丢了 20、113、23 人，BROKER_CONFIRM 三次都是 0，见[压测和切主演练的结果](#压测和切主演练的结果)。

切换到对照组（在本机跑通过）：

```bash
java -jar target/fairdrop-0.1.0-SNAPSHOT.jar --spring.profiles.active=dev --fairdrop.registration.ack-mode=REDIS_STREAM
```

两种模式的消费者都常驻：切换过模式的话，另一条通道里剩下的登记照样会落库，开抽前检查两条通道都看。

### 202 是什么意思

202 只说明「这次没拿到 broker 的确认」，不是失败，也不是成功：

- 到点没确认、等确认时连接断了、broker 回了 nack：消息可能已经进了队列，过一会儿会落库，也可能没进；
- 发不出去（连不上 broker）、被退回（不可路由）、发送线程池和队列都满了、连接正被 broker 阻塞、发送线程拿到通道时已经过了截止时刻：消息没进队列；
- 冷却期内的重复提交：这次没有发消息，上一条可能还在路上；
- 核对模式（Redis 切过主）下的新登记，以及库里还没有行的重复提交：消息照发，确认了也回 202。响应里不带 `skuId`、`acceptedAt`，提示是「处理中，最终款式以「我的登记」为准，请稍后查看」。

服务端日志能分清是哪一种（「未得到 broker 确认，返回 202」那一行的原因，以及「登记消息放弃发送」），用户这边看到的都是同一个 202。这几种情况去重位都已经占上了。所以前端拿到 202 之后，按 `GET /api/drops/{dropId}/registrations/me` 查，这个接口以数据库为准：

| 状态 | 条件 |
|---|---|
| `REGISTERED` | 库里有这条登记 |
| `PROCESSING` | 库里没有，但 Redis 去重位在：在路上，或者上次没确认上。带首次受理的款式和时间；核对模式下不带 |
| `NOT_REGISTERED` | 都没有。核对模式下提示「系统正在核对，刚提交过的请稍后再查」：去重位可能是切主丢的 |

响应里的 `verifying`：核对模式下的 `PROCESSING` 和 `NOT_REGISTERED` 是 `true`，其余都是 `false`（`REGISTERED` 以库为准，核对模式下也是 `false`）。前端靠它区分「核对中」和平常的处理中、未登记，不用从提示文字里猜。

用户再点一次登记（款式要和第一次一样）就会走「去重位已经在 → 查库 → 没行 → 冷却已过 → 重发」，拿到确认就是 200。冷却期内再点还是 202，不会多发消息。截止之前都可以这样补，截止之后不能再补。

### 开抽前检查

`GET /api/admin/drops/{dropId}/draw-readiness`（ADMIN）。下面全部满足，`ready` 才是 `true`；不满足的写进 `reasons`：

1. 按 Redis 时钟已经过了截止时间；
2. 截止后又过了静置期 `settle-after-close`（默认 15 秒）。截止前一瞬间受理的登记，确认可能还没回来，管理 API 的统计也还没刷新。发送的截止时刻最晚是「登记截止 + confirm-timeout」，过了就不再发，所以静置期过后这个应用不会再往队列里送新的登记（已经写进 socket 缓冲区的帧除外，见[已知的不足](#已知的不足)）；
3. 主队列、死信队列的 ready 和 unacked 都是 0（RabbitMQ 管理 API）。ready 还会用 AMQP 被动声明再查一次，取大的那个；
4. 对照组 Stream 的 pending、未投递数、死信长度都是 0；
5. 上面这些都查得到。查不到就当没排空。

响应里还有这场发售的数据库登记数 `dbRegistrations`，以及 Redis `BITCOUNT`。`BITCOUNT` 只用来和数据库对比做监控，不参与判断：202 的人也占着去重位，切主也可能丢位。

队列和 Stream 是所有发售共用的。任何一场发售的消息没排空，这场也判成未就绪：判严了，但不会判松。

**为什么要静置期**：管理 API 的队列统计有延迟。2026-11-28 在本机实测过一次：Apple M1 Pro，Colima 虚拟机 4 vCPU、6GiB，RabbitMQ 4.3.6 单节点。测法是经管理 API 往持久化队列发 1 条持久化消息，每 50ms 查一次 `GET /api/queues/...`，记下 `messages_ready` 变化的时间，每种配置测 10 轮：

| 配置 | 发消息到统计变化 |
|---|---|
| 默认 | 4.23–9.27 秒 |
| `collect_statistics_interval = 1000`（compose 里用的） | 4.14–5.33 秒 |

默认静置期 15 秒 = 确认超时 3 秒 + 统计延迟最长约 5.3 秒 + 余量。测试 profile 里确认超时是 1.5 秒，静置期是 7 秒。核对模式的退出（见上文「切主之后：核对模式」）也等同一个静置期，从进入核对模式那一刻算。

### Redis key 和 RabbitMQ 拓扑

| key | 类型 | 内容 |
|---|---|---|
| `reg:{dropId}:window` | Hash | `opensAtMs`、`closesAtMs`（epoch 毫秒）；`runId`（这场发售的数据写在哪个 Redis 进程上）、`verifySince`（核对模式从什么时候开始，只有 BROKER_CONFIRM 写）；截止后 30 天过期 |
| `reg:{dropId}:bitmap` | BitMap | 去重位，偏移量是用户 id；截止后 30 天过期 |
| `reg:{dropId}:first` | Hash | 首次受理记录：字段是用户 id，值是 `<skuId>:<受理毫秒>`；截止后 30 天过期 |
| `reg:{dropId}:resend:<userId>` | String | 重发冷却，只有 BROKER_CONFIRM 用；`PX` 等于 `confirm-timeout`，到点自己过期 |
| `reg:stream` | Stream | 只有对照组写；字段 `dropId`、`userId`、`skuId`、`acceptedAtMs`；消费组 `fairdrop-registration` |
| `reg:stream:dead` | Stream | 对照组的死信 |

两种模式的脚本都带前四个 key（重发冷却只有 BROKER_CONFIRM 读写），都用 `{dropId}` 作 hash tag，在 Redis Cluster 下落在同一个 slot。对照组多带一个所有发售共用的 `reg:stream`，在 Cluster 下会报 CROSSSLOT，所以对照组只按单机 Redis 用。

这一版之前留下的去重位没有首次受理记录：脚本遇到这种情况，把这一次请求补记成首次受理。

RabbitMQ（启动时自动声明，都是 classic 持久化）：

```
交换机 fairdrop.registration（direct）──registration──► 队列 fairdrop.registration（x-dead-letter-exchange）
交换机 fairdrop.registration.dlx（direct）──registration──► 队列 fairdrop.registration.dlq
```

- 发消息用 correlated publisher confirm，带 `mandatory`。被退回的消息 broker 照样会回 ack，所以代码里把「被退回」判成失败。
- 发消息走单独的连接，broker 到内存或磁盘水位时阻塞的是发消息的连接，消费者不受影响。这条连接上挂了 `BlockedListener`，被阻塞期间登记直接 202。

测试 profile 里交换机和队列名后面都加 `.test`。

### 配置项

`fairdrop.registration` 下：

| 配置 | 默认值 | 说明 |
|---|---|---|
| `ack-mode` | `BROKER_CONFIRM` | 确认模式 |
| `confirm-timeout` | `3s` | 从受理那一刻算，到这个时间还没确认就返回 202（排队、建连、握手、等确认都算在里面）；也是重发冷却的长度 |
| `settle-after-close` | `15s` | 截止后的静置期 |
| `redis-retention` | `30d` | 窗口、去重位、首次受理记录在截止后保留多久 |
| `verify.recovery-interval` | `5s` | 核对模式多久检查一次能不能退出；`0s` 表示不在后台检查（测试 profile 里是 0，测试里手动调） |
| `publisher.threads` / `publisher.queue-capacity` | `8` / `2000` | 发送线程池的线程数和排队上限，都满了直接 202 |
| `consumer.batch-size` | `500` | 每批最多多少条，上限 500；prefetch 跟它一样 |
| `consumer.batch-max-wait` | `1s` | 凑一批最多等多久 |
| `consumer.receive-timeout` | `100ms` | 等下一条超过这个时间，就先把手上的作为一批处理 |
| `consumer.db-retry-backoff` / `db-retry-max-backoff` | `200ms` / `5s` | 库整体写不进去（数据类错误以外的所有错误）时的退避：起始间隔，每次翻倍，封顶。一直重试到写进去，不进死信 |
| `stream.claim-idle` / `max-deliveries` | `30s` / `5` | 对照组：pending 超过 30 秒的认领过来重试，投递满 5 次进死信 |
| `management.url` | dev：`http://127.0.0.1:15674` | RabbitMQ 管理 API；dev 以外用环境变量 `FAIRDROP_RABBITMQ_MANAGEMENT_URL` |

### 走一遍登记

接着用上面「走一遍登录流程」第 2 步拿到的 token。第 4 步登出过的话，这个 token 已经失效，要重新发码登录（同一手机号 60 秒内只能发一次码，等一会儿或者换个手机号）。dev 的种子发售 id 是 1，款式 id 用 `GET /api/drops` 查（新建的数据卷里是 1 和 2）。下面的输出是 2026-11-28 在空数据卷上按顺序跑出来的：

```bash
# 1. 没实名就登记：403
curl -s -H "Authorization: Bearer <token>" -H 'Content-Type: application/json' \
  -d '{"skuId":1}' localhost:8080/api/drops/1/registrations
# {"type":"about:blank","title":"Forbidden","status":403,"detail":"潮玩发售需要先完成实名认证",...,"code":"REAL_NAME_REQUIRED"}

# 2. 绑定实名（演示：只校验格式和校验位）。11010519491231002X 是国标 GB 11643 里的示例号码，一个号码只能绑一个账号，
#    换个账号再试要换号码
curl -s -H "Authorization: Bearer <token>" -H 'Content-Type: application/json' \
  -d '{"realName":"张三","idNumber":"11010519491231002X"}' localhost:8080/api/users/me/real-name
# {"id":2,"nickname":"用户_va9mhk","role":"USER","phone":"139****5678","realNameVerified":true}

# 3. 再登记：200
curl -s -H "Authorization: Bearer <token>" -H 'Content-Type: application/json' \
  -d '{"skuId":1}' localhost:8080/api/drops/1/registrations
# {"status":"REGISTERED","message":"登记成功","dropId":1,"skuId":1,"acceptedAt":"2026-11-28T23:55:35.401"}

# 4. 查自己的登记（以数据库为准）。消费端凑一批最多等 1 秒，刚登记完立刻查可能还是 PROCESSING，过一两秒再查
curl -s -H "Authorization: Bearer <token>" localhost:8080/api/drops/1/registrations/me
# {"dropId":1,"status":"REGISTERED","skuId":1,"acceptedAt":"2026-11-28T23:55:35.401","message":"已登记"}
```

再点一次登记：落库之后是 200 `ALREADY_REGISTERED`（款式和时间取库里的）；换成款式 2 是 409 `REGISTRATION_SKU_LOCKED`。第 3 步之后马上再点（库里还没有这行、又在 3 秒的重发冷却里）会拿到 202「处理中，请稍后查看」，这是预期的，见下文[202 是什么意思](#202-是什么意思)。

管理员查开抽前检查。先按「走一遍登录流程」的第 1、2 步用 `13800000000` 登录，拿到管理员 token：

```bash
curl -s -H "Authorization: Bearer <管理员 token>" localhost:8080/api/admin/drops/1/draw-readiness
# {"dropId":1,"ackMode":"BROKER_CONFIRM",...,"deadlinePassed":false,...,
#  "mainQueue":{"name":"fairdrop.registration","ready":0,"unacked":0,"consumers":1},...,
#  "dbRegistrations":1,"redisBitcount":1,...,"ready":false,"reasons":["还没到截止时间（按 Redis 时钟，还差 166 小时 4 分）"]}
```

种子发售要 7 天后才截止，所以这里 `ready` 一定是 `false`。普通用户的 token 查这个接口是 403，不带 token 是 401。

### 测试怎么模拟故障

集成测试：`RegistrationIntegrationTest`（13 个）、`RegistrationResendIntegrationTest`（4 个）、`PublisherFaultIntegrationTest`（3 个）、`ConsumerDatabaseOutageIntegrationTest`（2 个）、`RedisStreamAckModeIntegrationTest`（4 个）、`RegistrationWriterIntegrationTest`（2 个）、`RegistrationFailoverSkuIntegrationTest`（3 个）、`RegistrationVerifyModeIntegrationTest`（3 个）。都起真实端口的应用，用 HTTP 并发调接口。另有单元测试 `RegistrationWriterTest`（6 个），用假的 Mapper 按顺序抛指定的异常，测写库失败怎么分类。

| 测试 | 做法 | 断言 |
|---|---|---|
| 同一用户并发 200 次 | 200 个线程一起放行 | 响应是 200（成功或已登记）或冷却期内的 202，库里正好 1 行，BITCOUNT 是 1 |
| 1000 个用户并发 | 200 个线程跑 1000 个请求 | 全部 200，库里正好 1000 行；抽一行看，`accepted_at` 就是接口返回的受理时间 |
| 截止后 | 发售 3 秒后截止，等 Redis 时钟过了截止时间 | 新用户和已登记的人都是 409 |
| broker 确认失败 | 临时解绑主队列，消息不可路由被退回 | 202 和「处理中，请稍后查看」，`/me` 是 PROCESSING；恢复绑定、等过重发冷却后同一用户重试是 200，随后落库 |
| broker 断开 | Toxiproxy 禁用 `rabbitmq-app` | 202，库里没有；恢复、消费者重连、等过重发冷却后同一用户重试是 200，随后落库 |
| 确认超时 | Toxiproxy 给 `rabbitmq-app` 加 3000ms 下行延迟，超过测试里的 1.5 秒确认超时 | 202；延迟去掉后消息照样落库，重试回「已登记」 |
| 开抽前检查 | 停掉消费者再登记 20 人，等过了截止和静置期 | 没排空时 `ready=false`；启动消费者、排空后 `ready=true`，库里 20 行 |
| 死信 | 往主队列直接塞格式不对的消息 | 进死信队列，开抽前检查是 false |
| 对照组 | `ack-mode=REDIS_STREAM` 单独一个上下文 | 50 人并发立刻成功、经 Stream 落库；停掉 Stream 消费者时开抽前检查看到未投递数 |
| 排队时换款式 | 停掉消费者，先登记 A 款，再提交 B 款 | 409 `REGISTRATION_SKU_LOCKED`；启动消费者后库里是 A 款、首次受理的时间 |
| 202 之后换款式 | 解绑主队列让 A 款被退回（202），恢复后提交 B 款，再提交 A 款 | B 款 409；A 款 200，落库的受理时间是第一次的 |
| 丢位后换款式（第一条还在排队） | 停掉消费者登记 A 款（200）；删掉这个人的去重位、首次受理记录、重发冷却，窗口的 `runId` 改成另一个（模拟切主）；提交 B 款，过了冷却再提交一次 B 款，再启动消费者 | 两次 B 都是 202、不带款式（改之前第一次 B 就回了 200「登记成功 B」）；库里是 A；之后 B 款 409、提示里是 A，A 款 200「已登记」 |
| 丢位后换款式（第一条已落库） | 同上，但等 A 落库之后再换 | 第一次 B 是 202，再提交 409、提示里是 A（改之前回 200「登记成功 B」） |
| 核对模式下的新用户 | 窗口的 `runId` 改成另一个，新用户登记 | 202「最终款式以「我的登记」为准」、不带款式（改之前 200）；落库后 `/me` 是 REGISTERED，再提交是 200「已登记」 |
| 退出核对模式 | 停掉消费者，丢位后换款式，过了 7 秒静置期再检查；启动消费者、排空后再检查 | 没排空时不退出，首次受理记录还是 B；排空后退出，记录按库改回 A，窗口认下当前进程；之后 B 款 409、提示里是 A，新用户 200 |
| 窗口不在、库里有登记 | 登记一人落库后删掉登记窗口，再来一个新用户 | 预热直接进核对模式，新用户 202；落过库的人再提交 200「已登记」 |
| 退出脚本的核对 | 进核对模式后把窗口的 `runId` 再改成另一个进程 | 拿当前进程退出被拒；下一次登记把 `verifySince` 重记成更晚的时间；拿旧的 `verifySince`、或者换了进程都退不出 |
| 冷却期内重试 | 停掉消费者登记一次，冷却期内再提交 | 202，主队列只有 1 条（改之前回 200，又发了一条）；冷却过后再提交重发 1 条，200 |
| 同一用户并发 200 次（队列积压） | 停掉消费者，200 个线程一起提交 | 发出的消息数不超过「这一波用时 ÷ 冷却期 + 1」（改之前 429ms 内发了 200 条，冷却期 1.5 秒） |
| 握手不回 | 先禁用代理断开连接，加 Toxiproxy `timeout` 毒性（broker 发回的数据全部扣住）再启用；5 人登记，同时调一个不碰 MQ 的接口 | 5 个都是 202，每个都在 `confirm-timeout + 1 秒` 内返回（改之前第一个响应要 10 秒多）；`/me` 1 秒内返回 |
| 重连太慢 | 断开连接，给下行加 600ms 延迟后启用，建连要好几个来回 | 202 且在 `confirm-timeout + 1 秒` 内返回（改之前 10 秒多之后回 200）；这条消息没发，排空后库里没有，重试 200 |
| broker 阻塞发消息的连接 | `rabbitmqctl set_vm_memory_high_watermark absolute 1MB` 触发内存告警 | 收到 `connection.blocked` 之后的登记 500ms 内回 202（改之前等到 HTTP 客户端 30 秒超时）；解除告警后这条消息不会冒出来，重试 200 |
| 库只读（RabbitMQ） | root 执行 `SET GLOBAL read_only = ON`，5 人登记 | 都是 200；3 秒内死信队列一条都没有、库里 0 行（改之前 5 条全进死信）；改回可写后自己落库 |
| 库只读（对照组） | 同上，走 Stream | 死信 Stream 一条都没有，改回可写后自己落库 |
| 1290 翻译成什么 | 只读时直接调 Mapper 插入 | 不是 `DataIntegrityViolationException`（实测是 `UncategorizedSQLException`） |

另外还测了：还没开放时拒收；没实名的人被拒且不占去重位；别的发售的款式被拒；登记要登录、开抽前检查要 ADMIN；同一批里有重复行、和库里重复时一条语句就能写进去；整批写不进时，坏行被单独挑出来，其余照样写进去；对照组「已登记」回显首次受理的款式和时间、换款式 409。写库分类的单元测试：连接池满、只读、超时、死锁轮流出现时一直整批重试，不拆开、不判坏行；逐条写时库又写不进了，那一行原地重试；每一行都是数据类错误时不判坏行、接着等；调用方不等了就放弃，什么都不确认。

「改之前」的结果是在修复前的代码上跑同一个测试得到的（2026-11-28，本机 compose）。对照组的只读测试没有在修复前的代码上跑过：旧的写库接口签名不一样，要回退好几个文件才能跑。

### 用 Toxiproxy 干扰 RabbitMQ

下面这些命令都在本机跑通过：

```bash
# 断开：应用到 broker 的连接全部断掉，新连接建不起来
curl -s -X POST localhost:8474/proxies/rabbitmq-app -H 'Content-Type: application/json' -d '{"enabled":false}'
curl -s -X POST localhost:8474/proxies/rabbitmq-app -H 'Content-Type: application/json' -d '{"enabled":true}'

# 确认变慢：broker 发回应用的数据延迟 3000ms（测试里用这个值，测试 profile 的确认超时是 1.5 秒）
curl -s -X POST localhost:8474/proxies/rabbitmq-app/toxics -H 'Content-Type: application/json' \
  -d '{"name":"slow_confirm","type":"latency","stream":"downstream","attributes":{"latency":3000}}'
curl -s -X DELETE localhost:8474/proxies/rabbitmq-app/toxics/slow_confirm

# 握手不回：broker 发回应用的数据全部扣住（timeout 为 0 表示一直不关连接）。
# 先禁用再启用，断开现有连接，新连接 TCP 能连上，但等不到 AMQP 的 connection.start
curl -s -X POST localhost:8474/proxies/rabbitmq-app -H 'Content-Type: application/json' -d '{"enabled":false}'
curl -s -X POST localhost:8474/proxies/rabbitmq-app/toxics -H 'Content-Type: application/json' \
  -d '{"name":"hang","type":"timeout","stream":"downstream","attributes":{"timeout":0}}'
curl -s -X POST localhost:8474/proxies/rabbitmq-app -H 'Content-Type: application/json' -d '{"enabled":true}'
curl -s -X DELETE localhost:8474/proxies/rabbitmq-app/toxics/hang

# 全部恢复：所有代理重新启用，毒性全部去掉
curl -s -X POST localhost:8474/reset
```

代理禁用后，宿主机的 26381 端口照样能建 TCP 连接（Docker 的端口转发），随后连接被关掉。应用看到的是 AMQP 握手阶段的 `EOFException`，登记返回 202。

想绕过代理直连 broker，启动应用时设 `SPRING_RABBITMQ_PORT=15673`。

### 已知的不足

- **每次登记多 3 次按主键查库**：查发售、款式、用户。洪峰时应该走缓存，留到「发售页缓存」一章。
- **重发限了频，但没有限到零**：同一个人每个冷却期（`confirm-timeout`）最多发一条。队列积压得比冷却期久时，冷却过了还会再发，消费端的唯一索引把重复的吸收掉。冷却期内的 202 不说明上一条的情况。
- **确定失败时也要等满冷却期**：被退回、连不上这类「肯定没进队列」的失败，没有提前清掉冷却 key，用户要等满一个冷却期才能重发。清掉它要处理和下一次重发之间的竞态，这一版没做。
- **换款式的 409 不会自己解开**：款式在首次受理时就定了。即使第一次是 202、消息根本没进队列，也只能按原来的款式重新提交，`/me` 返回原来的款式，409 的提示里也写了。要允许改款式，得另做一个改款接口。
- **切主之后的核对模式靠几个前提**：「Redis 丢了去重位和首次受理记录时，换款式又能拿到 200」已经修了（见上文「切主之后：核对模式」；演练里修复前 1795 人拿到错误的 200，修复后三次都是 0）。修法默认了这几件事，不满足时还是会错：
  - 切主前的消息先于切主后的消息落库。现在是单队列、消费者并发 1；改成多个消费者，或者消息被退回重投打乱了顺序，就不成立；
  - 登记窗口在切主前已经复制到从节点。开放前预热就是这样；窗口要是第一次有人登记时才懒加载的、又在复制延迟内切了主，新主上没有窗口、库里也还没有行，会被当成一场新发售；
  - 旧主不会回来。脑裂时应用要是又连回旧主，脚本看到的是旧主自己的 `run_id`，不会进核对模式；
  - 已经写进 socket 缓冲区、超时之后才到 broker 的帧（下面「发送挪出了请求线程」那条），也可能比退出核对模式还晚落库。
- **核对模式的代价落在用户身上**：从切主到退出，新登记一律 202，要再提交一次才拿到 200。退出要等主队列和死信队列都排空，洪峰里一直排不空，演练里核对模式一直持续到洪峰结束（修复后三次持续 93–229 秒，最后一个人拿到 200 比主轮结束晚 85–133 秒，修复前主轮一结束就都拿到了）。死信队列是所有发售共用的，一条死信没处理，所有在核对模式里的发售都退不出来。Redis 正常重启（`run_id` 也会变）也会进核对模式。
- **退出核对模式时，整场发售的登记一次读进内存**：按库重建用的 `findAllByDrop` 不分页，10 万行时没有问题，更大的规模没测。
- **对照组没有核对模式**：对照组的定位就是原版做法，Lua 返回即成功。核对模式要求切主后先不说成功，等于改掉了这个本质，所以没加。对照组切主时本来就会「告诉了成功却不在名单里」（演练 20–113 人），丢位后换款式只是它的另一种表现。同样的演练测了一次（`redis-stream-drill-skuswitch-run1`）：313 人都有一个和库里不一样的 200，其中 52 人是主轮那次 200 错了（第一条跟着旧主丢了，换款式的那条落了库）。
- **首次受理记录占内存**：比 BitMap 大得多，实测 10 万人约 7.2MB（条件见上文「首次受理记录」）。
- **开抽前检查是全局的**：队列和 Stream 所有发售共用，一场发售没排空，所有发售都不 ready。
- **发送挪出了请求线程，还剩两个口子**：
  - 已经写进 socket 缓冲区的帧收不回来。broker 阻塞连接、网络卡住时，这些消息可能在恢复之后才进队列，甚至在静置期之后。用户那边早就拿到了 202，`/me` 会从 PROCESSING 变成 REGISTERED；但开抽前检查如果恰好在这之前判了 ready，这条登记就赶不上抽签。
  - 池里的线程可能卡在建连握手（amqp-client 默认 10 秒）或者通道的同步调用上。8 个线程全卡住时，新的登记在队列里排着，到点回 202；2000 的队列也排满之后直接回 202，直到连接恢复。请求线程不会被占住。
- **库写不进去时一直重试，没有上限**：数据类错误以外的错误都按「库暂时写不进去」处理，包括其实不会自己好的那种（比如 SQL 写错、账号权限被收回）。这时消费者一直卡着，开抽前检查一直是 false，只有日志里的 warn，现在没有告警。
- **对照组多实例时，长时间停库可能把消息送进死信**：单实例时消费线程卡在写库里，不会认领 pending 消息；多实例时，别的实例会把 pending 超过 `claim-idle` 的消息 XCLAIM 过去，每认领一次投递次数加 1，实例够多、停得够久就会到 `max-deliveries`，进死信 Stream。没有测。
- **改了发售时间，Redis 里的窗口不会自动跟着变**：管理接口只能改草稿，草稿还没有预热进 Redis；发布之后整场不能改，要改只能取消了重建（见[管理接口的设计](#管理接口的设计)）。能改已发布发售截止时间的只有 bench profile 的提前截止接口，它改完调了 `RegistrationGate.warm`。以后要加「改已发布发售的时间」，也要在改完之后调它。
- **截止前最后几秒拿到 202、又没来得及重试的人，这次登记就没了**：去重位占着，库里没有，`/me` 一直是 PROCESSING。截止前一个冷却期内拿到 202 的人，冷却过了也已经截止，重试不了。排空之后，开抽前检查里 `redisBitcount` 减 `dbRegistrations` 就是这类人数（切主丢过位的话会偏小），现在只展示、不告警。
- **死信没有重放工具**：死信队列不空时开抽前检查一直是 false，现在只能人工处理。
- **单节点 classic 队列**：确认只说明这一个节点写了盘。生产上应该是三节点集群 + quorum 队列。
- **压测数字受本机环境限制**：所有压测档位都把宿主机 CPU 压满了（平均 94%–97%），QPS 是这台笔记本加容器虚拟机的上限，不是 MySQL 或 Redis 的上限。在这个吞吐下消费端一直跟得上，「截止后积压多久排空」没测出有意义的数字。

### 压测和切主演练的结果

2026-11-28 在作者机器上测。条件：

- 宿主机 Apple M1 Pro 10 核 16GB；
- 中间件在 Colima 虚拟机里，4 vCPU、6GiB；
- 应用和压测客户端都跑在宿主机上（JDK 21，`-Xms2g -Xmx2g`），应用配置全部用默认值；
- 每轮 10 万个不同用户各登记一次。

原始结果在 `bench/results/<结果目录>/summary.json`，`python3 -I bench/summarize.py` 把它们打成表。

| 测什么 | BROKER_CONFIRM | REDIS_STREAM（对照组） |
|---|---|---|
| 并发 50：QPS / P99 | 1608 / 86.8ms | 1861 / 83.2ms |
| 并发 200：QPS / P99 | 1462 / 489.5ms | 1861 / 366.1ms |
| 并发 500：QPS / P99 | 1505 / 830.5ms | 1884 / 542.1ms |
| 错误率、202 | 都是 0 | 都是 0 |
| 截止后库里行数 | 每轮正好 100000 | 每轮正好 100000 |
| 截止后开抽前检查变成 ready | 15.3 秒左右（静置期 15 秒） | 15.1–15.2 秒 |
| 切主演练：告诉了成功却不在名单里（三次） | **0、0、0** | **20、113、23** |
| 切主演练：新主上少掉的去重位（三次） | 1548、1281、1657 | 1619、2001、1933 |
| 丢位后换款式：回了 200、款式和库里不一样（2026-11-29） | 修复前 **1795**；修复后三次 **0、0、0** | **313**（一次，不改） |

切主演练的条件：

- 复制链路加 1000ms 延迟（Toxiproxy latency 毒性，实测心跳延迟 P50 1010–1036ms）；
- 并发 200，主轮第 20 秒切主；
- 先禁用 `redis-app` 和 `redis-replication` 两个代理，把旧主隔离，再 `docker kill` 它，然后从节点 `REPLICAOF NO ONE`，最后把代理切到新主。

**为什么要先断开复制链路**：实测只 kill 主节点时，压在 Toxiproxy 延迟里的复制数据照样会送到从节点，延迟窗口不会丢数据（`bench/results/leak-check/result.txt`）。

**怎么理解这几个数**：

- 对照组每次丢的人数，都正好等于切主那一刻旧主上 Stream 还没投递给消费者的条数；
- 对照组新主上少了 1619–2001 个去重位，这些人都有风险，实际丢多少取决于消费者落后多少；
- BROKER_CONFIRM 同样丢了上千个去重位，但名单的来源在 RabbitMQ 和 MySQL 里，一条都没少。

上面除了最后一行，都是 2026-11-28 在加核对模式之前测的。

**丢位后换款式**（2026-11-29，`bench/drill.sh … --sku-switch`）：切主演练的条件不变，代理切到新主后，让新主上丢了去重位的人马上换一个款式再提交，对账时多比一列款式。结果目录是 `bench/results/broker-confirm-drill-skuswitch-{before1,after1,after2,after3}` 和 `redis-stream-drill-skuswitch-run1`：

- 修复前，丢了位的 1795 人换款式都拿到了 200「登记成功」和新款式，库里是第一次的款式；
- 修复后三次，丢了位的人分别是 1082、582、353，换款式时都是 202（after2、after3 各有 1 人 409），回了 200、款式和库里不一样的都是 0；
- 代价是切主后到退出核对模式前，新登记都是 202，要补登一轮才拿到 200「已登记」：最后一个人拿到 200 比主轮结束晚了 85.5–133.1 秒；
- 这几次演练时宿主机上还有别的负载，绝对 QPS 不能和上表比，细节见 `bench/REPORT.md` 4.5 节和第 3 章 3.3 节；
- 不切主时，修复前后的 jar 背靠背各跑了两次 10 万人并发 200（`bench/results/broker-confirm-ab{,2}-*-c200`）：两对方向相反（1267 对 1028、1147 对 359 QPS），宿主机的波动比差别大，测不出端到端的差别。不切主时一次登记还是一次脚本调用，脚本里多一次 `INFO server`，单测脚本每次多 6.5–10.3 微秒（`bench/results/info-cost/result.txt`）。

**`bench` profile 只用于压测**，必须和 `dev` 一起开（`--spring.profiles.active=dev,bench`），单独开会启动失败。打开后应用会多两样东西，数据都和开发环境分开（库 `fairdrop_bench`、Redis db 2、名字带 `.bench` 的队列）：

- **`BenchSeeder`**：批量准备已实名的压测用户（手机号 170 开头，实名哈希是假的），并给每人签一个 token，写到 `bench/out/`（不进 git）；
- **`/api/admin/bench/drops`**：建发售、提前截止的接口，要 ADMIN。

压测脚本会做这几件事，只能在本机开发环境上跑：

- 重建 `fairdrop_bench`；
- 清空 Redis db 2；
- 改 Toxiproxy；
- kill Redis 主节点。

```bash
bench/run-load-suite.sh BROKER_CONFIRM          # 冒烟 → 预热 → 10 万人并发 200 → 并发 500
bench/run-load-suite.sh REDIS_STREAM
bench/leak-check.sh                             # 只 kill 主节点会不会丢
bench/drill.sh BROKER_CONFIRM 1000 20 200 100000 run1   # 模式、复制延迟 ms、第几秒切主、并发、用户数、后缀
bench/drill.sh REDIS_STREAM   1000 20 200 100000 run1
bench/drill.sh BROKER_CONFIRM 1000 20 200 100000 skuswitch-after1 --sku-switch   # 丢位后换款式
python3 -I bench/summarize.py
```

## 和黑马点评的差异

| 原版的问题 | 本仓库的处理 | 验证方式 |
|---|---|---|
| 匿名用户能调用管理接口（拦截器里排除了 `/shop/**`、`/voucher/**` 等路径） | 默认拒绝，`@PublicApi` 显式放行；`/api/admin` 下按路由模板要求 ADMIN | `AdminAccessIntegrationTest`：匿名 401、普通用户 403、管理员 200，路径变形不能绕过 |
| 上传接口可以路径穿越 | 这一批没有上传接口。计划：以后加上传时，文件名由服务端生成，不使用用户传入的路径 | — |
| 逻辑过期缓存未命中时直接返回 null，改一次商户详情页就显示「店铺不存在」 | 这一批还没有缓存工具，留到「发售页缓存」一章；那一章的要求是未命中时回源重建，不返回 null | — |
| 写死 Windows 路径（`D:\...`） | 不读写本地文件；连接信息走 profile 和环境变量 | — |
| 验证码打到日志里 | 任何环境都不打日志；dev 只把验证码放进响应，并标明仅限 dev | `DevProfileIntegrationTest` 抓取测试期间的控制台输出，断言里面没有验证码和 token |
| 登出不删 token | 登出时 `DEL` 掉 token | `AuthFlowIntegrationTest`：登出后 Redis key 消失，同一 token 返回 401 |
| 秒杀下单在 Lua 里 `XADD stream.orders`，脚本返回就告诉用户成功，这时订单只在 Redis 内存里 | 默认等 RabbitMQ 确认收下持久化消息才算成功，确认不到返回 202「处理中」；原版做法保留成对照组 `REDIS_STREAM` | `RegistrationIntegrationTest`：不可路由、broker 断开、确认超时都返回 202，恢复后重试成功；`RedisStreamAckModeIntegrationTest` 跑对照组 |
| 秒杀时间窗在 Lua 外面用应用本机的 `LocalDateTime.now()` 判：多个实例的时钟不一致，截止点就不一致；判完到执行 Lua 之间还隔着一次查库 | 登记窗口在同一个 Lua 里按 Redis 的 `TIME` 判，和去重是一个原子操作 | `RegistrationIntegrationTest`：等 Redis 时钟过了截止时间，新登记和重复登记都是 409 |

另外改掉的几处：

- 验证码有发送限频、一次性使用、试错上限。
- ThreadLocal 在 `afterCompletion` 里清理，有测试覆盖。
- Lua 脚本文件名全小写：原版的 `unlock.lua` 和 `unLock.lua` 大小写不一致，打成 jar 或在 Linux 上会找不到。
- 公共配置里没有数据库密码。

## Redis 主从切换演练的准备

演练已经做过，结果见上文[压测和切主演练的结果](#压测和切主演练的结果)，脚本是 `bench/drill.sh`。拓扑如下：

```
应用 ──► toxiproxy:26379（redis-app）──────────► redis-master:6379
redis-replica ──► toxiproxy:26380（redis-replication）──► redis-master:6379
```

- **从节点经代理复制**：给 `redis-replication` 加延迟，就能模拟复制落后。这时主节点宕机，还没同步过去的写入就丢了。
- **应用经代理连主**：切主时只改代理的 upstream，应用配置不用动。

下面这些命令都在本机跑通过。

```bash
# 查看代理
curl -s localhost:8474/proxies

# 1. 注入复制延迟：主节点发往从节点的数据延迟 1500ms
curl -s -X POST localhost:8474/proxies/redis-replication/toxics \
  -H 'Content-Type: application/json' \
  -d '{"name":"repl_latency","type":"latency","stream":"downstream","attributes":{"latency":1500}}'
# 实测：经 26379 写入一个 key，立刻在 16380（从节点）读不到；2.5 秒后读到
curl -s -X DELETE localhost:8474/proxies/redis-replication/toxics/repl_latency   # 去掉延迟

# 2. 切到新主：把从节点提升为主，再把应用的代理指向它
docker compose exec redis-replica redis-cli REPLICAOF NO ONE
curl -s -X POST localhost:8474/proxies/redis-app \
  -H 'Content-Type: application/json' -d '{"upstream":"redis-replica:6379"}'
# 实测：之后经 26379 写入的 key 出现在 16380，16379（旧主）上没有
# 应用运行中切换也实测过：代理断开已有连接，Lettuce 日志出现 Reconnecting / Reconnected，
# 之后的请求落到新主。登出删除的 token 在新主上没了，旧主上还在：这就是旧主数据分叉

# 3. 恢复原状：重建代理（重新读取配置文件）和从节点（重新从主节点全量同步）
docker compose up -d --wait --force-recreate toxiproxy redis-replica
```

想绕过代理直连主节点，启动应用时设 `SPRING_DATA_REDIS_PORT=16379`。

## 常见问题

- **改了 `schema.sql`，开发库没变化**：MySQL 初始化脚本只在空数据卷上执行，要 `docker compose down -v` 再 `up`。测试库不受影响，每次跑测试都会重建。
- **端口被占用**：端口是课程统一规定的，先停掉占用这些端口的其他程序。
- **Maven 配了公司内网镜像，下载卡住**：本项目的依赖全部能从 Maven Central 解析。可以临时用一份不带 mirror 的 settings，比如存成 `~/central-settings.xml`：

  ```xml
  <settings xmlns="http://maven.apache.org/SETTINGS/1.0.0">
    <mirrors/>
  </settings>
  ```

  然后 `mvn -s ~/central-settings.xml test`，打包和 `spring-boot:run` 也一样加 `-s`。想和平时的本地仓库分开，可以再加一行 `<localRepository>某个目录</localRepository>`。
- **本机没有 `docker compose` 子命令**：用独立的 `docker-compose` 命令（比如 Homebrew 装的），参数一样。
