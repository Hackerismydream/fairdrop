# 第 02 章「环境准备」的输出出处和写法上的取舍

这份是写作用的过程材料，读者不看。章在 [../../chapters/02-setup.md](../../chapters/02-setup.md)。

章里贴的输出都是 2026-11-29 在作者的机器上真跑出来的：Apple M1 Pro，macOS，Colima 起 Docker，JDK 21.0.11，Maven 3.9.16，Docker 29.5.2，Docker Compose 5.3.1（独立的 `docker-compose` 命令，没有 `docker compose` 子命令）。参考项目用的是 main 的 `90ea519`（SYNC_DB 那几个提交之后的 main 也重新核对过，02 摘的配置没有变）。

## 输出出处

| 章里哪一节 | 输出 | 怎么跑的 |
|---|---|---|
| 2.1 | `java -version`、`mvn -v`、`docker-compose version` | 本机直接跑。`mvn -v` 里带本机路径的两行和构建号没有贴，章里改成了 `(...)` |
| 4.1 | `docker: unknown command: docker compose` | 本机没有 compose 插件，原样贴 |
| 2.2 | `docker-compose ps` | 12:46 在参考项目目录 `docker-compose up -d --wait` 之后跑的（章里命令写成 `docker compose`）；compose 的 `name` 就是 `fairdrop`，容器名和读者的一样。端口那一列太长，章里截了 |
| 2.3 | `Tests run: 51` | `mvn test -DexcludedGroups=integration`，只跑单元测试 |
| 2.4 | 启动日志两行、健康检查 | 参考项目 `mvn spring-boot:run`，13:12 那一次（`Started ... in 2.822 seconds`）。秒数章里写了「每次不一样」 |
| 2.5–2.7 | 登录、实名、登记、「我的登记」、管理员开抽前检查、登出 | 13:12 前后一口气跑完的一组，手机号 13900020003，库里 user id 8。验证码、token、`acceptedAt` 都是这一次的；章里没有贴 user id |
| 2.7 | `dbRegistrations` 6、「还差 163 小时 47 分」 | 同一组。开抽前检查的响应很长，中间用 `...` 省掉了几项，章里写明了 |
| 2.8 | Initializr 生成的文件列表 | 12:49 用章里的 curl 命令下载的，`bootVersion` 没有指定，生成的是 Spring Boot 4.2.0 |
| 2.8 | 空工程启动日志、健康检查、404 | 13:33 那一次（`Started ... in 2.106 seconds`），工程在作者的临时目录，不在仓库里 |
| 2.8 / 4.4 | 不带 profile 启动失败 | 空工程，`java -jar` 不带 `spring.profiles.active` |
| 4.5 | `contextLoads` 报错 | 空工程，Initializr 生成的测试没删时跑 `mvn test` |
| 4.3 | 端口已经被占用 | 先起一个参考项目，再起第二个 |
| 4.7 | 两条 202 响应、核对模式前后十几秒 | 12:47:56 登记进入核对模式，12:48:13 退出，按库重建了 4 人，前后 17 秒。起因是这一轮 compose 刚起来时 Redis 是新进程，而库里的发售之前在另一个 Redis 进程上预热过 |

## 端口

作者跑参考项目和空工程时，应用端口用的是 18081（这台机器上同时有别的 worker 在跑应用）。章里的命令和输出一律写成读者默认的 8080：命令里的端口改了，日志里线程名里的 `18081` 用 `...` 盖掉了。中间件的端口（13306、16379、26379、26381 等）就是 compose 里写的，没有改。

## 种子数据为什么是 5 家门店

`DevDataInitializer` 只在 `fd_store` 为空时插 4 家示例门店。作者这套 compose 的数据卷在跑 02 之前已经有别的章建过一家门店，所以启动日志写的是「门店 5 家」。章里照实贴了 5，后面一句解释了新数据卷上是 4 家。

`dbRegistrations` 是 6 也是同样的原因：这套库里这场发售之前已经有别的登记（作者前几轮试跑用的 user id 6、7 也在里面），章里这一轮的 user id 8 是第 6 个。

## 写法上的取舍

- **compose 在哪个目录起**：这一章 compose 只在参考项目的目录里起，读者的空工程连上同一套中间件，不复制 `docker-compose.yml`。读者第一次在自己的目录起 compose 是第 04 章写完 `schema.sql` 以后。这样安排是协调方定的（问题 1 的回复）。
- **Initializr 生成 Spring Boot 4**：start.spring.io 现在只给 4.0.10 到 4.2.x 几个版本（11-29 查过 metadata），没有 3.5.x。章里让读者生成骨架以后整个换成参考项目的 `pom.xml`，没有让读者改生成的那份。章里写「没有在 Spring Boot 4 上跑过」，没有写 Spring Boot 4 具体改了什么，因为没有验证。
- **Maven 镜像**：作者这台机器要用一个本机的 `settings.xml` 才能下依赖，这个参数没有写进章里。4.2 只写了公开的做法：在 `~/.m2/settings.xml` 里配一个公开的镜像。
- **`pom.xml` 里省掉的一行**：`<!-- ... -->` 替换的是参考项目 `pom.xml` 里 RabbitMQ 依赖上面那句「这一批还没有消息收发，先把连接配好，第 3 章登记削峰会用到」。这句注释说的是旧章号，在 src 里已经过时，见报告。
- **`application.yml` 里省掉的几段**：`# ...` 替换的是 `fairdrop.*`、`mybatis-plus.*` 等后面章才用到的配置，章里写了「后面各章用到时再加」。
- **身份证号**：章里实名用的是 310110199909090020。`docs/getting-started.md` 里的示例号 11010519491231002X 在作者这套库里已经绑给了 user id 6，照抄会回 409，所以 4.8 写了这种情况。
- **登录流程里贴了 token**：token 和验证码每次不同，章里没有说「照抄」，后面的命令都用 `$TOKEN` 变量。

## v5 写稿记录（2026-12-07）

- **改动**：按 `plan-v5.md`（4B 对照参考仓库学法）从 976 行瘦身至 255 行：砍掉新建 `my-fairdrop` 空工程样板段落与 `02-two-projects.png`；对齐当前 `main` 的 `Makefile`（`make up` / `make unit-test` / `make run` / `make full-up` / `make db-migrate`）、`FAIRDROP_REAL_NAME_PEPPER` 必填环境变量、`pom.xml` 最新依赖分组与双管理员种子逻辑；走查命令全部改为 shell 可直接赋值的双引号占位并补齐 `GET /api/drops` 与 `$ADMIN` 完整命令。
- **机械检查**：`check.py` 一级 0、二级 0；`residue-check.sh` A/B/C/D 全部清零；2 张图（含 `-m`）、1 个组件、9 处链接全部校验通过。
- **独立审稿（Codex Gate 2）**：已全部修正 A 类 6 项（shell 可运行占位、完整 `$ADMIN` 走查、`make full-up` 8080 端口冲突、`down -v` 删数据提示、Toxiproxy 完整镜像名、`pom.xml` 依赖归属、异步落库后重发与核对模式排空条件、精简重复段落）。
