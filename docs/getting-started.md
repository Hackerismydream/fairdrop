# 从零到跑通

按顺序做一遍：起中间件、跑测试、启动后端、走一遍登录、建一场发售并登记，最后起前端。也可以把后端和前端都放进容器里跑，见最后的[全部跑在容器里](#全部跑在容器里full-profile)。

下面的命令都在仓库根目录执行。输出里的 token、时间和 id 每次都不一样。遇到问题先看 [faq.md](faq.md)。

## 环境要求

- JDK 17 或更高（作者用的是 JDK 21）
- Maven 3.9
- Docker 和 docker compose（Docker Desktop、Colima 都可以；作者用的是 Colima）。每个容器都设了内存上限：MySQL 768MB、Redis 每个 384MB、RabbitMQ 512MB、Toxiproxy 64MB
  - 实测占用：5 个容器刚起来、没有负载时，`docker stats` 的读数合计约 350MB
  - 测试条件：2026-11-28，Apple M1 Pro，Colima 0.10.3 虚拟机 4 vCPU、6GiB（`docker info` 显示约 5.8GiB）
  - 各容器读数：MySQL 202MB、RabbitMQ 133MB，两个 Redis 和 Toxiproxy 各约 4MB
- Node 22.12 或更高，只有前端要用（作者用的是 Node 26）
- 可选：make。根目录的 `Makefile` 把常用命令包了一层，`make help` 列出全部 target。下面每一步都写了原始命令，不装 make 也能走完。

## 拿到代码

```bash
git clone <仓库地址> fairdrop
cd fairdrop
```

用 Colima 的话，仓库要放在家目录下面。Colima 默认只把家目录挂进虚拟机，放在别处时，compose 挂载的初始化脚本和 Toxiproxy 配置在容器里是空的，见 [faq.md](faq.md#colima-上起不来或者表没建)。

## 一键起环境

```bash
docker compose up -d --wait     # 等所有容器健康后返回
docker compose ps
```

用 make 的话是 `make up`。

> 有的机器上 docker 没装 compose 插件，只有独立的 `docker-compose` 命令（比如用 Homebrew 装的），用法一样：`docker-compose up -d --wait`。

compose 的项目名固定为 `fairdrop`。MySQL 首次启动时会自动执行两个脚本：

1. `docker/mysql/init/00-databases.sql`：建测试库。
2. `src/main/resources/db/schema.sql`：在 `fairdrop` 库上建表。

这两个脚本**只在数据卷为空时执行**。拉了新代码、表结构变了（加了索引、加了列）时，跑一遍迁移，不用删数据卷：

```bash
make db-migrate      # 按顺序执行 db/migrations/ 下的全部迁移，fairdrop 和 fairdrop_bench 两个库；重复执行没有影响
```

迁移的约定见 [database.md 的「约定」](database.md#1-约定)。想从头来过，也可以连数据卷一起重建：`docker compose down -v && docker compose up -d --wait`。

整台机器只有一套 compose。跑测试、起应用、跑压测、手动重启 Redis 之前先拿 compose 锁：`make test` 这类入口自己会拿，手动操作先 `make lock-shell`，见 [testing.md 的「compose 锁」](testing.md#compose-锁)。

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
| 应用 | 8080 | 8080 | — | 宿主机上的后端，或者 full profile 的 `app` 容器 |
| 前端（full profile） | 8081 | 80 | — | `web` 容器里的 nginx，`/api` 反代到后端 |
| 前端开发服务器 | 5173 | — | — | `npm run dev` |

## 跑测试

```bash
docker compose up -d --wait
mvn test                                  # 全部测试；或者 make test
mvn test -DexcludedGroups=integration     # 只跑单元测试，不需要中间件；或者 make unit-test
```

`~/.m2/settings.xml` 配了内网镜像、下载很慢或卡住的话，换一份只连 Maven Central 的 settings，见 [faq.md](faq.md#maven-下载卡住或者走了内网镜像)。

测试分几类、各连哪个库、测试被中断以后怎么恢复共享的状态、故障注入的测试怎么做，见 [testing.md](testing.md)。

## 启动应用

```bash
make run                               # 起中间件，带上演示用的实名密钥，mvn spring-boot:run（默认 dev profile）
# 或者自己设密钥
export FAIRDROP_REAL_NAME_PEPPER=dev-only-pepper-do-not-use-outside-local-machine
mvn spring-boot:run
# 或者
mvn -DskipTests package
java -jar target/fairdrop-0.1.0-SNAPSHOT.jar --spring.profiles.active=dev
```

实名 HMAC 的密钥（`fairdrop.real-name.pepper`）只从环境变量 `FAIRDROP_REAL_NAME_PEPPER` 读，dev profile 里也不写死。没设就启动失败，日志里说明怎么设。`make run`、`make full-up`、`bench/app.sh` 没设时用 `.env.example` 里的演示值 `dev-only-pepper-do-not-use-outside-local-machine`，只能在本机开发用；测试 profile 在 `application-test.yml` 里有自己的测试值。这个演示值和以前写在 `application-dev.yml` 里的值一样，已有开发库里的实名哈希照样对得上。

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

这些变量的清单和占位写法见根目录的 `.env.example`。

### 种子数据

dev profile 每次启动都会检查一遍种子数据，缺什么补什么，重复启动不会重复插入：

- 4 家虚构的示例门店（上海）；
- 1 个管理员，手机号 `13800000000`（配置项 `fairdrop.dev.admin-phone`）；
- 1 场登记中的潮玩发售，两个款式。开放时间取启动时刻的整点往前 1 小时，截止时间是开放后 7 天。

想看课程里那家球鞋店，用球鞋外壳启动：

```bash
FAIRDROP_SKIN=sneaker make run
```

种子发售会换成「【示例】限量球鞋 首发登记」，42 码 2 双、43 码 3 双，每双 699 元。用户端只看得到当前外壳的发售，换回潮玩后原来的发售还在。

发售时间不写死在 SQL 里，所以任何时候 clone 下来跑，都有一场登记中的发售。

## 走一遍登录流程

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

## 用管理接口建一场发售

0.4.0 给 `fd_store` 加了一列 `enabled`。更早建的开发库数据卷里没有这一列，查门店的 SQL 会因为找不到列而失败。二选一：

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

## 走一遍登记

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

再点一次登记：落库之后是 200 `ALREADY_REGISTERED`（款式和时间取库里的）；换成款式 2 是 409 `REGISTRATION_SKU_LOCKED`。第 3 步之后马上再点（库里还没有这行、又在 3 秒的重发冷却里）会拿到 202「处理中，请稍后查看」，这是预期的，见 [design.md 的「202 是什么意思」](design.md#202-是什么意思)。

管理员查开抽前检查。先按「走一遍登录流程」的第 1、2 步用 `13800000000` 登录，拿到管理员 token：

```bash
curl -s -H "Authorization: Bearer <管理员 token>" localhost:8080/api/admin/drops/1/draw-readiness
# {"dropId":1,"ackMode":"BROKER_CONFIRM",...,"deadlinePassed":false,...,
#  "mainQueue":{"name":"fairdrop.registration","ready":0,"unacked":0,"consumers":1},...,
#  "dbRegistrations":1,"redisBitcount":1,...,"ready":false,"reasons":["还没到截止时间（按 Redis 时钟，还差 166 小时 4 分）"]}
```

种子发售要 7 天后才截止，所以这里 `ready` 一定是 `false`。普通用户的 token 查这个接口是 403，不带 token 是 401。

## 起前端

要求 Node 22.12 或更高。先起好 compose 和后端（dev profile，8080 端口），再：

```bash
cd web
npm ci
npm run dev                            # http://127.0.0.1:5173；或者在根目录 make web-dev
```

Vite 把 `/api` 转发到 `http://127.0.0.1:8080`，后端在别处时设环境变量 `FAIRDROP_API`。打包用 `npm run build`（或 `make web-build`），产物在 `web/dist/`。

演示账号：

- 管理员：`13800000000`（dev 种子数据）。
- 普通用户：任意一个 170 开头的 11 位号码，第一次登录时自动注册。
- 验证码：dev 环境下直接显示在登录页上，标着「仅开发环境」。同一个号码 60 秒内只能获取一次。
- 实名：演示版只检查证件号的格式和校验位，一个证件号只能绑定一个账号。

页面、登记结果的说法、走查脚本和截图见 [frontend.md](frontend.md)。

## 全部跑在容器里（full profile）

不想在本机装 JDK、Maven 和 Node 的话，可以把后端和前端也放进容器里跑。`docker-compose.yml` 里有两个只在 `full` profile 下启动的服务：

| 服务 | 镜像 | 宿主机端口 | 说明 |
|---|---|---|---|
| `app` | 根目录 `Dockerfile` 构建，`fairdrop-app:local` | 127.0.0.1:8080 | Maven 打包后放进 JRE 镜像，用 dev profile 启动，经 Toxiproxy 连 Redis 和 RabbitMQ |
| `web` | `web/Dockerfile` 构建，`fairdrop-web:local` | 127.0.0.1:8081 | node 打包，nginx 提供静态文件，`/api` 反代到 `app:8080` |

```bash
docker compose --profile full up -d --build --wait     # 或者 make full-up；第一次要下载依赖、打包，比较慢
curl -s http://127.0.0.1:8081/api/skin                 # 经 nginx 访问后端：{"skin":"trendy-toy"}
```

浏览器打开 http://127.0.0.1:8081 。演示账号和上一节一样。

- 两个镜像的构建都只用 Dockerfile 的基础语法，没有 buildx 的 Docker（比如 Homebrew 装的 Colima 环境）也能构建。
- 后端容器占用宿主机的 8080。宿主机上已经用 `mvn spring-boot:run` 起了后端的话，先停掉它。
- 后端容器和宿主机上的后端连的是同一套中间件、同一个开发库 `fairdrop`。full profile 起着的时候跑 `mvn test`，测试注入的 Toxiproxy 故障也会影响容器里的后端，和「开发应用开着时跑测试」一样（见 [testing.md](testing.md#跑测试)）。
- 改了代码要重新构建：`docker compose --profile full up -d --build --wait`。

## 停掉环境

```bash
docker compose --profile full down        # 或者 make down；中间件和 full profile 的容器一起停，数据卷保留
docker compose --profile full down -v     # 连数据卷一起删，表结构改了要这么做
```

只起过中间件时，`docker compose down` 也行。起过 full profile 的话要带上 `--profile full`，不然 app 和 web 不会停。
