# 环境准备

<callout kind="info" title="前置知识">
[这门课怎么学](01-how-to-learn.md)，知道参考项目和你自己的工程是什么关系；会在终端里敲命令。
</callout>

<callout kind="abstract" title="这一章做什么">
这一章分两半。前一半在你的电脑上把参考项目跑起来：用 Docker 起 MySQL、Redis、RabbitMQ 和 Toxiproxy，启动应用，再用 curl 走一遍登录、实名、登记和管理员的开抽前检查，先看看这门课最后要做成什么样。后一半新建你自己的空工程，连上同一套中间件，能启动，健康检查是 UP。

读完你应该能：说出 compose 起了哪几个容器、每个端口是干什么的、应用为什么连的是 Toxiproxy；看懂启动日志里外壳和种子数据那两行；说出 `pom.xml` 里每个依赖是做什么的；说出 `application.yml` 和 `application-dev.yml` 怎么叠在一起，为什么不带 profile 启动会失败。
</callout>

## 一、这一章要做出什么

做完这一章，你手上有两样东西。

第一样是在你电脑上跑着的参考项目。MySQL、Redis、RabbitMQ 这些中间件跑在 Docker 里，一条命令起好；应用跑在你的电脑上，用 `mvn spring-boot:run` 启动。用 curl 发几个请求，就能看到一个用户从登录到登记成功的全过程：

| 步骤 | 请求 | 看到什么 |
|---|---|---|
| 登录 | `POST /api/auth/code`、`POST /api/auth/login` | 验证码直接放在响应里，登录以后拿到一个 token |
| 没实名就登记 | `POST /api/drops/1/registrations` | 403，提示潮玩发售要先实名 |
| 实名以后登记 | `POST /api/users/me/real-name`，再登记一次 | 200「登记成功」 |
| 管理员查开抽前检查 | `GET /api/admin/drops/1/draw-readiness` | 还没到截止时间，不能开抽 |

第二样是你自己的空工程 `my-fairdrop`。它连的是同一套中间件，现在一个接口都没有，但能启动，健康检查里数据库、Redis、RabbitMQ 都是 UP：

```bash
curl -s localhost:8080/actuator/health
```

```json
{"status":"UP","components":{"db":{"status":"UP","details":{"database":"MySQL","validationQuery":"isValid()"}},"diskSpace":{"status":"UP","details":{...}},"ping":{"status":"UP"},"rabbit":{"status":"UP","details":{"version":"4.3.6"}},"redis":{"status":"UP","details":{"version":"7.4.12"}},"ssl":{"status":"UP","details":{"validChains":[],"invalidChains":[]}}}}
```

从第 04 章起，代码都写在这个空工程里。

## 二、一步步写

### 2.1 装工具

要装的东西：

| 工具 | 版本 | 用来做什么 |
|---|---|---|
| JDK | 17 或更高 | 编译和运行 Java。代码按 Java 17 的语法写，作者用的是 JDK 21 |
| Maven | 3.9 | 下载依赖、编译、跑测试、启动应用 |
| Docker 和 compose | compose 要 v2 以上 | 起中间件。Mac 上用 Docker Desktop 或者 Colima 都可以，作者用的是 Colima |
| git、curl | 不限 | 拿代码、发 HTTP 请求 |
| IDE | 不限 | 写代码。IntelliJ IDEA 的社区版就够用 |

装好以后，在终端里确认一下版本。`java -version` 打印 JDK 的版本：

```bash
java -version
```

```text
openjdk version "21.0.11" 2026-04-21
OpenJDK Runtime Environment Homebrew (build 21.0.11)
OpenJDK 64-Bit Server VM Homebrew (build 21.0.11, mixed mode, sharing)
```

第一行的版本号是 17 或者更高就行。`mvn -v` 打印 Maven 的版本，后面几行是 Maven 装在哪、用的哪个 JDK，下面只贴第一行，括号里的一串省掉了：

```bash
mvn -v
```

```text
Apache Maven 3.9.16 (...)
```

`docker compose version` 打印 compose 的版本。有的机器上 Docker 没装 compose 插件，这条命令会报错，那就换成独立的 `docker-compose` 命令，见 4.1 节。

Maven 第一次构建要从 Maven 中央仓库下载很多依赖。在国内下载很慢的话，可以在 `~/.m2/settings.xml` 里配一个公开的镜像，比如阿里云的公共仓库，配法见 4.2 节。

### 2.2 拿到参考项目并起好中间件

先把参考项目克隆下来：

```bash
git clone <仓库地址> fairdrop
cd fairdrop
```

用 Colima 的话，仓库要放在家目录下面。Colima 默认只把家目录共享给虚拟机，放在别处，容器里就读不到仓库里的建表脚本，见 4.6 节。

参考项目根目录的 `docker-compose.yml` 写好了要起哪些容器。compose 是 Docker 自带的一个工具，它按这个文件把几个容器一起创建、启动、停掉。在仓库根目录执行：

```bash
docker compose up -d --wait
```

`up` 是创建并启动文件里写的所有容器；`-d` 是放到后台跑，命令执行完就把终端还给你；`--wait` 是等所有容器都变成 healthy（健康）再返回。`docker-compose.yml` 给每个容器写了一条健康检查命令，比如 MySQL 的是 `mysqladmin ping`，compose 定时执行它，执行成功了才算 healthy。不加 `--wait` 的话，命令返回时 MySQL 可能还在初始化，这时启动应用会连不上库。第一次执行要先下载镜像，慢一些；输出的最后几行是这样的，5 个容器都是 Healthy：

```text
 Container fairdrop-rabbitmq-1 Healthy 
 Container fairdrop-mysql-1 Healthy 
 Container fairdrop-toxiproxy-1 Healthy 
 Container fairdrop-redis-master-1 Healthy 
 Container fairdrop-redis-replica-1 Healthy 
```

`docker compose ps` 列出这几个容器的状态和端口：

```bash
docker compose ps
```

```text
NAME                       IMAGE                              COMMAND                  SERVICE         CREATED          STATUS                    PORTS
fairdrop-mysql-1           mysql:8.4.13                       "docker-entrypoint.s…"   mysql           11 seconds ago   Up 11 seconds (healthy)   33060/tcp, 127.0.0.1:13306->3306/tcp
fairdrop-rabbitmq-1        rabbitmq:4.3.6-management          "docker-entrypoint.s…"   rabbitmq        11 seconds ago   Up 11 seconds (healthy)   4369/tcp, 5671/tcp, 15671/tcp, 15691-15692/tcp, 25672/tcp, 127.0.0.1:15673->5672/tcp, 127.0.0.1:15674->15672/tcp
fairdrop-redis-master-1    redis:7.4.12                       "docker-entrypoint.s…"   redis-master    11 seconds ago   Up 11 seconds (healthy)   127.0.0.1:16379->6379/tcp
fairdrop-redis-replica-1   redis:7.4.12                       "docker-entrypoint.s…"   redis-replica   11 seconds ago   Up 5 seconds (healthy)    127.0.0.1:16380->6379/tcp
fairdrop-toxiproxy-1       ghcr.io/shopify/toxiproxy:2.13.0   "/toxiproxy -host=0.…"   toxiproxy       11 seconds ago   Up 11 seconds (healthy)   127.0.0.1:8474->8474/tcp, 127.0.0.1:26379->26379/tcp, 127.0.0.1:26381->26381/tcp
```

容器名前面的 `fairdrop` 是 compose 的项目名，`docker-compose.yml` 里写死了 `name: fairdrop`，后面各章 `docker exec fairdrop-mysql-1 ...` 用的就是这个名字。PORTS 一列里 `127.0.0.1:13306->3306/tcp` 的意思是：你电脑上的 13306 端口，转到容器里 MySQL 监听的 3306 端口。所有端口都只绑在 `127.0.0.1` 上，别的机器连不进来。每个端口是干什么的：

| 容器 | 你电脑上的端口 | 用来做什么 |
|---|---|---|
| MySQL | 13306 | 库 `fairdrop` 是开发用的，`fairdrop_test` 是跑测试用的；账号和密码都是 `fairdrop` |
| Redis 主节点 | 16379 | 验证码、登录 token、登记时的去重 |
| Redis 从节点 | 16380 | 复制主节点的数据，只读 |
| RabbitMQ | 15673，管理界面 15674 | 登记消息；管理界面用浏览器打开 `http://localhost:15674`，账号和密码都是 `fairdrop` |
| Toxiproxy | 8474，代理 26379、26381 | 夹在应用和 Redis、RabbitMQ 之间转发；8474 是它的管理接口 |

应用连 MySQL 是直连 13306；连 Redis 和 RabbitMQ，连的却是 Toxiproxy 的 26379 和 26381，看图里第 ③ 根箭头：

![外面一个大框是你的电脑，左边是 curl 和应用，右边一个容器框是 Docker，里面有 Toxiproxy、MySQL、Redis 主、Redis 从、RabbitMQ；curl 发请求给应用，应用直连 MySQL，连 Redis 和 RabbitMQ 先到 Toxiproxy、再由它转发，Redis 主把数据复制给 Redis 从。](../figures/02-compose.png)

*compose 在 Docker 里起 5 个容器；应用跑在你的电脑上，连 MySQL 是直连，连 Redis 主节点和 RabbitMQ 都要经过 Toxiproxy 转一手。*

**Toxiproxy** 是一个 TCP 代理：应用把请求发给它，它原样转给后面的 Redis 或 RabbitMQ。平时它什么都不做，只是多转一手；需要的时候，可以通过 8474 端口让它给某条连接加延迟、限速或者直接断开，用来模拟网络出问题。参考项目的集成测试和第 12 章的切主演练都靠它：比如让 Redis 主节点同步给从节点的那条连接慢 1 秒。从节点复制主节点也走 Toxiproxy 的一个代理，这个代理只在 Docker 内部用，没有映射到你的电脑上，图里没画。这一章用不到这些功能，知道应用连的是代理就行。

MySQL 容器第一次启动、数据卷还是空的时候，会依次执行两个 SQL 脚本：`docker/mysql/init/00-databases.sql` 建测试库 `fairdrop_test`，`src/main/resources/db/schema.sql` 在 `fairdrop` 库里建表。数据卷是 Docker 存容器数据的地方，容器删了它还在，所以这两个脚本只执行一次，之后再 `up` 不会再执行。

停掉中间件是 `docker compose down`，数据卷保留，下次 `up` 数据都还在；加 `-v` 会连数据卷一起删掉。

### 2.3 跑单元测试

参考项目的测试分两类：单元测试不连中间件，几秒就跑完；集成测试要连 compose 起的中间件。先跑单元测试，确认 JDK 和 Maven 都没问题：

```bash
mvn test -DexcludedGroups=integration
```

`mvn test` 编译代码并跑测试。`-DexcludedGroups=integration` 是排除标了 `integration` 的测试，也就是集成测试。第一次执行要下载依赖，会慢很多。最后几行是这样的：

```text
[INFO] Tests run: 51, Failures: 0, Errors: 0, Skipped: 0
[INFO] 
[INFO] ------------------------------------------------------------------------
[INFO] BUILD SUCCESS
[INFO] ------------------------------------------------------------------------
```

51 个测试，失败 0 个、出错 0 个，`BUILD SUCCESS`。

不带 `-DexcludedGroups` 就是全部测试，要先起好 compose，跑的时间长得多。登记相关的集成测试会临时改几样共享的东西：给 Toxiproxy 加故障、把 MySQL 设成只读、调低 RabbitMQ 的内存水位，测完再改回来。所以跑全部测试的时候不要同时开着应用，测试被强行中断以后怎么恢复，见参考项目的 `docs/testing.md`。

### 2.4 启动参考项目

compose 起着的时候，在参考项目根目录执行：

```bash
mvn spring-boot:run
```

`spring-boot:run` 是 Spring Boot 的 Maven 插件提供的命令，编译以后直接启动应用，不用先打包。启动日志很长，找下面这几行（前面的时间、进程号、线程名省掉了）：

```text
... com.fairdrop.FairdropApplication         : The following 1 profile is active: "dev"
... com.fairdrop.auth.sms.SmsGatewayConfig   : dev 短信通道：不发真实短信，验证码只放在 /api/auth/code 的响应里（devCode 字段），仅限本地开发
... com.fairdrop.skin.SkinRegistry           : 当前外壳：trendy-toy（资格规则 TrendyToyEligibilityPolicy，分桶 TrendyToyQuotaBucketing，履约 TrendyToyFulfillmentMethod）
... com.fairdrop.FairdropApplication         : Started FairdropApplication in 2.822 seconds (process running for 3.007)
... com.fairdrop.dev.DevDataInitializer      : dev 种子数据就绪：门店 5 家，管理员手机号 138****0000，登记中的潮玩发售 id=1
... c.f.r.RegistrationWindowWarmer           : 登记窗口预热完成：1 场发售
```

逐行看：

- `profile is active: "dev"`：profile 是 Spring Boot 按环境切换配置的办法，这里用的是 dev，也就是本地开发的配置。`mvn spring-boot:run` 默认带上 dev，2.8 节写自己的工程时会讲它是在哪配的。
- **dev 短信通道**：dev 环境不发真实短信，验证码直接放在接口的响应里，方便你在本地登录。
- **当前外壳**：第 01 章讲过的外壳，默认是潮玩 `trendy-toy`，后面是三个扩展点各用的哪个实现类。
- `Started FairdropApplication`：启动完成，可以接请求了。秒数每次不一样。
- **种子数据就绪**：dev profile 每次启动都检查一遍示例数据，缺什么补什么：门店表是空的就插 4 家示例门店，再补一个手机号 13800000000 的管理员和一场登记中的潮玩发售。门店数是库里现在一共有几家，新的数据卷上是 4 家，作者的库里之前另外建过一家，所以是 5。手机号打了码，只显示前三位和后四位。
- **登记窗口预热完成**：把这场发售的开始和截止时间写进 Redis，登记时要用。第 12 章讲为什么要这样做。

应用默认监听 8080 端口。另开一个终端，查一下健康检查：

```bash
curl -s localhost:8080/actuator/health
```

```json
{"status":"UP","components":{"db":{"status":"UP","details":{"database":"MySQL","validationQuery":"isValid()"}},"diskSpace":{"status":"UP","details":{...}},"ping":{"status":"UP"},"rabbit":{"status":"UP","details":{"version":"4.3.6"}},"redis":{"status":"UP","details":{"version":"7.4.12"}},"ssl":{"status":"UP","details":{"validChains":[],"invalidChains":[]}}}}
```

`/actuator/health` 是 Spring Boot Actuator 提供的健康检查接口，它挨个检查应用依赖的东西：`db` 是 MySQL，`redis` 是 Redis，`rabbit` 是 RabbitMQ，`diskSpace` 是磁盘剩余空间（里面有本机的路径，这里省掉了）。每一项都是 UP，最外层的 `status` 就是 UP；有一项连不上，那一项和最外层都会变成 DOWN。curl 的 `-s` 是不打印下载进度，只输出响应体。

### 2.5 走一遍登录

下面三节在参考项目上发一串请求：登录、实名和登记、管理员查开抽前检查。输出里的验证码、token、时间和用户 id，你跑出来的都会不一样。每个请求、它回了什么、用到了哪个中间件，都放进了下面这个组件，可以对照着看，也可以先在组件里走一遍：

:::widget widgets/02-walkthrough.html height=760

先发验证码。`-H` 加一个请求头，这里声明请求体是 JSON；`-d` 是请求体，带了 `-d` 的请求 curl 默认用 POST 发：

```bash
curl -s -H 'Content-Type: application/json' -d '{"phone":"13900020003"}' localhost:8080/api/auth/code
```

```json
{"cooldownSeconds":60,"expiresInSeconds":300,"devCode":"667621","devNotice":"仅限 dev 环境：验证码直接放在响应里方便本地调试，其他环境不会返回该字段"}
```

手机号换成任意一个 1 开头、第二位是 3 到 9 的 11 位号码都可以。`devCode` 就是验证码，300 秒内有效；同一个号码 60 秒内只能发一次。拿验证码登录：

```bash
curl -s -H 'Content-Type: application/json' -d '{"phone":"13900020003","code":"667621"}' localhost:8080/api/auth/login
```

```json
{"token":"jWT-grqtzuALoaCP3tPhscDqDKXwdPFElVGA3IvYlMo","expiresInSeconds":1800,"user":{"id":8,"nickname":"用户_enr3bq","role":"USER","phone":"139****0003","realNameVerified":false}}
```

这个号码第一次登录，应用自动建了一个用户，id 是 8，你那边的 id 会不一样。`token` 是登录凭证，30 分钟内有效，之后要登录才能调的接口都要带上它。把它存进终端的一个变量，后面的命令用 `$TOKEN` 引用：

```bash
TOKEN=<上一步响应里的 token>
```

带上 token 查自己是谁。token 放在请求头 `Authorization` 里，前面加 `Bearer` 和一个空格：

```bash
curl -s -H "Authorization: Bearer $TOKEN" localhost:8080/api/users/me
```

```json
{"id":8,"nickname":"用户_enr3bq","role":"USER","phone":"139****0003","realNameVerified":false}
```

不带 token 再查一次。`-i` 让 curl 把状态行和响应头也打出来：

```bash
curl -s -i localhost:8080/api/users/me
```

```text
HTTP/1.1 401 
Content-Type: application/problem+json;charset=UTF-8
Content-Length: 107
Date: Sun, 29 Nov 2026 05:12:46 GMT

{"type":"about:blank","title":"Unauthorized","status":401,"detail":"请先登录","code":"UNAUTHENTICATED"}
```

401 表示没登录。响应体的格式叫 Problem Details，是一种统一的错误格式，`code` 字段是这个项目自己加的，第 06 章写门店接口时会自己实现一遍。[组件里登录这条路走到最后](#widget:02-walkthrough?path=login&step=end)，就是这 4 个请求。

### 2.6 实名和登记

种子数据里 id 是 1 的发售正在登记中，先问一下能不能登记它：

```bash
curl -s -H "Authorization: Bearer $TOKEN" localhost:8080/api/drops/1/eligibility
```

```json
{"dropId":1,"skin":"trendy-toy","eligible":false,"reasonCode":"REAL_NAME_REQUIRED","message":"潮玩发售需要先完成实名认证"}
```

不能，潮玩外壳要求先实名。不管它，直接登记 1 号款式：

```bash
curl -s -i -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"skuId":1}' localhost:8080/api/drops/1/registrations
```

```text
HTTP/1.1 403 
Content-Type: application/problem+json
Transfer-Encoding: chunked
Date: Sun, 29 Nov 2026 05:12:46 GMT

{"type":"about:blank","title":"Forbidden","status":403,"detail":"潮玩发售需要先完成实名认证","instance":"/api/drops/1/registrations","code":"REAL_NAME_REQUIRED"}
```

行末的 `\` 表示命令还没完，下一行接着写。403 表示知道你是谁，但你没有权限做这件事，见[组件里实名和登记的第 2 步](#widget:02-walkthrough?path=register&step=2)。去实名：

```bash
curl -s -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"realName":"王五","idNumber":"310110199909090020"}' localhost:8080/api/users/me/real-name
```

```json
{"id":8,"nickname":"用户_enr3bq","role":"USER","phone":"139****0003","realNameVerified":true}
```

`realNameVerified` 变成了 true。这里只检查证件号的格式和最后一位校验码，不连公安的系统，所以随便编一个校验码对得上的号码就能过。国家标准 GB 11643 里的示例号码 `11010519491231002X` 也能用。一个证件号只能绑一个账号，同一个号码给第二个账号用会回 409，见 4.8 节。

再问一次能不能登记：

```bash
curl -s -H "Authorization: Bearer $TOKEN" localhost:8080/api/drops/1/eligibility
```

```json
{"dropId":1,"skin":"trendy-toy","eligible":true}
```

登记：

```bash
curl -s -i -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"skuId":1}' localhost:8080/api/drops/1/registrations
```

```text
HTTP/1.1 200 
Content-Type: application/json
Transfer-Encoding: chunked
Date: Sun, 29 Nov 2026 05:12:46 GMT

{"status":"REGISTERED","message":"登记成功","dropId":1,"skuId":1,"acceptedAt":"2026-11-29T13:12:46.67"}
```

`acceptedAt` 是受理时间，按北京时间记。马上查一下自己的登记：

```bash
curl -s -H "Authorization: Bearer $TOKEN" localhost:8080/api/drops/1/registrations/me
```

```json
{"dropId":1,"status":"PROCESSING","skuId":1,"acceptedAt":"2026-11-29T13:12:46.67","message":"已受理，正在写入名单，请稍后再查；登记截止前一直没有变成已登记的话，请按原来的款式重新提交登记","verifying":false}
```

刚才明明回了「登记成功」，这里却是 PROCESSING（处理中）。「我的登记」查的是数据库，而参考项目登记时先在 Redis 里判截止和去重，再把登记消息交给 RabbitMQ，RabbitMQ 确认收下就回 200；消息由另一边的消费者凑够一批再写进 MySQL，最多等 1 秒，见[组件里的第 6 步](#widget:02-walkthrough?path=register&step=6)。过一两秒再查：

```json
{"dropId":1,"status":"REGISTERED","skuId":1,"acceptedAt":"2026-11-29T13:12:46.67","message":"已登记","verifying":false}
```

为什么要这样绕一道，第 12 章「登记洪峰与截止对账」细讲。第 10 章写的第一版登记简单得多，请求里直接写库。

<callout kind="predict" title="同一个人、同一个款式，再登记一次，会回什么">
- [ ] 409，提示已经登记过
- [x] 200，告诉你已经登记过，受理时间还是第一次的
- [ ] 200，库里多出第二条登记

状态码是 200，响应里的 status 是 ALREADY_REGISTERED，受理时间是第一次登记的那个。网络不好的时候，用户点了登记没收到响应，会再点一次；这时回 200 并告诉他已经登记过，他就知道自己登记上了。库里每场发售每个人只有一行，靠的是第 04 章要建的唯一索引。
</callout>

再发一次一样的登记请求，实际的响应：

```json
{"status":"ALREADY_REGISTERED","message":"你已经登记过这场发售","dropId":1,"skuId":1,"acceptedAt":"2026-11-29T13:12:46.67"}
```

换成 2 号款式就不行了：

```bash
curl -s -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"skuId":2}' localhost:8080/api/drops/1/registrations
```

```json
{"type":"about:blank","title":"Conflict","status":409,"detail":"你在这场发售已经选了款式 1，登记后不能更换；登记状态请查看「我的登记」","instance":"/api/drops/1/registrations","code":"REGISTRATION_SKU_LOCKED"}
```

409 表示请求和现在的状态冲突。一场发售每人只能登记一次、选一个款式，选了就不能换，这就是这门课说的**一人一签**。

### 2.7 管理员查开抽前检查

登记截止以后，管理员要先确认截止前受理的登记都写进了库，才能开始抽签，这个检查叫开抽前检查。用普通用户的 token 查：

```bash
curl -s -i -H "Authorization: Bearer $TOKEN" localhost:8080/api/admin/drops/1/draw-readiness
```

```text
HTTP/1.1 403 
Content-Type: application/problem+json;charset=UTF-8
Content-Length: 107
Date: Sun, 29 Nov 2026 05:12:55 GMT

{"type":"about:blank","title":"Forbidden","status":403,"detail":"需要管理员权限","code":"FORBIDDEN"}
```

`/api/admin` 下的接口只给管理员用。种子数据里的管理员手机号是 13800000000，按 2.5 节的两步发码、登录：

```bash
curl -s -H 'Content-Type: application/json' -d '{"phone":"13800000000"}' localhost:8080/api/auth/code
curl -s -H 'Content-Type: application/json' -d '{"phone":"13800000000","code":"997042"}' localhost:8080/api/auth/login
```

```json
{"cooldownSeconds":60,"expiresInSeconds":300,"devCode":"997042","devNotice":"仅限 dev 环境：验证码直接放在响应里方便本地调试，其他环境不会返回该字段"}
{"token":"AyGXuooKhHD-OF53S-rxmcUgHZ0NZJapVYTLBjgZAtw","expiresInSeconds":1800,"user":{"id":1,"nickname":"管理员","role":"ADMIN","phone":"138****0000","realNameVerified":false}}
```

第二条命令里的验证码换成第一条返回的 `devCode`。`role` 是 ADMIN。把这个 token 存进另一个变量 `ADMIN`，第 06 章拿参考项目对照时还要用：

```bash
ADMIN=<管理员的 token>
curl -s -H "Authorization: Bearer $ADMIN" localhost:8080/api/admin/drops/1/draw-readiness
```

响应很长，省掉中间几段：

```json
{"dropId":1,"ackMode":"BROKER_CONFIRM","redisTime":"2026-11-29T13:12:56.16","closesAt":"2026-12-06T09:00:00","deadlinePassed":false,...,"dbRegistrations":6,"redisBitcount":6,...,"ready":false,"reasons":["还没到截止时间（按 Redis 时钟，还差 163 小时 47 分）"]}
```

`ready` 是 false，`reasons` 里写着原因：种子发售要 7 天以后才截止。`dbRegistrations` 是库里这场发售登记了多少人，作者的库里之前还登记过别的用户，所以是 6；新的数据卷上只有你刚才登记的那一个。这个接口的每个字段第 12 章逐个讲，[组件里管理员那条路的第 3 步](#widget:02-walkthrough?path=admin&step=3)也列了它查了哪几个中间件。

最后让 8 号用户登出，再用同一个 token 查自己：

```bash
curl -s -i -X POST -H "Authorization: Bearer $TOKEN" localhost:8080/api/auth/logout
curl -s -H "Authorization: Bearer $TOKEN" localhost:8080/api/users/me
```

```text
HTTP/1.1 200 
Content-Length: 0
Date: Sun, 29 Nov 2026 05:12:55 GMT

{"type":"about:blank","title":"Unauthorized","status":401,"detail":"请先登录","code":"UNAUTHENTICATED"}
```

`-X POST` 指定用 POST 发，这个请求没有请求体，不写的话 curl 默认用 GET。登出回 200，响应体是空的；登出以后这个 token 马上失效，再用就是 401。参考项目就看到这里，在启动它的终端里按 Ctrl+C 停掉，把 8080 端口让出来。

### 2.8 新建自己的空工程

接下来新建你自己的工程。这一章里，中间件还是在参考项目的目录里起；你的工程和参考项目连同一套中间件：

![左上是参考项目，右上是你的空工程，下面一个框是 compose 起的中间件；参考项目往下一根箭头，起中间件并连上它；你的空工程往下一根箭头，也连上它。](../figures/02-two-projects.png)

*这一章里，中间件在参考项目的目录里起；参考项目和你的空工程连的是同一套中间件，两个应用都用 8080 端口，同一时间只起一个。*

第 04 章写完自己的建表脚本以后，会把 `docker-compose.yml` 复制进你的工程，改成在你自己的目录里起。

#### 生成骨架

Spring Initializr（start.spring.io）是 Spring 官方的工程生成器，选好构建工具、语言、包名，它给你一个能编译的空工程。网页上这样选：Project 选 Maven，Language 选 Java，Group 填 `com.fairdrop`，Artifact 填 `fairdrop`，Package name 填 `com.fairdrop`，Java 选 17，依赖一个都不加。也可以直接用 curl 下载，效果一样：

```bash
curl -s -G https://start.spring.io/starter.zip -d type=maven-project -d language=java -d javaVersion=17 \
  -d groupId=com.fairdrop -d artifactId=fairdrop -d name=fairdrop -d packageName=com.fairdrop \
  -d baseDir=my-fairdrop -o my-fairdrop.zip
unzip -q my-fairdrop.zip
cd my-fairdrop
find . -type f | sort
```

```text
./.gitattributes
./.gitignore
./.mvn/wrapper/maven-wrapper.properties
./HELP.md
./mvnw
./mvnw.cmd
./pom.xml
./src/main/java/com/fairdrop/FairdropApplication.java
./src/main/resources/application.properties
./src/test/java/com/fairdrop/FairdropApplicationTests.java
```

`-G` 让 curl 把 `-d` 的参数拼在网址后面、用 GET 发。生成的文件里：`mvnw`、`mvnw.cmd` 和 `.mvn/` 是 Maven Wrapper，没装 Maven 的机器可以用它，这门课的命令都写 `mvn`；`HELP.md` 是几个文档链接，可以删掉。工程放在哪个目录都行，用 Colima 的话放在家目录下面。

启动类是生成好的：

`src/main/java/com/fairdrop/FairdropApplication.java`

```java
package com.fairdrop;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class FairdropApplication {

	public static void main(String[] args) {
		SpringApplication.run(FairdropApplication.class, args);
	}

}
```

`main` 方法调 `SpringApplication.run`，Spring Boot 就从这里启动：读配置、创建对象、启动内嵌的 Tomcat 接 HTTP 请求。类上的注解 `@SpringBootApplication` 做了两件事：一是按 classpath 上有哪些库，自动配置对应的东西，比如有 MySQL 驱动就配一个数据源；二是扫描这个类所在的包 `com.fairdrop` 和它的子包，把里面标了 `@RestController`、`@Service` 这类注解的类创建出来。所以后面写的类都要放在 `com.fairdrop` 下面。参考项目的启动类上还多一个 `@ConfigurationPropertiesScan`，等写到第一个配置类时再加。

#### 换成参考项目的 pom.xml

`pom.xml` 是 Maven 的工程文件，写着工程叫什么、用哪个 Java 版本、依赖哪些库。Initializr 只提供最新的几个 Spring Boot 版本，生成出来的 `pom.xml` 用的是 Spring Boot 4，这门课的代码是在 Spring Boot 3.5.16 上写和测的，没有在 Spring Boot 4 上跑过。所以不用生成的这份，直接用参考项目根目录的 `pom.xml` 整个替换掉它：

`pom.xml`

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
    <modelVersion>4.0.0</modelVersion>

    <parent>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-parent</artifactId>
        <version>3.5.16</version>
        <relativePath/>
    </parent>

    <groupId>com.fairdrop</groupId>
    <artifactId>fairdrop</artifactId>
    <version>0.1.0-SNAPSHOT</version>
    <name>fairdrop</name>
    <description>限量发售（登记抽签 / 先到先得 / 到店提货）后端课程项目</description>

    <properties>
        <!-- 语法基线 Java 17；本机用 JDK 21 编译和运行 -->
        <java.version>17</java.version>
        <maven.compiler.release>17</maven.compiler.release>
        <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
        <mybatis-plus.version>3.5.18.1</mybatis-plus.version>
    </properties>

    <dependencies>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-web</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-validation</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-data-redis</artifactId>
        </dependency>
        <!-- ... -->
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-amqp</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-actuator</artifactId>
        </dependency>
        <dependency>
            <groupId>com.baomidou</groupId>
            <artifactId>mybatis-plus-spring-boot3-starter</artifactId>
            <version>${mybatis-plus.version}</version>
        </dependency>
        <!-- 版本由 Spring Boot BOM 管理 -->
        <dependency>
            <groupId>com.mysql</groupId>
            <artifactId>mysql-connector-j</artifactId>
            <scope>runtime</scope>
        </dependency>

        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-test</artifactId>
            <scope>test</scope>
        </dependency>
    </dependencies>

    <build>
        <plugins>
            <plugin>
                <groupId>org.springframework.boot</groupId>
                <artifactId>spring-boot-maven-plugin</artifactId>
                <configuration>
                    <!-- mvn spring-boot:run 默认用 dev profile；java -jar 时要显式加 spring.profiles.active -->
                    <profiles>
                        <profile>dev</profile>
                    </profiles>
                </configuration>
            </plugin>
        </plugins>
    </build>
</project>
```

`<!-- ... -->` 那一行是省掉的一句注释，复制的时候照参考项目原样留着也行。从上往下看：

- `<parent>`：继承 `spring-boot-starter-parent` 3.5.16。它管着几百个常用库的版本，所以下面大部分依赖不用写版本号，它说的「BOM」就是这份版本清单。
- `<properties>`：`java.version` 和 `maven.compiler.release` 都是 17，意思是按 Java 17 编译，用了 17 以后才有的语法会编译报错；你装的 JDK 是 21 也没关系。MyBatis-Plus 的版本不归 Spring Boot 管，单独写一个属性，下面用 `${mybatis-plus.version}` 引用。
- `spring-boot-starter-web`：写 HTTP 接口用。带了 Spring MVC、内嵌的 Tomcat，以及把对象和 JSON 互相转换的 Jackson。starter 是 Spring Boot 的「一组依赖打包」，引一个就把配套的库都带进来。
- `spring-boot-starter-validation`：参数校验，`@NotBlank`、`@Size` 这些注解，第 06 章开始用。
- `spring-boot-starter-data-redis`：Redis 客户端，第 08 章存验证码和 token 时开始用。
- `spring-boot-starter-amqp`：RabbitMQ 客户端，AMQP 是 RabbitMQ 用的协议，第 12 章登记时开始用。
- `spring-boot-starter-actuator`：健康检查 `/actuator/health` 就是它提供的。
- `mybatis-plus-spring-boot3-starter`：MyBatis-Plus，访问数据库用，第 06 章开始用。
- `mysql-connector-j`：MySQL 的 JDBC 驱动，Java 程序靠它连 MySQL。`<scope>runtime</scope>` 表示写代码时用不到它，运行时才要。
- `spring-boot-starter-test`：写测试用，JUnit 5 和 Spring 的测试工具都在里面。`<scope>test</scope>` 表示只在跑测试时用。
- `spring-boot-maven-plugin`：Spring Boot 的 Maven 插件，`mvn spring-boot:run` 就是它的命令，`mvn package` 时也是它把工程打成一个能直接 `java -jar` 运行的 jar。`<profiles>` 里写了 dev，所以 `mvn spring-boot:run` 默认带上 dev profile；用 `java -jar` 启动时不会自动带，要自己加。

Redis 和 RabbitMQ 现在一行代码都没用到，先把依赖加上、连接配好，健康检查就会顺带检查这两个连接，环境有问题现在就能发现。

#### 写配置文件

生成的 `src/main/resources/application.properties` 删掉，这门课的配置用 YAML 格式写。YAML 用缩进表示层级，`spring:` 下面缩进两格的 `datasource:` 就是配置项 `spring.datasource`。新建两个文件。第一个是公共配置，摘自参考项目的 `application.yml`，`# ...` 是省掉的配置，后面各章用到时再加：

`src/main/resources/application.yml`

```yaml
# 公共配置。连接信息不在这里写默认值：不带 profile 启动会因为缺配置直接失败，
# 免得哪台机器忘了设 profile，就拿 dev 账号、dev 验证码回显跑了起来。
# 本地开发用 dev profile（mvn spring-boot:run 默认带上），见 application-dev.yml。
spring:
  application:
    name: fairdrop
  datasource:
    url: ${FAIRDROP_DB_URL}
    username: ${FAIRDROP_DB_USER}
    password: ${FAIRDROP_DB_PASSWORD}
  # ...
  data:
    redis:
      host: ${FAIRDROP_REDIS_HOST}
      port: ${FAIRDROP_REDIS_PORT}
      timeout: 2s
  rabbitmq:
    host: ${FAIRDROP_RABBITMQ_HOST}
    port: ${FAIRDROP_RABBITMQ_PORT}
    username: ${FAIRDROP_RABBITMQ_USER}
    password: ${FAIRDROP_RABBITMQ_PASSWORD}
    # ...
server:
  port: 8080

# ...
management:
  endpoints:
    web:
      exposure:
        include: health
```

- `spring.datasource` 是数据库连接，`spring.data.redis` 是 Redis，`spring.rabbitmq` 是 RabbitMQ。值都写成了 `${FAIRDROP_DB_URL}` 这样的**占位符**：启动时 Spring 去环境变量和别的配置里找同名的值填进来。找不到的话，占位符原样留着，数据源拿到的地址就是 `${FAIRDROP_DB_URL}` 这串字。
- `server.port` 是应用监听的端口。
- `management.endpoints.web.exposure.include: health` 表示 Actuator 只通过 HTTP 暴露健康检查这一个接口，别的监控接口不开。

第二个是 dev profile 的配置，摘自参考项目的 `application-dev.yml`，后面的 `fairdrop:` 那一段暂时用不到，没有摘：

`src/main/resources/application-dev.yml`

```yaml
# 本地开发：连 docker compose 起的中间件。这里的账号密码和 docker-compose.yml 一致，只用于本机。
spring:
  datasource:
    url: jdbc:mysql://127.0.0.1:13306/fairdrop?characterEncoding=UTF-8
    username: fairdrop
    password: fairdrop
  data:
    redis:
      host: 127.0.0.1
      # 26379 是 Toxiproxy 的 redis-app 代理，后面是 redis-master。
      # 想绕过代理直连主节点：SPRING_DATA_REDIS_PORT=16379
      port: 26379
  rabbitmq:
    host: 127.0.0.1
    # 26381 是 Toxiproxy 的 rabbitmq-app 代理，后面是 RabbitMQ。
    # 想绕过代理直连：SPRING_RABBITMQ_PORT=15673
    port: 26381
    username: fairdrop
    password: fairdrop

management:
  endpoint:
    health:
      show-details: always
```

文件名里的 `-dev` 就是 profile 的名字。带上 dev profile 启动时，Spring Boot 先读 `application.yml`，再读 `application-dev.yml`，两个文件里都有的配置项，用 dev 里的值，看图里第 ② 根箭头：

![左上是 application.yml，里面的连接地址是占位；右上是 application-dev.yml，里面是本机的连接地址；两根箭头汇到下面的生效的配置；另有一根红色箭头从 application.yml 单独指到右下的启动失败。](../figures/02-profiles.png)

*带上 dev profile 启动时，application-dev.yml 里写了的项盖掉 application.yml 里的占位；不带 profile，占位没人填，应用启动就失败。*

所以 dev 下数据库地址是 `jdbc:mysql://127.0.0.1:13306/fairdrop`，连的是 compose 起的那个 MySQL；Redis 和 RabbitMQ 连的是 Toxiproxy 的两个代理端口，和参考项目一样。`show-details: always` 让健康检查列出每一项的详情，默认只给一个总的 UP 或 DOWN。注释里的 `SPRING_DATA_REDIS_PORT=16379` 是说：设一个这个名字的环境变量，可以覆盖配置文件里的 `spring.data.redis.port`，Spring Boot 里环境变量比配置文件优先。

#### 启动和健康检查

compose 起着，参考项目已经停掉，在你的工程根目录执行：

```bash
mvn spring-boot:run
```

```text
... com.fairdrop.FairdropApplication         : The following 1 profile is active: "dev"
... o.m.s.mapper.ClassPathMapperScanner      : No MyBatis mapper was found in '[com.fairdrop]' package. Please check your configuration.
... com.fairdrop.FairdropApplication         : Started FairdropApplication in 2.106 seconds (process running for 2.361)
```

profile 是 dev，启动成功。中间那行是 WARN：MyBatis 在 `com.fairdrop` 包下没找到 Mapper。Mapper 是 MyBatis 里写 SQL 的接口，第 06 章写了 `StoreMapper` 以后这行就没了。另开一个终端查健康检查：

```bash
curl -s localhost:8080/actuator/health
```

```json
{"status":"UP","components":{"db":{"status":"UP","details":{"database":"MySQL","validationQuery":"isValid()"}},"diskSpace":{"status":"UP","details":{...}},"ping":{"status":"UP"},"rabbit":{"status":"UP","details":{"version":"4.3.6"}},"redis":{"status":"UP","details":{"version":"7.4.12"}},"ssl":{"status":"UP","details":{"validChains":[],"invalidChains":[]}}}}
```

和参考项目的一样，`db`、`redis`、`rabbit` 都是 UP。再随便调一个接口：

```bash
curl -s -i localhost:8080/api/stores
```

```text
HTTP/1.1 404 
Vary: Origin
Vary: Access-Control-Request-Method
Vary: Access-Control-Request-Headers
Content-Type: application/json
Transfer-Encoding: chunked
Date: Sun, 29 Nov 2026 05:33:13 GMT

{"timestamp":"2026-11-29T05:33:13.466+00:00","status":404,"error":"Not Found","path":"/api/stores"}
```

404，还没有这个接口，第 06 章写。响应体是 Spring Boot 默认的错误格式，和参考项目的 Problem Details 不一样，第 06 章会换掉。`timestamp` 是 UTC 时间，比北京时间早 8 小时，这个项目的时区怎么定，第 04 章讲。

#### 不带 profile 会怎样

`mvn spring-boot:run` 默认带 dev，用 `java -jar` 启动打好的 jar 就不会自动带。先打包，`-DskipTests` 是跳过测试，原因在下一小节：

```bash
mvn -DskipTests package
```

<callout kind="predict" title="不带 profile，直接 java -jar 启动打好的 jar，会怎样">
- [ ] 能启动，连不上中间件，健康检查是 DOWN
- [ ] 能启动，自动去连本机的默认端口
- [x] 启动失败，报数据库地址不对

没指定 profile，Spring Boot 用名叫 default 的 profile，只读 application.yml。数据库地址的占位符没人填，数据源拿到的地址就是那串占位符；它要求地址以 jdbc 开头，于是抛出 IllegalArgumentException，应用起不来。
</callout>

实际跑一遍：

```bash
java -jar target/fairdrop-0.1.0-SNAPSHOT.jar
```

```text
... com.fairdrop.FairdropApplication         : No active profile set, falling back to 1 default profile: "default"
...
Caused by: java.lang.IllegalArgumentException: 'url' must start with "jdbc"
```

这是故意的。`application.yml` 开头的注释写了原因：要是公共配置里写了默认的连接地址，哪台机器忘了设 profile，应用就会带着 dev 的账号、在响应里回显验证码跑起来，到了线上就是安全漏洞。不给默认值，忘了设 profile 时应用直接起不来，问题在启动时就暴露了。要用 `java -jar` 启动 dev，加上参数指定 profile：

```bash
java -jar target/fairdrop-0.1.0-SNAPSHOT.jar --spring.profiles.active=dev
```

#### 生成的测试先删掉

Initializr 还生成了一个测试：

`src/test/java/com/fairdrop/FairdropApplicationTests.java`

```java
package com.fairdrop;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest
class FairdropApplicationTests {

	@Test
	void contextLoads() {
	}

}
```

`@Test` 标出一个测试方法；`@SpringBootTest` 让这个测试先把整个应用启动起来。`contextLoads` 方法里什么都没写，应用能启动，测试就算通过。跑测试的时候没有带 dev profile，和上面 `java -jar` 一样起不来，所以 `mvn test` 和不带 `-DskipTests` 的 `mvn package` 都会在这里失败，报错见 4.5 节。参考项目的测试用的是单独的 test profile 和测试库 `fairdrop_test`，第一次写测试时再照着配。这个文件现在先删掉：

```bash
rm src/test/java/com/fairdrop/FairdropApplicationTests.java
```

删完以后，工程里是这些文件：

```bash
find . -type f -not -path './target/*' | sort
```

```text
./.gitattributes
./.gitignore
./.mvn/wrapper/maven-wrapper.properties
./HELP.md
./mvnw
./mvnw.cmd
./pom.xml
./src/main/java/com/fairdrop/FairdropApplication.java
./src/main/resources/application-dev.yml
./src/main/resources/application.yml
```

`target/` 是 Maven 编译、打包的输出目录，`.gitignore` 里已经把它排除了，不用提交。这就是你的项目的第一个版本，可以 `git init` 建一个仓库，提交一次。

## 三、跑起来验证

按顺序确认这几件事，每一步应该看到的结果都在第二节贴过：

| 检查什么 | 命令 | 应该看到 |
|---|---|---|
| 中间件 | 在参考项目目录 `docker compose ps` | 5 个容器，STATUS 都是 `(healthy)` |
| 参考项目 | 在参考项目目录 `mvn spring-boot:run`，再 `curl -s localhost:8080/actuator/health` | 日志里有「当前外壳」和「种子数据就绪」两行；健康检查是 UP |
| 登录到登记 | 2.5 到 2.7 节的 curl | 403、实名、200 登记成功、再登记 200 ALREADY_REGISTERED、换款式 409、管理员查开抽前检查 `ready` 是 false |
| 你的工程 | 停掉参考项目，在你的工程目录 `mvn spring-boot:run`，再查健康检查 | `db`、`redis`、`rabbit` 都是 UP；`/api/stores` 是 404 |

两个项目都用 8080 端口，同一时间只能起一个，换着启动时先在原来的终端里按 Ctrl+C 停掉前一个。

拿你的工程和参考项目对照：`pom.xml` 和参考项目的应该只差 `<!-- ... -->` 那一行注释；`application.yml` 和 `application-dev.yml` 里写了的每一行都和参考项目的一样，只是少了几段。

## 四、常见错误

### 4.1 提示 unknown command: docker compose

```bash
docker compose version
```

```text
docker: unknown command: docker compose

Run 'docker --help' for more information
```

这台机器的 Docker 没装 compose 插件，比如用 Homebrew 装的 Docker 命令行。用独立的 `docker-compose` 命令，参数一模一样：

```bash
docker-compose version
docker-compose up -d --wait
```

```text
Docker Compose version 5.3.1
```

这门课的命令都写 `docker compose`，你那边换成 `docker-compose` 就行。`--wait` 要 compose v2 以上，太老的版本没有这个参数。

### 4.2 Maven 下载依赖很慢或者卡住

Maven 默认从中央仓库下载依赖，在国内可能很慢。可以在 `~/.m2/settings.xml` 里配一个公开的镜像，比如阿里云的公共仓库，文件不存在就新建：

`~/.m2/settings.xml`

```xml
<settings>
  <mirrors>
    <mirror>
      <id>aliyun-public</id>
      <mirrorOf>central</mirrorOf>
      <url>https://maven.aliyun.com/repository/public</url>
    </mirror>
  </mirrors>
</settings>
```

`<mirrorOf>central</mirrorOf>` 表示本来要去中央仓库下载的依赖，都改去这个地址下载。

反过来，有的电脑上 `settings.xml` 已经配了只在某个网络里才能访问的镜像，比如公司电脑，离开那个网络就一直卡着。这时不用改它，另写一份不带镜像的 settings，用 `-s` 指定这次用哪一份：

`~/central-settings.xml`

```xml
<settings>
  <mirrors/>
</settings>
```

```bash
mvn -s ~/central-settings.xml test
```

`spring-boot:run`、`package` 也一样在前面加 `-s ~/central-settings.xml`。

### 4.3 启动时提示端口已经被占用

启动日志的最后是一段 `APPLICATION FAILED TO START`，Description 里写着 `Web server failed to start. Port 8080 was already in use.`：8080 端口已经有别的程序在用了，最常见的是另一个终端里参考项目还开着。先找到是谁占着：

```bash
lsof -nP -iTCP:8080 -sTCP:LISTEN
```

输出里 COMMAND 一列是程序名，PID 一列是进程号。是自己开着的应用，就回到那个终端按 Ctrl+C；找不到终端了，用 `kill <PID>` 停掉。中间件的端口（13306、16379 这些）被占用，`docker compose up` 会失败，也用这条命令查，把端口号换掉。

### 4.4 不带 profile 启动失败

控制台里有 `No active profile set, falling back to 1 default profile: "default"`，接着报 `Caused by: java.lang.IllegalArgumentException: 'url' must start with "jdbc"`。用 `java -jar` 启动时忘了加 `--spring.profiles.active=dev`，原因见 2.8 节「不带 profile 会怎样」。在 IDE 里点运行按钮启动也一样，要在运行配置里把 Active profiles 填成 dev。

### 4.5 mvn test 在 contextLoads 上报错

```text
[ERROR] Tests run: 1, Failures: 0, Errors: 1, Skipped: 0, Time elapsed: 1.314 s <<< FAILURE! -- in com.fairdrop.FairdropApplicationTests
[ERROR] com.fairdrop.FairdropApplicationTests.contextLoads -- Time elapsed: 0.010 s <<< ERROR!
```

往上翻，原因和 4.4 节一样：

```text
Caused by: org.springframework.beans.BeanInstantiationException: Failed to instantiate [com.zaxxer.hikari.HikariDataSource]: Factory method 'dataSource' threw exception with message: 'url' must start with "jdbc"
```

Initializr 生成的 `FairdropApplicationTests` 要启动整个应用，跑测试时又没有 dev profile。按 2.8 节删掉这个文件。

### 4.6 Colima 上 MySQL 起来了却没有表

容器都是 healthy，应用启动也成功，但一查库就报表不存在；或者 Toxiproxy 起来了，应用却连不上 26379。原因是仓库不在家目录下面，比如放在了 `/tmp`。Colima 默认只把家目录共享给虚拟机，compose 挂进容器的建表脚本和 Toxiproxy 的配置文件在容器里是空的，MySQL 就没建表，Toxiproxy 也没有代理。

把仓库挪到家目录下面，然后连数据卷一起重建，因为建表脚本只在数据卷为空时执行：

```bash
docker compose down -v
docker compose up -d --wait
```

`down -v` 会删掉库里所有的数据，开发环境的数据删了也没关系，参考项目的种子数据下次启动会补回来。

### 4.7 登记回 202「处理中」

重启过 compose 以后，登记回 202，响应体是这样的：

```json
{"status":"PROCESSING","message":"处理中，最终款式以「我的登记」为准，请稍后查看","dropId":1}
```

查「我的登记」，`verifying` 是 true：

```json
{"dropId":1,"status":"PROCESSING","message":"已受理，正在核对，最终款式以写入名单的为准，请稍后再查","verifying":true}
```

出现这种情况，是因为 Redis 重启以后，参考项目发现执行登记的 Redis 已经换了一个进程，和预热这场发售时的那个对不上，可能丢了最近的登记记录，于是进入**核对模式**：先按库里的数据把记录重建一遍，这期间登记一律回 202。日志里能看到「登记进入核对模式」和「登记退出核对模式」两行，作者这台机器上前后隔了十几秒。退出以后再查「我的登记」就是 REGISTERED，再登记也正常回 200。核对模式为什么要有，第 12 章讲。

### 4.8 实名回 409 ID_NUMBER_ALREADY_BOUND

```json
{"type":"about:blank","title":"Conflict","status":409,"detail":"该证件已绑定其他账号","instance":"/api/users/me/real-name","code":"ID_NUMBER_ALREADY_BOUND"}
```

一个证件号只能绑一个账号。用第二个手机号再走一遍时，换一个证件号，比如 `110105200001010024`，或者自己按 GB 11643 的规则算一个校验码对得上的。

## 五、面试会怎么问

**问：你的项目里应用为什么不直连 Redis 和 RabbitMQ，要经过 Toxiproxy？**

Toxiproxy 是一个 TCP 代理，平时原样转发，需要时可以通过它的管理接口给某条连接加延迟、限速或者断开。我把应用到 Redis、应用到 RabbitMQ、Redis 主从复制这三条连接都接到它上面，集成测试就能真的模拟「Redis 连不上」「broker 断开」「主从复制延迟 1 秒」，验证系统在这些情况下回什么、会不会丢数据。登记的切主演练就是靠它给复制链路加的延迟。代价是本地多一个容器、多转一手，开发时可以设环境变量绕过它直连。

**问：为什么公共配置里不给数据库地址写一个默认值？**

公共的 `application.yml` 里连接信息都是占位符，没有默认值，本地开发的地址写在 `application-dev.yml` 里。这样忘了设 profile 时，应用在启动时就失败，报数据库地址不对；要是公共配置里写了默认值，别的环境忘了设 profile，应用会带着 dev 的账号、dev 的验证码回显跑起来，这是安全问题，而且不会马上被发现。别的环境的连接信息用环境变量 `FAIRDROP_DB_URL` 这些注入，不写进代码仓库。

**问：同一个配置项，application.yml、application-dev.yml 和环境变量里都有，用哪个？**

按 Spring Boot 的优先级，从高到低是：命令行参数（比如 `--server.port=9090`）、环境变量、profile 专属的配置文件 `application-dev.yml`、公共的 `application.yml`。所以 dev 里写的覆盖公共的，环境变量又覆盖配置文件。环境变量的名字是把配置项转成大写、点换成下划线，`spring.data.redis.port` 对应 `SPRING_DATA_REDIS_PORT`。

**问：docker compose 的 healthcheck 和 --wait 解决什么问题？**

容器「启动了」和「能用了」是两回事，MySQL 第一次启动要先初始化、执行建表脚本，这期间端口可能已经开了，连上去却报错。healthcheck 给每个容器写一条检查命令，比如 MySQL 用 `mysqladmin ping`，Redis 用 `redis-cli ping`，compose 定时执行，成功了才把容器标成 healthy。`up --wait` 等所有容器都 healthy 才返回，后面再启动应用或者跑测试就不会撞上中间件还没就绪。Redis 从节点的容器还用 `depends_on` 等主节点和 Toxiproxy 都 healthy 以后才启动。

下一章：[需求分析](03-requirements.md)
