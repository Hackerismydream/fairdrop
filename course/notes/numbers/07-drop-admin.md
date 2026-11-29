# 第 07 章「发售和款式的管理」的数字出处和实际跑的命令

这份是写作用的过程材料，读者不看。章在 [../../chapters/07-drop-admin.md](../../chapters/07-drop-admin.md)。

## 怎么跑的

- 2026-11-29，参考项目当时的 main 打成 jar，`java -jar ... --spring.profiles.active=dev --server.port=18082`，加上 `--logging.level.com.fairdrop.drop=DEBUG --logging.level.org.springframework.jdbc.support.JdbcTransactionManager=DEBUG`。中间件是几个 worker 共用的那一套 compose（MySQL、Redis、RabbitMQ），不是我起的。
- 参考项目的 `/api/admin` 要管理员，实际命令都带了 `-H "Authorization: Bearer <dev 管理员的 token>"`，端口是 18082；章里写成读者工程的样子（8080、不带 token），请求体和响应一字没改。
- 库里原来有两场示例发售（1、2 号，别人建的），所以这一章新建的第一场是 3 号。
- 章里写的 `mvn spring-boot:run -Dspring-boot.run.arguments="..."` 另外在 18083 上起过一次，确认两个 DEBUG 日志都打出来了，然后停掉。
- 跑到取消 5 号那一步时，共用的 MySQL 被另一个 worktree 的测试临时切成了只读，三个请求回了 500（日志里是 `The MySQL server is running with the --read-only option`）。这三个请求没有改到数据，等只读解除以后重跑，章里用的是重跑的输出。
- 2.7 节「要从参考项目搬的东西」另外在一个照读者工程搭的小工程上验证过（在临时目录里，不进仓库）：只放 `common` 包、`drop` 包（`AdminDropService` 去掉 `RegistrationGate` 和预热，`DropController` 只留列表）、`config/FairdropProperties.java`、`config/ClockConfig.java`、`skin/`（不含 `SkinController.java`），启动类加 `@ConfigurationPropertiesScan`，`application.yml` 加章里那段 `fairdrop:`。编译通过，启动日志里有当前外壳 `trendy-toy`，新建回 201（10 号），发布回 `PUBLISHED`、`UPCOMING`，取消回 `CANCELLED`。10 号是这次留下的，已经是已取消。
- 同一个小工程，换一份去掉 `real-name` 的配置（`--spring.config.location=...`）启动，失败，报 `Binding to target com.fairdrop.config.FairdropProperties failed`、`Property: fairdrop.realName`、`Reason: 不能为null`，就是 2.7 节贴的那几行。
- 跑完以后把还处在已发布的 6、7 号和 4.1 节演示用的 9 号取消了，免得出现在别人的用户端列表里。3、8 号是草稿，留着。

## 数字出处

| 数字 | 章里哪一节 | 出处 |
|---|---|---|
| 10 个并发发布：1 个 200、9 个 409 | 2.10 的 predict 和命令输出；五、第一问 | 6 号上跑 `seq 1 10 \| xargs -P 10 ... \| sort \| uniq -c`，输出 `1 200`、`9 409`；7 号上又跑一次、按响应体的 `code` 统计，`9 DROP_NOT_DRAFT`、`1 OK 200`。参考项目 `AdminDropIntegrationTest.publish_concurrently_onlyOneSucceeds` 断言的也是 1 个成功 |
| 回滚的是 4 号，下一场是 5 号 | 2.7 的 predict 和输出；第三节第 2 步 | DEBUG 日志里款式 INSERT 的 `Parameters: 4(Long), ...`，之后 `Initiating transaction rollback`；`GET /api/admin/drops/4` 回 404；下一个 `POST` 回 `"id":5` |
| 一页 8 场发售、3 条 SQL（COUNT、查发售、`IN` 查款式） | 2.12；五、第三问 | `GET /api/admin/drops?page=1&size=20` 时的 DEBUG 日志，`IN` 里 8 个问号，款式 `Total: 10` |
| 用户端列表 2 条 SQL | 没写进章（只在组件和图的思路里） | `GET /api/drops` 时的 DEBUG 日志 |
| 图里的 21 条和 2 条 | 2.12 的图 | 按一页 20 场算出来的：1 条查发售 + 20 条查款式；1 条查发售 + 1 条 `IN`。都不算 COUNT。没有实测 N+1 的写法（参考项目里没有这种代码） |
| 差 8 小时 | 4.1 | Asia/Shanghai 是 +08:00；实测 `"2026-12-20T12:00:00Z"` 存进去是 `"opensAt":"2026-12-20T12:00:00"`（9 号） |
| 128、64、20、1 到 1440 | 2.1、2.4 | `schema.sql` 的 `VARCHAR(128)`、`VARCHAR(64)`、`chk_drop_payment`；`DropForm` 的 `@Size`、`@Min`、`@Max` |
| `IN ()` 报 1064 | 2.12、4.5 | 在共用库里直接执行 `SELECT id FROM fd_drop_sku WHERE drop_id IN ()`，回 `ERROR 1064 (42000)`；MyBatis-Plus 拼出 `IN ()` 这一点没有实测，依据是 `DropSkuMapper` 里的注释 |

## 章里贴的输出对应的请求

按实际跑的顺序：

1. `POST /api/admin/drops`（3 号，两个款式）→ 201，`skus` 的 id 是 5、6。
2. `POST /api/admin/drops`（款式重名）→ 400 `DROP_SKU_NAME_DUPLICATE`；DEBUG 日志见 2.7。
3. `GET /api/admin/drops/4` → 404；`POST /api/admin/drops`（`skus: []`）→ 201，5 号。
4. `docker exec ... mysql -t ...` 看 3、4、5 号（章里第三节第 12 步用的是后来不带 `-t`、带 `--default-character-set=utf8mb4` 重跑的输出，只查 3、4 号）。
5. `POST /api/admin/drops/5/publish` → 409 `DROP_SKUS_EMPTY`；`GET /api/admin/drops/5` → 还是 `DRAFT`。
6. `PUT /api/admin/drops/5`（一个款式）→ 200，款式 id 9；`POST .../5/publish` → 200 `PUBLISHED`、`UPCOMING`；再发布 → 409；再 `PUT` → 409。
7. `POST .../5/cancel` → 200 `CANCELLED`；再取消 → 409 `DROP_NOT_CANCELLABLE`。
8. 新建 6 号，10 个并发发布；新建 7 号，再跑一次。
9. 新建 8 号（截止时间已过）→ 201；发布 → 409 `DROP_ALREADY_CLOSED`。
10. 缺 `skus`、时间反了 → 400；带 `+08:00` → 400 `Failed to read request`；带 `Z` → 201（9 号）；`?status=draft` → 400 `Failed to convert`；空标题加 `[null, 名额 0]` → 400 三处错误。
11. `GET /api/drops` → 当时 6、7、2、1 号（章里只留了 6 号，其余用 `...`）。
12. 取消 9 号以后，`GET /api/admin/drops?status=DRAFT&size=2` → 8、3 号，`total` 2。
