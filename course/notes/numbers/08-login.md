# 第 08 章「短信验证码登录」的数字出处和实际跑的命令

这份是写作用的过程材料，读者不看。章在 [../../chapters/08-login.md](../../chapters/08-login.md)。

## 怎么跑的

- 2026-11-29，参考项目当时的 main 打成 jar，`java -jar ... --spring.profiles.active=dev --server.port=18082`。中间件是几个 worker 共用的那一套 compose，不是我起的，没有重建、没有清库。
- 章里的命令写成读者工程的样子（8080 端口），请求体和响应一字没改。实际跑的端口是 18082，读者工程的几个变体跑在 18084。
- 手机号都用 `1390808` 开头，和别的章、别的 worker 的数据分开。库里原来有 8 个用户，所以这一章第一个新用户是 9 号。
- 章里贴的 token（9 号用户的）在第三节第 11 步登出了，`EXISTS` 是 0。
- 第二节 2.9 到 2.11、第四节 4.3 和 4.4 的输出，有几处是在照读者工程搭的小工程上跑的（在临时目录里，不进仓库），见下面「读者工程」。

## 用到的手机号和用户

| 手机号 | 用户 | 用在哪 |
|---|---|---|
| 13908080001 | 9 | 发码、429、试错 1 次、登录、同一个验证码再登录、Redis 里的 key 和 Hash、登出 |
| 13908080002 | 没有 | 连输错 5 次，第 5 次 `CODE_ATTEMPTS_EXCEEDED`，再输对 `CODE_EXPIRED`；一次都没登录成功，库里没有这一行 |
| 13908080003 | 10 | 10 个并发登录，按状态码统计 |
| 13908080005 | 11 | 10 个并发登录，按响应体的 `code` 统计 |
| 13908080004 | 12 | 改成管理员：旧 token 403、查看自己是 ADMIN、60 秒后重新登录拿新 token、管理接口 200 |
| 13908080011 | 13 | 读者工程 reader08 的整条流程 |
| 13908080014 | 14 | 读者工程 reader08-wrong（ThreadLocal 不清理） |
| 13908080015 | 15 | 读者工程 reader08-s28（只有第一层拦截器） |
| 13908080016 | 16 | 读者工程 reader08-wrong（路由前缀判断） |
| 13908080017 | 17 | 18082 签发的 token 拿到刚启动的 reader08 上用 |

12 号是我自己的用户，按 2.11 节改成了 ADMIN；写完第 09 章收尾时改回了 USER。它的两个 token 那时已经闲置过期，登出回 401。

## 数字出处

| 数字 | 章里哪一节 | 出处 |
|---|---|---|
| 冷却 60 秒、验证码 300 秒、试错计数 300 秒、token 1800 秒、试错上限 5 次 | 第一节、2.4、2.7 | `application.yml` 的 `fairdrop.auth`；实测 `TTL` 冷却 60、验证码 300、计数 -2（还没输错），输错一次后计数 1、`TTL` 300；登录后 token 的 `TTL` 1799 |
| 第二次发码 429，`Retry-After: 59` | 2.7 | 9 号的手机号连发两次，`curl -i` 的响应头。紧接着用 `redis-cli TTL` 查冷却 key 是 60：`RedisTemplate.getExpire(key, SECONDS)` 调的是 `PTTL` 再按 `TimeUnit` 换算（往下取整，spring-data-redis 3.5.13 的字节码里看过），Redis 的 `TTL` 是四舍五入 |
| 10 个并发登录：1 个 200、9 个 400 | 2.8 的 predict 和命令输出；五、第二问 | 13908080003 上跑 `seq 1 10 \| xargs -P 10 ... \| sort \| uniq -c`，输出 `1 200`、`9 400`；13908080005 上又跑一次、按响应体的 `code` 统计，`9 CODE_EXPIRED`、`1 OK` |
| 前 4 次 `CODE_MISMATCH`，第 5 次 `CODE_ATTEMPTS_EXCEEDED` | 2.8；第三节第 6 步 | 13908080002 上连输错 5 次，之后输对回 `CODE_EXPIRED` |
| 续期：1779 → 闲置 20 秒 1758 → 请求一次公开接口 1800 | 2.9 | 9 号的 token，脚本里 `redis-cli TTL`、`sleep 20`、`GET /api/drops`、再 `TTL` |
| 32 字节、43 个字符 | 2.5、2.9 | `TokenStore.newToken`、`BearerToken.FORMAT`；32 字节 base64url 无填充是 ⌈32×4/3⌉ = 43 |
| 100 万种、20 万分之一 | 2.8 | 6 位数字 10^6 种，5 次 / 10^6 |
| 普通用户：`/api/admin/drops` 403、`/api;x=1/admin/drops` 403、`/api/%61dmin/drops` 403 | 2.10；第三节第 9 步 | 18082 上用 9 号的 token；不带 token 时这几种都回 401。另外试过 `/api/admin;x=1/drops` 回 403，`//api/admin/drops`、`/api/./admin/drops` 回 404，章里没写 |
| 改成前缀判断以后 200 | 2.10 的 predict；五、第四问 | 读者工程 reader08-wrong，16 号的 token：`/api/admin/drops` 403，`/api;x=1/admin/drops` 200（管理端的发售列表），`/api/%61dmin/drops` 200 |
| 不清 ThreadLocal 时读到 14 号 | 4.3；五、第三问 | 读者工程 reader08-wrong，`--server.tomcat.threads.max=1`，先带 14 号的 token 查看自己，再不带 token 查一次，两次都是 14 号 |
| 只有第一层时：查看自己 15 号、不带 token 401（带 `instance`）、管理接口不带 token 200 | 2.9 | 读者工程 reader08-s28 |
| 改角色后旧 token 403、查看自己 ADMIN | 2.11；第三节第 10 步 | 12 号：`UPDATE fd_user SET role = 'ADMIN' WHERE phone = '13908080004'` 之后旧 token 请求 `/api/admin/drops` 回 403，`/api/users/me` 回 `"role":"ADMIN"`；等 60 秒冷却以后重新发码登录，新 token 的管理接口回 200，旧 token 还是 403 |
| 不是 dev 时发码 503，Redis 里没有留下 key | 4.4 | 读者工程 reader08 不带 profile 启动（这个小工程的连接配置直接写在 `application.yml` 里，所以不带 profile 也能起来），发码回 503 `SMS_NOT_CONFIGURED`，冷却 key 和验证码 key 的 `EXISTS` 都是 0 |
| 登出以后 401、`EXISTS` 0；不带 token 登出 401；不存在的路径 404 | 2.11；第三节第 11 步 | 18082 上 9 号的 token；`/api/nope` 不带 token 回 404，说明 `/error` 没有被第二层拦下 |

## 读者工程

在临时目录里照这一章搭了几个小工程，不进仓库：

- **reader08**：第 06、07 章读者该有的类，加上这一章正文让读者写的全部内容（`BizException` 只有正文加过的工厂方法，没有 `forbidden`；`UserService` 的构造方法不带 `RealNameHasher`）。编译通过，dev 下整条流程（公开接口、发码、登录、查看自己、管理接口 403、登出）都对。18082 签发的 17 号的 token 拿到刚启动的 reader08 上用，查得到是谁。
- **reader08-wrong**：在 reader08 上去掉 `TokenRefreshInterceptor` 里两处 `UserContext.clear()`，`isAdminRoute` 改成 `request.getRequestURI().startsWith(...)`。用来跑 4.3 和 2.10 的 predict。
- **reader08-s28**：在 reader08 上只注册第一层拦截器，对应 2.9 节结尾读者工程的状态。

`application.yml` 里的 `spring.jackson.default-property-inclusion: non_null` 之前没有哪一章让读者加，2.7 节补了这一行。
