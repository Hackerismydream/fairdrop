# dep-timeouts 前端改了什么（给写课程的 section 看）

dep-timeouts 第 6 节的前端部分，分支 `feat/dep-timeouts-web`。后端（503 `SERVICE_BUSY` 加 `Retry-After`）在 `feat/dep-timeouts` 另开 PR，这边只照说明第 2 节的约定写前端，用 Vitest 的假响应测，没有连真后端。文件名多了 `-web`，免得和后端 PR 的 `changes/dep-timeouts.md` 撞名。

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
  - 倒计时和自动重试的请求期间，款式选择和按钮都锁住；离开页面就取消；
  - 每次点击只自动一次，自动重试还是 503 就显示「服务繁忙，稍后再试」，让用户自己点；
  - 自动重试拿到 202：照常轮询「我的登记」，过了重发冷却（3 秒）还是处理中就马上给重交提示，平时要等 20 秒；
  - 自动重试拿到 409 `REGISTRATION_CLOSED`：写「刚才那次没有确认成功，登记已截止」，不用平时的「已截止，不能补交」；
  - 202 之后轮询 `/registrations/me` 遇到 503：接着轮询，下面的「我的登记」继续显示上一次查到的处理中，不显示「没查到」。
- **取当前用户**（`/api/users/me`）出错：
  - `useSession` 多了 `meError`、`retryMe`，只在手上没有用户信息时才算出错；点重试以后重新算加载中（`meLoading`），出错的提示先收起来；
  - `RequireAdmin` 显示「服务繁忙，稍后再试」和「重试」，不显示「需要管理员权限」；
  - `UserLayout` 在页头下面显示同样的提示和「重试」，账号菜单不显示「去实名」；
  - `RealNamePage` 显示提示和「重试」，不显示绑定表单；
  - 「我的」页的账号卡片在没取到用户信息时不显示「去实名」。说明第 6 节没点名这一处，按同一条规矩改的。
- **登录**：回 503 带 `Retry-After` 不自动重试，登录按钮上面提示「服务繁忙，请稍后再点登录；提示验证码失效的话，再重新获取验证码」，按钮照样能点。
- **登录态**：只有 401 才清 token，这条以前就是这样，这次加了测试。登出回 503 照样清本地的 token，以前就是这样，也加了测试。
- **其余页面**：查询页本来就用 `ErrorState`（服务端的原话加「重试」），没改。别的写操作照旧显示服务端的原话。

## 课程里摘过、这次变了的代码和说法

- 课程正文没有摘过前端代码（`course/` 里查过 `queryClient`、`useSession`、`RequireAdmin`、`RegisterPanel`、`ErrorState`，都没有）。
- **第 12 章第 263 行附近**：「用户看到处理中、请稍后查看的提示以后，前端会调 `GET /api/drops/{dropId}/registrations/me` 去查」仍然成立。写到依赖超时那一节时可以补一句：登记回 503 带 `Retry-After` 时，前端倒计时以后自动再交一次，重试安全的理由见 dep-timeouts 第 4.3 节。
- **第 08 章**讲 401 的几处（第 1245–1247 行的拦截器顺序、第 1280–1281 行的输出）说的是后端，前端「只有 401 才清登录态」的说法没变。后端 PR 合了以后，「Redis 超时时要登录的接口回 503、不回 401」要按后端的 changes 文件改。

## 用到的模式

| 模式 | 用在哪 | 为什么 | 不用会怎样 |
|---|---|---|---|
| 判断集中在一处 | `api/client.ts` 的 `retryLaterSeconds`，查询的重试（`queryClient.ts`）、登记的结果（`lib/registration.ts`）、登记面板的倒计时、登录页的提示都调它 | 「过一会儿可以再试」只按 503 带 `Retry-After` 认，和后端约定的一样只定一处 | 各处自己判断状态码和 `code`，后端多一种带 `Retry-After` 的 503（比如 fcfs 的 `SALE_NOT_READY`）就要改好几处，漏一处就不一致 |
| 降级显示 | `useSession.meError`，`RequireAdmin`、`UserLayout`、`RealNamePage`、`MinePage` 先看它 | 取不到用户信息时，页面照样能用，只是说明暂时不知道账号信息，给一个重试 | Redis 慢一下，管理员看到「需要管理员权限」，实名过的人看到「去实名」和绑定表单 |

登记的自动重试没有走 TanStack Query 的 mutation 重试：要倒计时显示秒数、锁住款式、离开页面取消、每次点击只自动一次，这些写在 `RegisterPanel` 里更直接。

## 测试

- 前端 `npm test`：87 个，开工时 60 个。新加的：
  - `queryClient.test.ts`：只重试 503 带 `Retry-After` 和网络错误、最多两次、间隔按 `Retry-After` 最多 10 秒；接到 QueryClient 上，503 带 `Retry-After` 等过再查，不带的和 500 只查一次；
  - `client.test.ts`：503 不清 token、不跳登录页；`retryLaterSeconds` 只认 503 带 `Retry-After`；
  - `registration.test.ts`：BUSY、自动重试后的已截止、自动重试后的 202；
  - `RegisterPanel.test.tsx`：倒计时以后用第一次的款式自动重试一次；每次点击只自动一次；不带 `Retry-After` 的 503 不重试；倒计时最多 10 秒；离开页面取消；自动重试拿到 202 以后 3 秒给重交提示；自动重试拿到 409 已截止换说法；202 之后轮询遇到 503 接着轮询；
  - `guards.test.tsx`：`/me` 503 时不显示「需要管理员权限」、不清 token、重试成功进得去；普通用户照旧 403；`/me` 401 清 token 去登录页；
  - `UserLayout.test.tsx`：`/me` 503 时显示提示和重试、菜单里没有「去实名」；登出 503 照样清 token；
  - `RealNamePage.test.tsx`：`/me` 503 时不显示绑定表单；
  - `LoginPage.test.tsx`：登录 503 不自动重发，按钮能点；
  - `MinePage.test.tsx`：`/me` 503 时不显示「去实名」；列表 503 自动重试两次以后显示服务端原话和重试。
- `npm run lint`、`npm run typecheck`、`npm run build` 都过。
- `npm run e2e` 没跑：走查要起 dev 后端，走的是正常路径，碰不到 503；要在浏览器里看到 503，得等后端合了用 Toxiproxy 让 Redis 变慢，或者在走查里拦截请求。这次的改动在正常路径上不改页面，`docs/screenshots/` 没有要重截的。

## 已知的坑

- `RegisterPanel.test.tsx` 第一条测试（「请求期间按钮禁用、只发一次」）以前就不稳，这次本地跑了 11 遍全量，碰到 1 次，是在 `make web-test` 里：
  - 失败的不是 `ant-btn-loading` 那一行，是后面的「只发了一个 POST」，实际发了两个；
  - 原因看着是同一个：假响应只延迟 150 毫秒，机器忙的时候，第二次点击之前第一个请求已经回来了，按钮又能点了；
  - 这条测试没改，按钮防重复点击的写法（请求进行中不再提交）也没改，没有顺手修。
- 重发冷却的 3 秒是前端写死的，等于后端 `fairdrop.registration.confirm-timeout` 的默认值。后端改了这个配置，前端要跟着改 `RegisterPanel` 的 `RESUBMIT_HINT_AFTER_BUSY_RETRY_MS`。
- 后端 PR 合进来以前，后端遇到 Redis 超时还是回 500。这时前端照一般错误显示；查询碰到 500 不再自动重试，这和以前不同。

## 提交

- 23cc82b dep-timeouts 前端：503 加 Retry-After 时重试、倒计时和服务繁忙提示
- 986dd6d dep-timeouts 前端：写 changes/dep-timeouts-web.md
- 之后一个提交：去掉 `useSession` 里永远是 false 的 `meRetrying`（没有缓存时重新取，查询会回到加载中），`ErrorState` 恢复原样
