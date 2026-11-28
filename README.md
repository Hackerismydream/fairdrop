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

这是项目基线（第 0 章），包括：

- Maven 工程
- docker compose 开发环境
- 表结构和 dev 种子数据
- 外壳扩展点：潮玩的资格规则已实现，另外两个只有骨架
- 短信验证码登录、双拦截器、管理接口鉴权
- 实名绑定（只存哈希）

还没有的：登记接口和登记洪峰处理、抽签、支付与递补、先到先得、门店分时提货、缓存、分库分表、分布式 ID、AI 部分。这些在后续章节一章章加上。

## 技术栈和版本

| 组件 | 版本 | 说明 |
|---|---|---|
| JDK | 语法基线 17（`maven.compiler.release=17`） | 本机用 JDK 21 编译和运行也可以 |
| Spring Boot | 3.5.16 | 写这份代码时 Maven Central 上最新的 3.5 补丁版 |
| Spring Framework | 6.2.19 | 随 Boot |
| MyBatis-Plus | 3.5.18.1（`mybatis-plus-spring-boot3-starter`） | 带的 MyBatis 3.5.19、mybatis-spring 3.0.6 |
| MySQL Connector/J | 9.7.0 | 随 Boot BOM |
| Lettuce / Spring Data Redis | 6.6.0 / 3.5.13 | 随 Boot |
| Spring AMQP / amqp-client | 3.2.12 / 5.25.0 | 随 Boot；这一批还没有收发消息 |
| MySQL | 8.4.13 | 镜像 `mysql:8.4.13` |
| Redis | 7.4.12 | 镜像 `redis:7.4.12`，一主一从 |
| RabbitMQ | 4.3.6 | 镜像 `rabbitmq:4.3.6-management` |
| Toxiproxy | 2.13.0 | 镜像 `ghcr.io/shopify/toxiproxy:2.13.0` |

## 目录结构

```
fairdrop/
├── pom.xml
├── docker-compose.yml                 # MySQL、Redis 主从、RabbitMQ、Toxiproxy
├── docker/
│   ├── mysql/init/00-databases.sql    # 建测试库 fairdrop_test 并授权
│   ├── rabbitmq/20-fairdrop.conf      # 内存水位
│   └── toxiproxy/toxiproxy.json       # 两个代理：redis-app、redis-replication
└── src/
    ├── main/
    │   ├── java/com/fairdrop/
    │   │   ├── FairdropApplication.java
    │   │   ├── auth/                  # 登录：验证码、token、双拦截器、@PublicApi
    │   │   │   └── sms/               # 短信通道（dev 回显 / 未配置时返回 503）
    │   │   ├── user/                  # 用户、当前用户接口、实名绑定（HMAC）
    │   │   ├── store/                 # 门店
    │   │   ├── drop/                  # 发售、款式、公开列表、资格检查、管理端列表
    │   │   ├── skin/                  # 三个扩展点接口 + SkinRegistry
    │   │   │   └── trendytoy/         # 潮玩外壳的实现
    │   │   ├── dev/                   # dev profile 的种子数据
    │   │   ├── config/                # 配置项、Clock、拦截器注册
    │   │   └── common/                # 业务异常、统一错误响应
    │   └── resources/
    │       ├── application.yml        # 公共配置（不含连接信息）
    │       ├── application-dev.yml    # 本地开发连接信息
    │       ├── db/schema.sql          # 唯一一份表结构
    │       └── lua/verify_login_code.lua
    └── test/
        ├── java/com/fairdrop/         # 单元测试 + 集成测试（*IntegrationTest）
        └── resources/
            ├── application-test.yml   # 测试库 fairdrop_test、Redis db 1
            └── db/test-drop-tables.sql
```

## 环境要求

- JDK 17 或更高（作者用的是 JDK 21）
- Maven 3.9
- Docker Desktop。每个容器都设了内存上限：MySQL 768MB、Redis 每个 384MB、RabbitMQ 512MB、Toxiproxy 64MB
  - 实测占用：5 个容器刚起来、没有负载时，`docker stats` 的读数合计约 350MB
  - 测试条件：2026-11-28，Apple M1 Pro，Docker Desktop 虚拟机 4 核约 5.8GB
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
| 应用 | 8080 | — | — | — |

## 跑测试

```bash
docker compose up -d --wait
mvn test
```

一共 42 个测试：12 个单元测试，30 个集成测试（类名以 `IntegrationTest` 结尾）。

集成测试用 MockMvc 调接口，但 MySQL 和 Redis 是 compose 起的真实实例：

- MySQL 用 `fairdrop_test` 库。每次测试启动时先删表，再按 `schema.sql` 重建，所以测的就是仓库里这份表结构。
- Redis 用 db 1。手机号每次随机生成，重复跑不会撞上 60 秒的发码冷却。
- 都不碰开发数据。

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

管理员用 `13800000000` 按同样的步骤登录，然后访问 `GET /api/admin/drops`。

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
| GET | `/api/stores` | 否 | 门店列表 |
| GET | `/api/admin/drops` | ADMIN | 全部发售，含草稿和其他外壳 |

错误响应统一用 Problem Details（`application/problem+json`）。业务错误、参数校验失败、401 和 403 另带一个 `code` 字段给前端判断：

```json
{"type":"about:blank","title":"Unauthorized","status":401,"detail":"请先登录","code":"UNAUTHENTICATED"}
```

Spring MVC 自己处理的错误没有 `code` 字段，前端按 `status` 判断。这类错误包括路径不存在（404）、请求方法不对（405）、请求体不是合法 JSON（400）等。

## 设计要点

### 表结构

`src/main/resources/db/schema.sql` 一共五张表。表名都加了 `fd_` 前缀，因为 `user` 是 MySQL 关键字，`drop` 是保留字。

| 表 | 主要字段 |
|---|---|
| `fd_user` 用户 | 自增 id、手机号（唯一）、昵称、角色 USER/ADMIN、`real_name_hash`（唯一，允许 NULL） |
| `fd_store` 门店 | 名称、x（经度）、y（纬度）、地址、营业开始和结束时间 |
| `fd_drop` 发售 | 标题、外壳、开放时间、截止时间、抽签时间、付款窗口分钟数、状态 |
| `fd_drop_sku` 发售款式 | 发售 id、款式名、总名额 |
| `fd_registration` 登记 | 发售 id、用户 id、款式 id、受理时间；`(drop_id, user_id)` 唯一索引 |

几个取舍：

- **发售状态只记生命周期**（DRAFT / PUBLISHED / DRAWN / CANCELLED）。「未开始 / 登记中 / 已截止」不落库，由服务端时钟和开放、截止时间现算。这样不需要定时任务去翻状态，也就不会出现定时任务晚跑几秒、截止后还能登记的问题。
- **时间统一用业务时区 Asia/Shanghai**。应用里所有「现在」都来自同一个 `Clock` bean；MySQL 容器的 `default-time-zone` 也是 `+08:00`。
- **登记表有两个时间**：`accepted_at` 是服务端受理时间，`created_at` 是落库时间。后续改成「受理 → MQ → 批量落库」后两者会不同，判断是不是截止前登记的，只看 `accepted_at`。
- **不建外键**：后续要按 user_id 分库分表，外键跨不了分片。
- **用 CHECK 约束兜底**：比如开放时间早于截止时间、名额大于 0、经纬度在 Redis GEO 的合法范围内。

### 外壳扩展点

`com.fairdrop.skin` 下有三个接口。每个外壳为每个接口各提供一个实现，`skin()` 返回外壳 id。

| 接口 | 作用 | 潮玩的实现 | 这一批的状态 |
|---|---|---|---|
| `EligibilityPolicy` | 谁能登记 | 完成实名才能登记 | 已实现，资格检查接口在用 |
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

## 和黑马点评的差异

| 原版的问题 | 本仓库的处理 | 验证方式 |
|---|---|---|
| 匿名用户能调用管理接口（拦截器里排除了 `/shop/**`、`/voucher/**` 等路径） | 默认拒绝，`@PublicApi` 显式放行；`/api/admin` 下按路由模板要求 ADMIN | `AdminAccessIntegrationTest`：匿名 401、普通用户 403、管理员 200，路径变形不能绕过 |
| 上传接口可以路径穿越 | 这一批没有上传接口。计划：以后加上传时，文件名由服务端生成，不使用用户传入的路径 | — |
| 逻辑过期缓存未命中时直接返回 null，改一次商户详情页就显示「店铺不存在」 | 这一批还没有缓存工具，留到「发售页缓存」一章；那一章的要求是未命中时回源重建，不返回 null | — |
| 写死 Windows 路径（`D:\...`） | 不读写本地文件；连接信息走 profile 和环境变量 | — |
| 验证码打到日志里 | 任何环境都不打日志；dev 只把验证码放进响应，并标明仅限 dev | `DevProfileIntegrationTest` 抓取测试期间的控制台输出，断言里面没有验证码和 token |
| 登出不删 token | 登出时 `DEL` 掉 token | `AuthFlowIntegrationTest`：登出后 Redis key 消失，同一 token 返回 401 |

另外改掉的几处：

- 验证码有发送限频、一次性使用、试错上限。
- ThreadLocal 在 `afterCompletion` 里清理，有测试覆盖。
- Lua 脚本文件名全小写：原版的 `unlock.lua` 和 `unLock.lua` 大小写不一致，打成 jar 或在 Linux 上会找不到。
- 公共配置里没有数据库密码。

## Redis 主从切换演练的准备

这一批只把拓扑和代理搭好，演练本身在「登记洪峰与截止对账」一章做。拓扑如下：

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
- **Maven 配了公司内网镜像，下载卡住**：本项目的依赖全部能从 Maven Central 解析。可以临时用一份不带 mirror 的 settings：`mvn -s <你的 settings> test`。
