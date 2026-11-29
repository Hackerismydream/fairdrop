# 第 04 章「库表设计」的输出出处和写法上的取舍

这份是写作用的过程材料，读者不看。章在 [../../chapters/04-schema.md](../../chapters/04-schema.md)。

机器和软件同第 02 章（[02-setup.md](02-setup.md)）。章里摘的 `schema.sql` 和 `docker-compose.yml` 是 main 的 `0f63a90`（`src/` 最后一次改动是 `72f0d59`），MySQL 8.4.13。

## 重建 MySQL 是怎么验的

共用的那套 compose（name `fairdrop`）不能动，章里 2.9 节的 `down -v`、`up` 是在一套隔离的拷贝上真跑的：

1. 在家目录下建了两个临时目录（Colima 只共享家目录，放在 `/tmp` 下挂不进去）：
   - `ref`：参考项目的样子，`docker-compose.yml` 和 `docker/` 取自 main，`schema.sql` 也取自 main；
   - `reader`：第 02 章的空工程，加上 main 的 `schema.sql`，再复制 main 的 `docker-compose.yml` 和 `docker/`。章里 2.2 到 2.6 节的几段拼起来就是这个文件，只有第 13 行在章里省成了 `-- ...`。
2. 两份都只改了 compose 的 `name`（`fairdrop` → `fairdrop-ch04`）和宿主机端口（13306 → 23306，16379 → 23379，16380 → 23380，15673 → 25673，8474 → 28474，26379 → 36379，26381 → 36381），别的一个字没动。
3. 先在 `ref` 里 `up -d --wait`，模拟读者在参考项目目录里起好的那套；再到 `reader` 里照章执行 `down -v`、`up -d --wait`。每次 `down -v` 之前先确认 `docker-compose config | grep '^name:'` 是 `fairdrop-ch04`，命令上也带了 `-p fairdrop-ch04`，删不到共用的那套。
4. `reader` 里的 `down` 删掉了 `ref` 起的 5 个容器、4 个数据卷和 1 个网络，章里只写了这几个数，没贴 compose 的输出（输出里的容器名带 `fairdrop-ch04`）。`up` 以后 5 个容器都是 Healthy。
5. `docker inspect fairdrop-ch04-mysql-1` 看挂载：`/docker-entrypoint-initdb.d/10-schema.sql` 的来源是 `reader` 目录下的 `schema.sql`，说明 MySQL 是按读者那份建的表。
6. 读者原样的 compose 文件（`name: fairdrop`，端口没改）留了一个副本，`docker-compose config -q` 没有输出，退出码 0。
7. 跑完把两个临时目录、`fairdrop-ch04` 的容器、数据卷、网络都删了。共用的那套从头到尾没停过。

`-p fairdrop-ch04` 和 compose 文件里的 `name` 是同一个东西（项目名），带上它只是多一道保险，章里读者的命令不带。

## 输出出处

章里的 mysql 命令写的是 `docker exec fairdrop-mysql-1 ...`，实际跑在隔离那套的 `fairdrop-ch04-mysql-1` 上，命令其余部分一字不差。这些输出和容器名无关。

| 章里哪一节 | 输出 | 怎么跑的 |
|---|---|---|
| 一、2.9 | `SHOW TABLES` 五张表；`SELECT COUNT(*) FROM fd_user` 是 0 | 14:03，刚 `up` 完的空库 |
| 2.2、4.3 | `CREATE TABLE drop ...` 报 1064 | 14:03，`fairdrop_test` 库。顺手试了 `CREATE TABLE user` 能建、能查，试完删了，章里只写了结论 |
| 2.8 | `@@global.time_zone`、`@@session.time_zone` 都是 +08:00，`NOW(3)` 是 14:03:33.391 | 14:03 |
| 2.8 | 会话时区改成 +00:00 以后 `NOW(3)` 是 06:03:45.720 | 14:03，比上一条晚 12 秒跑的，所以不是正好差 8 小时整的同一时刻 |
| 三 | `DESC fd_registration` | 14:03。`SHOW INDEX` 也看了：`drop_id` 是 `uk_registration_drop_user` 和 `idx_registration_drop_sku` 的第一列，`Key` 标 MUL |
| 三 | 第二次插入报 1062 `Duplicate entry '1-1'`；查出来 id 是 1 和 3 | 14:03:45，三条 INSERT 和章里一字不差 |
| 三 | 两个没实名的用户插进去；STAFF 报 3819 `chk_user_role`；截止早于开放报 3819 `chk_drop_window`；改成 12 点能插，status 是 DRAFT | 14:03:45 前后 |
| 三 | `TRUNCATE` 只打密码警告；之后三张表都是 0 行，再插一行 id 是 1 | 14:10，验证完又清掉了 |
| 2.6 组件 | 没有唯一索引两行都进去；有唯一索引第二次插入报 1062 `Duplicate entry '1-7' for key 'reg_uk.uk_registration_drop_user'` | 14:04，`fairdrop_test` 里用 `CREATE TABLE ... LIKE fairdrop.fd_registration` 建了 `reg_no_uk`（删掉唯一索引）和 `reg_uk`，两个 `docker exec` 交替执行来模拟两个连接，跑完把两张表删了。`docker exec` 不带 `-t`，输出是制表符分隔的，组件里照这个格式写 |

`mysql` 的 `-t` 让结果画成表格。没加 `-t` 时 `docker exec` 打的是制表符分隔的格式，第 02、03 章贴的就是这种；这一章要看表结构和多列的结果，统一加了 `-t`，章里第一次出现时解释了。

## 写法上的取舍

- `schema.sql` 第 13 行「主键这一批用自增，后续章节换成分布式 ID。」有「这一批」，章里省成 `-- ...`，正文说了省掉的是主键的约定、第 18 章换。
- `docker-compose.yml` 第 40 行注释「省内存：虚拟机只有约 5.8GB，还有别的容器」说的是作者这台机器，章里省成 `# ...`，正文只说下面两项和 `mem_limit` 是限制内存用的。
- `schema.sql` 是按表分段给的，每段上面都写了文件路径，拼起来就是整个文件。
- 章里的时间示例 `2026-12-01 10:00:00` 是造的数据，不是写作日期。三节 INSERT 里的 `accepted_at` 是跑的时候随手给的值，`created_at` 是真实的执行时间，章里说了读者看到的是自己执行的时间。
- ER 图用 Mermaid 11.4.1 在无头 Chrome 里渲染过，没有报错，截图在 `../review/04-er-mermaid.png`。

## 没验的

- 4.2 节「Colima 上工程放在家目录外面」没有在这一章重跑，照第 02 章 4.6 节写的。
- 4.6 节「时区没设」没有拿一个不带 `--default-time-zone` 的 MySQL 去跑，2.8 节用会话时区 +00:00 代替演示了同样的 8 小时差。
