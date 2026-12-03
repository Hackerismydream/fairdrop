# 参与贡献

欢迎提 issue 和 pull request。这个仓库也是一门课的配套代码，改动会影响课程里的对照，所以先开 issue 说一下想改什么，再动手。

## 跑起来

要装好 JDK 17 以上、Maven 3.9、Docker（带 compose）和 Node 22.12 以上。

```bash
make up         # 起中间件：MySQL、Redis 主从、RabbitMQ、Toxiproxy
make run        # 后端，dev profile，http://127.0.0.1:8080
make web-dev    # 另开一个终端：前端 http://127.0.0.1:5173
```

不装 make 的话，每个 target 对应的原始命令见 `make help`。完整步骤见 [docs/getting-started.md](docs/getting-started.md)，遇到问题先看 [docs/faq.md](docs/faq.md)。

## 跑测试

```bash
make unit-test      # 后端单元测试，不需要中间件
make test           # 后端默认套件，自动创建并清理一次性中间件
make web-test       # 前端：lint、类型检查、Vitest
```

集成测试连 compose 起的真实 MySQL、Redis 和 RabbitMQ，会临时改 Toxiproxy 和库的只读开关，测试中断后怎么恢复见 [docs/testing.md](docs/testing.md)。改了前端页面的，跑一次 `cd web && npm run e2e` 重截 `docs/screenshots/`。

提交 pull request 前，后端和前端的测试都要过。改了接口、配置或命令，同时改 README 和 `docs/` 里对应的说明。涉及性能的改动，写明测试条件（机器、并发、样本量），数字照原始结果写，结果放进 `bench/results/`。

## 提交信息

用中文，第一行是「范围：做了什么」，范围写模块或文档的名字，例如：

```text
登记：确认超时以后回 202，不再回 500
文档：getting-started 补上 Colima 的端口转发
```

第一行不超过 50 个字。需要的话空一行再写正文：为什么改、怎么验证的、有没有要注意的地方（表结构变了要不要重建数据卷之类）。

## 不收的改动

- 加进来的数字没有原始结果、没写测试条件；
- 只改格式、和功能无关的大范围重排；
- 引入 Maven Central 和 registry.npmjs.org 以外的依赖源。
