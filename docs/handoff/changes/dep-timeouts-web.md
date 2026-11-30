# dep-timeouts 前端改了什么（给写课程的 section 看）

dep-timeouts 第 6 节的前端部分，分支 `feat/dep-timeouts-web`。后端（503 `SERVICE_BUSY` 加 `Retry-After`）在 `feat/dep-timeouts` 另开 PR，这边只照说明第 2 节的约定写前端，用 Vitest 和 Chromium 拦截响应验证故障时序。文件名多了 `-web`，免得和后端 PR 的 `changes/dep-timeouts.md` 撞名。

## 表

不改表。

## 接口

不改接口，前端只是按 dep-timeouts 第 2 节的约定认 503：

- 「503 带 `Retry-After`」是「过一会儿可以再试」，不看 `code`。依赖暂时不可用的 `SERVICE_BUSY`、异步请求超时的 `ASYNC_TIMEOUT` 一样处理。
- 不带 `Retry-After` 的 503（比如短信通道没配的 `SMS_NOT_CONFIGURED`）当一般错误，不重试。
- 等待最多 10 秒，`Retry-After` 再长也按 10 秒算。

判断只写在一处：`web/src/api/client.ts` 的 `retryLaterSeconds`。

## 行为

- **查询的自动重试**（`web/src/queryClient.ts`）：以前对所有非 4xx 的查询重试两次，500 也重试，间隔不看 `Retry-After`。现在：
  - 只重试「503 带 `Retry-After`」和网络错误（没收到响应），最多两次；
  - 503 的间隔按 `Retry-After`，网络错误照 TanStack Query 默认的指数退避；
  - 500、不带 `Retry-After` 的 503、4xx 都不重试；
  - 写操作照旧不自动重试。
- **登记提交**（`RegisterPanel`）：
  - 回 503 带 `Retry-After`：按钮倒计时，写「人太多，正在重试（N 秒）」，到点用第一次提交的款式自动再交一次；
  - 从首次点击起锁住款式和按钮，按截止时刻显示剩余秒数。切换发售或整页离开时，取消倒计时、联网等待和客户端的在途请求。从浏览器后退缓存返回时可重新选款并手动登记；
  - 每次点击只自动一次，自动重试还是 503 就显示「服务繁忙，稍后再试」，让用户自己点；
  - 自动重试拿到 202：照常轮询「我的登记」，过了重发冷却（3 秒）还是处理中就马上给重交提示，平时要等 20 秒；
  - 自动重试拿到 409 `REGISTRATION_CLOSED`：写「刚才那次没有确认成功，登记已截止」，不用平时的「已截止，不能补交」；
  - 202 后重置本场登记查询，重新读取 `/api/drops/{dropId}/registrations/me`。轮询遇到带头 503 时显示查询中，已有本轮的处理中结果时继续展示。`NOT_REGISTERED` 带 `verifying: true` 时仍在核对，继续轮询并按原定时间提示重交。查到已登记或核对结束后仍未登记时结束轮询。
- **取当前用户**（`/api/users/me`）出错：
  - `useSession` 多了 `meError`、`retryMe`，首次读取和缓存刷新失败都显示错误，保留昵称等上次读到的资料；
  - `RequireAdmin` 显示「服务繁忙，稍后再试」和「重试」，不显示「需要管理员权限」；
  - `UserLayout` 在页头下面显示同样的提示和「重试」，账号菜单不显示「去实名」；
  - `RealNamePage` 显示提示和「重试」，不显示绑定表单；
  - `MinePage` 根据 `me` 和 `meError` 决定是否显示实名标签和操作，重试按钮由 `UserLayout` 提供。
- **登录**：回 503 带 `Retry-After` 不自动重试，登录按钮上面提示「服务繁忙，请稍后再点登录；提示验证码失效的话，再重新获取验证码」，按钮照样能点。
- **登录态**：只有 401 才清 token，这条以前就是这样，这次加了测试。登出回 503 照样清本地的 token，以前就是这样，也加了测试。
- **其余页面**：主列表和详情查询沿用 `ErrorState`。发布、取消遇到带头 503 保留服务端 detail 并刷新数据，标题提示结果待确认。逐场登记或发售列表查询失败时，处理中总数显示「—」，开抽前检查的发售选择器提供单独的错误提示和重试。

## 课程里摘过、这次变了的代码和说法

- 课程正文没有摘过前端代码（`course/` 里查过 `queryClient`、`useSession`、`RequireAdmin`、`RegisterPanel`、`ErrorState`，都没有）。
- **第 12 章第 263 行附近**：「用户看到处理中、请稍后查看的提示以后，前端会调 `GET /api/drops/{dropId}/registrations/me` 去查」仍然成立。写到依赖超时那一节时可以补一句：登记回 503 带 `Retry-After` 时，前端倒计时以后自动再交一次，重试安全的理由见 dep-timeouts 第 4.3 节。
- **第 08 章**讲 401 的几处（第 1245–1247 行的拦截器顺序、第 1280–1281 行的输出）说的是后端，前端「只有 401 才清登录态」的说法没变。后端 PR 合了以后，「Redis 超时时要登录的接口回 503、不回 401」要按后端的 changes 文件改。

## 用到的模式

| 模式 | 用在哪 | 为什么 | 不用会怎样 |
|---|---|---|---|
| 判断集中在一处 | `api/client.ts` 的 `retryLaterSeconds`，查询的重试（`queryClient.ts`）、登记的结果（`lib/registration.ts`）、登记面板的倒计时、登录页的提示都调它 | 「过一会儿可以再试」只按 503 带 `Retry-After` 认，和后端约定的一样只定一处 | 各处自己判断状态码和 `code`，后端多一种带 `Retry-After` 的 503（比如 fcfs 的 `SALE_NOT_READY`）就要改好几处，漏一处就不一致 |
| 降级显示 | `useSession.meError`，`RequireAdmin`、`UserLayout`、`RealNamePage` 按它展示错误，`MinePage` 检查缓存与错误，重试入口由 `UserLayout` 提供 | 取不到用户信息时，页面照样能用，只是说明暂时不知道账号信息，给一个重试 | Redis 慢一下，管理员看到「需要管理员权限」，实名过的人看到「去实名」和绑定表单 |

登记的自动重试没有走 TanStack Query 的 mutation 重试：要倒计时显示秒数、锁住款式、离开页面取消、每次点击只自动一次，这些写在 `RegisterPanel` 里更直接。

## 测试

- 前端 `npm test` 共 99 项，最初基线 60 项，首轮审查前 87 项，复核前 97 项。覆盖以下行为。
  - `queryClient.test.ts`：只重试 503 带 `Retry-After` 和网络错误、最多两次、间隔按 `Retry-After` 最多 10 秒；接到 QueryClient 上，503 带 `Retry-After` 等过再查，不带的和 500 只查一次；
  - `client.test.ts`：503 不清 token、不跳登录页；`retryLaterSeconds` 只认 503 带 `Retry-After`；
  - `registration.test.ts`：BUSY、自动重试后的已截止、自动重试后的 202；
  - `RegisterPanel.test.tsx` 覆盖首次请求、倒计时和重试三段的 SKU，时间跳过截止时刻，离场中止请求，以及 202 后旧 GET 晚到、首轮查询连续繁忙及名单暂时未登记且正在核对时的提示和恢复。核对后分别验证已登记、普通未登记两个结果。
  - `App.test.tsx`：主题查询回 500 或无头 503 时只请求一次，已有过期缓存的实名页和管理页在刷新失败后给出重试。
  - `guards.test.tsx`：`/me` 503 时不显示「需要管理员权限」、不清 token、重试成功进得去；普通用户照旧 403；`/me` 401 清 token 去登录页；
  - `UserLayout.test.tsx`：`/me` 503 时显示提示和重试、菜单里没有「去实名」；登出 503 照样清 token；
  - `RealNamePage.test.tsx`：`/me` 503 时不显示绑定表单；
  - `LoginPage.test.tsx`：登录 503 不自动重发，按钮能点；
  - `MinePage.test.tsx`：`/me` 503 时不显示「去实名」；列表 503 自动重试两次以后显示服务端原话和重试。
- `npm run lint`、`npm run typecheck`、`npm run build` 均通过。此分支的 `make test` 通过 286 项。
- `npm run e2e -- registration-retry.spec.ts` 覆盖切换发售、离场后联网和整页后退。整页用例断言 `pageshow.persisted` 为真，恢复后只有用户重新点击才发出第二个 POST。
- 浏览器复核使用生产构建和 Chromium 拦截 API，覆盖换发售、离线恢复、旧查询晚到、轮询连续 503、款式、休眠、主题和缓存刷新。

## 已知的坑

- 重发冷却的 3 秒是前端写死的，等于后端 `fairdrop.registration.confirm-timeout` 的默认值。后端改了这个配置，前端要跟着改 `RegisterPanel` 的 `RESUBMIT_HINT_AFTER_BUSY_RETRY_MS`。
- 后端 PR 合进来以前，后端遇到 Redis 超时还是回 500。这时前端照一般错误显示；查询碰到 500 不再自动重试，这和以前不同。

## 提交

- 23cc82b dep-timeouts 前端：503 加 Retry-After 时重试、倒计时和服务繁忙提示
- 986dd6d dep-timeouts 前端：写 changes/dep-timeouts-web.md
- 070ae1c 去掉 `useSession` 里永远是 false 的 `meRetrying`，`ErrorState` 恢复原样。
- 5890825 让登记重试随发售面板取消，并从 202 重新查询名单。
- 9bb7a5c 在主题和账号刷新时遵循查询策略，显示未确认的结果。
