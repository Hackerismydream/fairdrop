# 常见问题

## 构建和依赖

### Maven 下载卡住，或者走了内网镜像

本项目的依赖全部能从 Maven Central 解析。`~/.m2/settings.xml` 里配了内网镜像、下载很慢或卡住的话，可以临时用一份不带 mirror 的 settings，比如存成 `~/central-settings.xml`：

```xml
<settings xmlns="http://maven.apache.org/SETTINGS/1.0.0">
  <mirrors/>
</settings>
```

然后 `mvn -s ~/central-settings.xml test`，打包和 `spring-boot:run` 也一样加 `-s`。想和平时的本地仓库分开，可以再加一行 `<localRepository>某个目录</localRepository>`。

用 make 的话，把参数放进 `MVN_ARGS`：

```bash
make test MVN_ARGS="-s ~/central-settings.xml"
```

Docker 镜像里的构建不受影响：`Dockerfile` 用的 Maven 镜像没有配 mirror，宿主机的 `~/.m2` 也不会进镜像，依赖直接从 Central 下载。

### npm 装依赖走了别的源

`web/.npmrc` 把源固定成了 `https://registry.npmjs.org/`，`package-lock.json` 里的包都从这个源下载。在 `web/` 目录下执行 `npm ci`，这份配置就会生效，不受全局 npm 配置影响。

### Node 版本不对

`web/package.json` 要求 Node 22.12 或更高（`engines`），Vite 8 也要这么新的版本。作者用的是 Node 26，CI 和前端镜像用的是 Node 24。

## Docker 和 compose

### 本机没有 `docker compose` 子命令

用独立的 `docker-compose` 命令（比如 Homebrew 装的），参数一样：`docker-compose up -d --wait`。`Makefile` 和 `bench/` 下的脚本会自己判断用哪个。`--wait` 要 compose v2 以上。

### Colima 上起不来，或者表没建

- **仓库要放在家目录下面**。Colima 默认只把家目录挂进虚拟机。compose 里挂载了 `docker/mysql/init/`、`src/main/resources/db/schema.sql` 和 `docker/toxiproxy/toxiproxy.json`，仓库在 `/tmp` 这类目录下时，这些文件在容器里看不到：MySQL 起来了但没有建表和测试库，Toxiproxy 没有代理。挪到家目录下以后要 `docker compose down -v` 再 `up`，因为初始化脚本只在空数据卷上执行一次。
- **内存**：作者的 Colima 虚拟机是 4 vCPU、6GiB。compose 给每个容器设了内存上限（MySQL 768MB、两个 Redis 各 384MB、RabbitMQ 512MB、Toxiproxy 64MB；full profile 再加后端 768MB、前端 64MB）。虚拟机内存小，或者同时跑着别的容器时，可以 `colima stop` 后用 `colima start --memory 6` 调大。
- **没有 buildx**：Homebrew 装的 Docker CLI 往往没有 buildx 插件。这时 `docker build` 用已经弃用的经典构建器，会打印一段 `DEPRECATED` 警告；`docker-compose build` 也会提示要装 buildx，然后照样用经典构建器构建。两个 Dockerfile 只用了经典构建器支持的语法，警告可以不管。

### 改了 `schema.sql`，开发库没变化

MySQL 初始化脚本只在空数据卷上执行，要 `docker compose down -v` 再 `up`。测试库不受影响，每次跑测试都会重建。

### 开发库里没有 `fd_store.enabled` 列

0.4.0 加管理接口时给 `fd_store` 加了这一列，更早建的数据卷里没有，查门店会失败。重建数据卷，或者只加这一列，命令见 [getting-started.md 的「用管理接口建一场发售」](getting-started.md#用管理接口建一场发售)。

### 容器名不是 `fairdrop-mysql-1`

测试和 `bench/` 下的脚本按 compose 默认的容器名 `docker exec`（`fairdrop-mysql-1`、`fairdrop-rabbitmq-1`、`fairdrop-redis-master-1` 等）。compose 文件里写死了项目名 `fairdrop`，不要用 `-p` 改项目名，也不要设 `COMPOSE_PROJECT_NAME`。

## 端口

### 端口被占用

端口是课程统一规定的，先停掉占用这些端口的其他程序。查是谁占的：

```bash
lsof -nP -iTCP:13306 -sTCP:LISTEN
```

用到的端口：

| 端口 | 谁用 |
|---|---|
| 13306、16379、16380、15673、15674、8474、26379、26381 | compose 起的中间件，见 [getting-started.md 的端口表](getting-started.md#端口表) |
| 8080 | 后端（宿主机上的 `mvn spring-boot:run`，或者 full profile 的 `app` 容器，两者只能起一个） |
| 8081 | full profile 的 `web` 容器 |
| 5173 | 前端开发服务器 `npm run dev`（`strictPort`，被占用时直接报错，不会换端口） |
| 4173 | `npm run preview` |

5173 被别的程序占着、又不能停的话，可以 `npm run dev -- --port 5174`，这时跑走查脚本要设 `FAIRDROP_WEB=http://127.0.0.1:5174`。

### full profile 起不来，提示 8080 已被占用

宿主机上已经起了后端（`mvn spring-boot:run` 或 `java -jar`）。先停掉它，再 `docker compose --profile full up -d --wait`。

## 运行

### 不带 profile 启动直接失败

这是故意的。公共配置里没有任何连接默认值，免得哪台机器忘了设 profile，就带着 dev 账号和 dev 验证码回显跑起来。本机开发用 dev profile（`mvn spring-boot:run` 默认带上），别的环境要提供的环境变量见 [getting-started.md 的「启动应用」](getting-started.md#启动应用)和根目录的 `.env.example`。

### 测试被中断以后，开发环境的 RabbitMQ 断开了或者库只读了

登记测试会临时改 Toxiproxy、MySQL 的 `read_only` 和 RabbitMQ 的内存水位，测试被强行中断时来不及改回来。恢复命令见 [testing.md 的「跑测试」](testing.md#跑测试)。

### full profile 的后端容器一直不健康

看日志：`docker compose --profile full logs app`。常见原因是中间件还没起好，或者开发库的表结构是旧的（见上面的 `fd_store.enabled`）。
