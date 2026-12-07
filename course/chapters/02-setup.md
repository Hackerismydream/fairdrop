# 环境准备

<callout kind="info" title="前置知识">
[这门课怎么学](01-how-to-learn.md)，了解全书结构和对照参考仓库的学法；会在终端里敲基本命令。
</callout>

<callout kind="abstract" title="这一章做什么">
这一章把 FairDrop 参考仓库在你的电脑上跑起来：起好 5 个中间件容器、跑通单元测试、启动后端应用、用 curl 走通登录到登记和管理员检查，最后看懂 `pom.xml` 依赖和 `application*.yml` 的 profile 叠加机制。
</callout>

## 一、这一章要跑出什么

做完这一章，你本机上会有两样正在工作的东西：Docker 里的 5 个中间件容器，以及监听 `8080` 端口的 FairDrop 后端。健康检查接口 `GET /actuator/health` 里 `db`、`redis`、`rabbit` 全部显示 `UP`，而且你能用 curl 走通发码登录、未实名被拦 403、实名后登记成功、管理员查开抽前检查整条链路。

## 二、把项目跑起来

### 2.1 确认本机工具

开始前先确认装好下面几样工具（终端里分别跑 `java -version`、`mvn -v`、`docker compose version` 确认；如果没装 compose 插件，全文把 `docker compose` 换成 `docker-compose`）：

| 工具 | 版本要求 | 用来做什么 |
|---|---|---|
| JDK | 17 或更高 | 代码按 Java 17 语法编译，本机用 JDK 21 也可以 |
| Maven | 3.9 | 管理依赖、跑测试、启动与打包后端 |
| Docker 和 compose | compose v2 以上 | 起 5 个中间件容器（Mac 用 Docker Desktop 或 Colima 均可） |
| git、curl、IDE | 不限 | 拉仓库、发测试请求、阅读源码（IDEA 社区版够用） |

仓库根目录提供了 `Makefile`（`make help` 可看全部命令），下面每一步我都同时给出原始命令，没装 `make` 也能走通。如果后面想点前端页面，额外准备 Node 22.12+ 就行。

### 2.2 克隆仓库并起好 5 个容器

先拉取参考仓库。用 Colima 时，仓库必须放在家目录 `$HOME` 下面——Colima 默认只把家目录挂进虚拟机，放 `/tmp` 这类目录会导致 MySQL 拿不到建表脚本、Toxiproxy 拿不到代理配置。把下面 `REPO_URL` 换成你的仓库地址：

```bash
REPO_URL="你的仓库地址"
git clone "$REPO_URL" fairdrop
cd fairdrop
docker compose up -d --wait   # 或者 make up
docker compose ps
```

`--wait` 会等每个容器通过 `docker-compose.yml` 里配置的健康检查（比如 MySQL 的 `mysqladmin ping`、Redis 的 `redis-cli ping`）再返回，避免中间件还没初始化完应用就去连。看到 5 个容器状态全是 `(healthy)` 就说明环境就绪，端口全部只绑在 `127.0.0.1`：

| 容器（镜像） | 本机端口 | 用来做什么 |
|---|---|---|
| MySQL (`mysql:8.4.13`) | `13306` | 开发库 `fairdrop`、测试库 `fairdrop_test`，账号密码均为 `fairdrop` |
| Redis 主节点 (`redis:7.4.12`) | `16379` | 验证码、登录 token、登记去重与窗口 |
| Redis 从节点 (`redis:7.4.12`) | `16380` | 经 Toxiproxy 内部代理复制主节点，只读 |
| RabbitMQ (`rabbitmq:4.3.6-management`) | `15673` / 管理页 `15674` | 登记与审核异步消息；管理页账号密码均为 `fairdrop` |
| Toxiproxy (`ghcr.io/shopify/toxiproxy:2.13.0`) | 管理 `8474` / 代理 `26379`、`26381` | 夹在应用与 Redis、RabbitMQ 之间转发 |

注意应用并不直连 Redis 和 RabbitMQ，连的是 Toxiproxy 的代理端口：

![外面一个大框是你的电脑，左边是 curl 和应用，右边一个容器框是 Docker，里面有 Toxiproxy、MySQL、Redis 主、Redis 从、RabbitMQ；curl 发请求给应用，应用直连 MySQL，连 Redis 和 RabbitMQ 先到 Toxiproxy、再由它转发，Redis 主把数据复制给 Redis 从。](../figures/02-compose.png)

*compose 在 Docker 里起 5 个容器；应用直连 MySQL，连 Redis 主节点和 RabbitMQ 都经过 Toxiproxy 转一手。*

**Toxiproxy** 是一个轻量 TCP 代理。平时它原样转发流量；做集成测试和[登记洪峰与截止对账](12-registration.md)的切主演练时，可以通过 `8474` 接口给指定连接注入延迟、限速或直接断网（从节点复制主节点走容器内部的 `26380` 代理，专门用来模拟主从复制延迟 1 秒）。

MySQL 首次启动且**数据卷为空**时，会自动按顺序执行 `docker/mysql/init/00-databases.sql` 和 `src/main/resources/db/schema.sql`。之后再 `docker compose down` 不会删数据卷；想删掉开发数据重建空库才用 `docker compose down -v`，平时拉新代码有表结构变更则跑 `make db-migrate`。

### 2.3 跑单元测试并启动应用

先跑一轮不依赖中间件的单元测试，确认 JDK 和 Maven 配置正常：

```bash
mvn test -DexcludedGroups='integration | slow | stress | cs-e2e'   # 或者 make unit-test
```

最后看到 `Failures: 0, Errors: 0` 和 `BUILD SUCCESS` 就行（跑完整集成测试用 `make test`，它会自动起一套一次性中间件，不影响你的开发库）。

接下来启动后端应用。仓库里实名哈希密钥 `FAIRDROP_REAL_NAME_PEPPER` 即使在 `dev` 环境也不写进配置文件，必须通过环境变量传入。用 `make run` 会自动带上 `.env.example` 里的本地演示值；直接跑 Maven 则先 `export` 一下：

```bash
make run
# 如果没装 make，用下面两行等价启动：
# export FAIRDROP_REAL_NAME_PEPPER=dev-only-pepper-do-not-use-outside-local-machine
# mvn spring-boot:run
```

如果你想顺手在浏览器点一遍完整前端页面，先按 `Ctrl+C` 停掉宿主机上的后端（两者都占 `8080`），再执行 `make full-up` 把前后端一起放进容器，前端地址在 `http://127.0.0.1:8081`。

空数据卷首次启动时，后端日志里重点认出下面五条（门店数、发售 ID 和预热场数在已有数据的库里会不同）：

```text
... FairdropApplication       : The following 1 profile is active: "dev"
... SmsGatewayConfig          : dev 短信通道：不发真实短信，验证码只放在 /api/auth/code 的响应里（devCode 字段），仅限本地开发
... SkinRegistry              : 当前外壳：trendy-toy（资格规则 TrendyToyEligibilityPolicy，分桶 TrendyToyQuotaBucketing，履约 TrendyToyFulfillmentMethod）
... DevDataInitializer        : dev 种子数据就绪：门店 4 家，管理员手机号 138****0000，登记中的潮玩发售 id=1
... RegistrationWindowWarmer  : 登记窗口预热完成：1 场发售
```

`DevDataInitializer` 每次启动都会幂等检查示例数据：库里没门店就插 4 家示例门店，补齐两位管理员（`13800000000` 和用于双人放行的 `13800000001`），再确保有一场处于登记中的潮玩发售。接着另开一个终端查健康检查：

```bash
curl -s localhost:8080/actuator/health
```

看到最外层 `"status":"UP"`，且 `components` 里的 `db`、`redis`、`rabbit` 都是 `UP`，应用就启动成功了。

### 2.4 走一遍核心链路

下面用 curl 走一遍完整业务链路。每一步用到了哪个中间件、返回长什么样，也可以在下面的组件里单步点着看：

:::widget widgets/02-walkthrough.html height=760

先查一下当前开放登记的发售 ID 和款式 ID（空数据卷下默认是发售 `1`、款式 `1` 和 `2`，后续命令用 `DROP_ID` 和 `SKU_1`/`SKU_2` 变量引用）：

```bash
curl -s localhost:8080/api/drops
DROP_ID=1
SKU_1=1
SKU_2=2
```

**1. 发码并登录**（[组件里登录这条路](#widget:02-walkthrough?path=login&step=end)，复跑时换一个未实名的新手机号才能看到第 2 步的 403）：

```bash
curl -s -H 'Content-Type: application/json' -d '{"phone":"13900020003"}' localhost:8080/api/auth/code
# 把响应里的 devCode 填进下面登录，再把返回的 token 赋给 TOKEN：
curl -s -H 'Content-Type: application/json' -d '{"phone":"13900020003","code":"替换为devCode"}' localhost:8080/api/auth/login
TOKEN="替换为上一步返回的token"
curl -s -H "Authorization: Bearer $TOKEN" localhost:8080/api/users/me
```

不带 `Authorization` 请求 `/api/users/me` 会收到 `401`，响应类型是 `application/problem+json`（Problem Details 格式，外加自定义的 `code: "UNAUTHENTICATED"`），[门店管理](06-store-crud.md)会拆解这套统一错误格式。

**2. 实名与登记**（[组件第 2 步](#widget:02-walkthrough?path=register&step=2)）：

```bash
# 未实名直接登记，收到 403 REAL_NAME_REQUIRED
curl -s -i -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d "{\"skuId\":$SKU_1}" "localhost:8080/api/drops/$DROP_ID/registrations"

# 绑定实名（不连公安系统，校验位合 GB 11643 就行，例如 11010519491231002X）
curl -s -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"realName":"王五","idNumber":"310110199909090020"}' localhost:8080/api/users/me/real-name

# 再次登记，收到 200 REGISTERED；接着查「我的登记」直到状态变成 REGISTERED
curl -s -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d "{\"skuId\":$SKU_1}" "localhost:8080/api/drops/$DROP_ID/registrations"
curl -s -H "Authorization: Bearer $TOKEN" "localhost:8080/api/drops/$DROP_ID/registrations/me"
```

立刻查 `/registrations/me` 时可能会短暂看到 `PROCESSING`（[组件第 6 步](#widget:02-walkthrough?path=register&step=6)），因为参考项目登记走的是 Redis + RabbitMQ 异步批量落库；过一会儿再查变成 `REGISTERED` 后，再试下面的重复登记。

<callout kind="predict" title="状态已经变成 REGISTERED 以后，同一个人、同一个款式再发一次登记请求，会回什么">
- [ ] 409，提示已经登记过
- [x] 200，告诉你已经登记过，受理时间还是第一次的
- [ ] 200，库里多出第二条登记

状态码是 200，响应里的 status 是 ALREADY_REGISTERED，受理时间保持第一次的（注意：如果还在落库前就重发，可能先回 202 PROCESSING）。用户弱网重复点击时看到 200 就知道自己已经登记上；如果把请求体里的 skuId 换成 $SKU_2，才会收到 409 REGISTRATION_SKU_LOCKED（一人一签，选定款式后不能更换）。
</callout>

**3. 管理员查开抽前检查与登出**（[组件管理员路线第 3 步](#widget:02-walkthrough?path=admin&step=3)）：

```bash
# 普通用户查管理接口，收到 403
curl -s -i -H "Authorization: Bearer $TOKEN" "localhost:8080/api/admin/drops/$DROP_ID/draw-readiness"

# 用种子管理员 13800000000 发码登录并查就绪（ready 为 false：未到截止时间）
curl -s -H 'Content-Type: application/json' -d '{"phone":"13800000000"}' localhost:8080/api/auth/code
curl -s -H 'Content-Type: application/json' -d '{"phone":"13800000000","code":"替换为管理员devCode"}' localhost:8080/api/auth/login
ADMIN="替换为管理员token"
curl -s -H "Authorization: Bearer $ADMIN" "localhost:8080/api/admin/drops/$DROP_ID/draw-readiness"

# 普通用户登出，旧 token 立刻失效回 401
curl -s -i -X POST -H "Authorization: Bearer $TOKEN" localhost:8080/api/auth/logout
curl -s -H "Authorization: Bearer $TOKEN" localhost:8080/api/users/me
```

### 2.5 看懂 `pom.xml` 和 profile 配置叠加

跑通之后，花两分钟看仓库根目录的 `pom.xml` 和 `src/main/resources/` 下两份配置文件，后面读源码会顺很多。

`pom.xml` 继承 `spring-boot-starter-parent:3.5.16` 统一管大多数依赖版本，按用途分成五组：

| 依赖 | 做什么 | 哪一章重点用到 |
|---|---|---|
| `spring-boot-starter-web` / `validation` / `actuator` | HTTP 接口、参数校验、健康检查 | 第 02、06 章起 |
| `mybatis-plus-spring-boot3-starter` (`3.5.18.1`) / `mysql-connector-j` | ORM 与 MySQL 驱动 | 第 06 章起 |
| `spring-boot-starter-data-redis` / `spring-boot-starter-amqp` | Redis 与 RabbitMQ 客户端 | 第 08、12、15 章 |
| `caffeine` | 本地缓存库（供仓库内缓存实验代码使用，正课不单写缓存章） | 选读 |
| `json-schema-validator` / `mcp-core` / `dysmsapi` / `archunit-junit5` | 大模型输出校验、客服 MCP 工具、生产短信、架构分包测试 | 第 05、17、20、21 章 |

配置上，项目把公共项放进 `src/main/resources/application.yml`，所有中间件连接地址故意只写占位符，不写默认值：

`src/main/resources/application.yml`

```yaml
spring:
  datasource:
    url: ${FAIRDROP_DB_URL}
    username: ${FAIRDROP_DB_USER}
    password: ${FAIRDROP_DB_PASSWORD}
  data:
    redis:
      host: ${FAIRDROP_REDIS_HOST}
      port: ${FAIRDROP_REDIS_PORT}
  rabbitmq:
    host: ${FAIRDROP_RABBITMQ_HOST}
    port: ${FAIRDROP_RABBITMQ_PORT}
    username: ${FAIRDROP_RABBITMQ_USER}
    password: ${FAIRDROP_RABBITMQ_PASSWORD}
```

本机开发的真实连接地址写在 `src/main/resources/application-dev.yml` 里（连 `127.0.0.1:13306` 和 Toxiproxy 的 `26379`、`26381`）。`pom.xml` 的 `spring-boot-maven-plugin` 默认给 `mvn spring-boot:run` 激活了 `dev` profile，所以启动时两份配置会叠加生效：

![左上是 application.yml，里面的连接地址是占位；右上是 application-dev.yml，里面是本机的连接地址；两根箭头汇到下面的生效的配置；另有一根红色箭头从 application.yml 单独指到右下的启动失败。](../figures/02-profiles.png)

*带 `dev` profile 启动时，`application-dev.yml` 覆盖公共占位符；不带 profile 且未提供连接环境变量时，占位符没人填，应用直接失败。*

<callout kind="predict" title="打包以后不带 profile、也不传任何连接环境变量，直接 java -jar target/fairdrop-0.1.0-SNAPSHOT.jar 启动，会怎样">
- [ ] 能启动，只是健康检查是 DOWN
- [ ] 能启动，自动去连本机默认端口
- [x] 直接启动失败，报数据库地址不对

没有指定 profile 且没传 FAIRDROP_DB_URL 等环境变量时，Spring Boot 只读 application.yml，数据源拿到的是原样字符串 ${FAIRDROP_DB_URL}，因为不是以 jdbc 开头直接抛 IllegalArgumentException 退出。这是刻意设计的防呆：避免哪台机器忘了配 profile，却悄悄带着 dev 账号和验证码回显跑上线。
</callout>

用 `java -jar` 跑本地开发时，显式带上 `--spring.profiles.active=dev` 和 `FAIRDROP_REAL_NAME_PEPPER` 环境变量就能正常启动。

## 三、常见坑速查

遇到环境报错先对照下表，更细的排查步骤见仓库里的 `docs/faq.md`：

| 现象 | 原因 | 怎么处理 |
|---|---|---|
| `docker: unknown command: docker compose` | 没装 compose 插件 | 全程把 `docker compose` 换成 `docker-compose` |
| Maven 下依赖极慢或卡在公司镜像 | 中央仓库慢或 `~/.m2/settings.xml` 指向公司源 | 配置阿里云公开镜像，或新建空 `<mirrors/>` 文件加 `-s` 指定 |
| 启动报 `Port 8080 was already in use` | 8080 端口被占（常是另一个后端或 `full-up` 容器没停） | `lsof -nP -iTCP:8080 -sTCP:LISTEN` 查 PID 停掉 |
| 启动报 `'url' must start with "jdbc"` 或缺 `pepper` | 没带 `dev` profile，或未传 `FAIRDROP_REAL_NAME_PEPPER` | 用 `make run`，或在 IDE / `java -jar` 中补全 profile 与环境变量 |
| Colima 里 MySQL 起来了却没有表 | 仓库没放在家目录，建表脚本挂空了 | 移到 `$HOME` 下；确认不保留旧开发数据后执行 `docker compose down -v && docker compose up -d --wait` |
| 重启 Redis 后登记回 `202` 且 `verifying: true` | 应用发现 Redis 换了进程，进入核对模式重建去重位 | 等静置期过去、主队列和死信队列都排空，日志打印退出核对模式后恢复，原理见[登记洪峰与截止对账](12-registration.md) |
| 实名回 `409 ID_NUMBER_ALREADY_BOUND` | 一证一号，这个证件号已绑过别的账号 | 换一个校验位合法的号码，如 `110105200001010024` |

## 四、面试会怎么问

**问：你在本地环境里为什么把 Redis 和 RabbitMQ 挂在 Toxiproxy 后面？**

平时它原样转发，几乎无感；真正价值在测试和演练时能通过管理 API 给单条链路注入延迟或断连。比如把 Redis 主从复制链拖慢 1 秒再切主、或者直接断开 RabbitMQ 看确认超时，都不用靠 mock 编结果。代价是多一个容器多转一手，平时想绕过时改环境变量 `SPRING_DATA_REDIS_PORT=16379` 就能直连。

**问：为什么 `application.yml` 不给数据库连接写本地默认值？**

为了把配置失误提前拦在启动阶段。公共配置只写占位符，本地地址放在 `application-dev.yml`，实名密钥 `FAIRDROP_REAL_NAME_PEPPER` 连 dev 文件都不进、只读环境变量。这样任何环境漏配 profile 或密钥都会立刻启动失败，不会带着 dev 账号和验证码回显悄悄跑起来。

**问：同名配置出现在命令行、环境变量、profile 文件和 `application.yml` 里，优先级怎么排？**

从高到低依次是命令行参数（`--server.port=9090`）、环境变量（全大写且点号换下划线，如 `SPRING_DATA_REDIS_PORT`）、激活的 profile 配置文件（`application-dev.yml`），排在最底的是公共 `application.yml`。

**问：docker compose 里加 `healthcheck` 和 `--wait` 有什么用？**

容器进程起了不等于服务能接请求。MySQL 首次启动还要初始化数据目录并跑建表脚本，这时端口未必就绪。配好 `healthcheck` 后用 `up -d --wait` 等全部变成 `healthy` 再返回，就能消除中间件未就绪导致的启动竞态。

下一章：[需求分析](03-requirements.md)
