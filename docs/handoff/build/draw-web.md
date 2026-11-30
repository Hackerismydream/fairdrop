# 模块 draw-web：抽签的 drand 接入、用户结果和前端页面

> **第四版：前端部分由 Claude 做；后端部分（DrandBeacon、/draw/me、「我的登记」加抽签字段、verify_draw.py --online）拆成 draw-api 给 Codex（计划 D4，11-30 定），由 Claude 另写说明，新说明发出之前不要照这份做后端。** 见 `docs/handoff/2026-11-30-plan-v4.md`。

- 依赖（必须已经合进 main）：draw-core
- 对应课程章节：第 14 章 可复算抽签（接口和页面部分）
- 需求编号：DRAW-5, DRAW-6
- 规模：M

## 任务说明

## 通用约束
- 仓库在 ~/code/fairdrop。从最新的 main 拉分支 feat/draw-web，做完 rebase 到 main，在本地合并，不推送。不改 course/ 下任何文件；README、docs 冲突时以 main 上的新内容为底；改了标题要 grep course/ 里的链接并在 CHANGELOG 列出。
- 整台机器只有一套 compose（项目名、端口固定，只有独立的 docker-compose 命令）；跑测试、起应用之前先拿 compose 锁（make 里的 lock 目标）。
- Maven：make test MVN_ARGS='-s ~/.cache/fairdrop-maven/settings.xml'，路径只在命令行里用。
- 代码、文档、提交信息里不能出现公司名、公司邮箱、内网源、本机绝对路径、密钥。合并前 grep 一遍。
- 测试和 e2e 不访问外网：e2e 启动后端时固定用 FixedBeacon；DrandBeacon 只用本地 HTTP 桩测试。
- 前端照 web/ 现有写法（React、Ant Design、TanStack Query、skins/ 里的文案），不放假数据和占位页面；Playwright 走查补新页面，重截受影响的截图。
- 文档中文、句子平实，不写金句，不写「不是 A，而是 B」这类对照句；没测过的数不写。
- 开工先跑 make test、make web-test 记基线；交付前 make test、make web-test、npm run e2e 全过。更新 README「功能」（「可复算抽签」挪到「已实现」）、requirements.md 状态、architecture.md、design.md、api.md、testing.md、frontend.md、CHANGELOG.md。

## 先读
- draw-core 模块合并后的 docs/design.md 抽签一节、docs/api.md 抽签接口；docs/frontend.md；代码 draw 包（BeaconSource、FixedBeacon、DrawRunner、DropConfigSnapshot）、tools/draw-verify/；web/src/pages/user/DropDetailPage.tsx、MinePage.tsx；管理端发售详情页。

## 范围
DrandBeacon；用户查自己的结果；「我的登记」加抽签字段；verify_draw.py --online；用户端公示区、公示页、我的结果；管理端开抽控制台。

## 关键设计决定
- DrandBeacon：quicknet 链，GET <base>/<chainHash>/public/<round>，base 可配多个、依次试；只存 randomness 和 signature，服务端不验 BLS 签名（复算脚本 --online 可以去 drand 核对）；链参数写进配置。dev 默认 drand，test、bench、e2e 默认 fixed。dev 环境断网时抽签停在「等待随机数」，文档写明。
- 用户结果：GET /api/drops/{id}/draw/me（登录）：entry_ref、桶、名次、是否中签、候补第几位（名次 − 名额）；没参加回 NOT_ENTERED；PUBLISHED 之前只返回 entry_ref 和当前状态。
- 「我的登记」列表每项加 entryRef（冻结后有）、drawResult（可空：WON、WAITLIST(n)、LOST）；仍是 walkfix 定的 3 条 SQL 再加按 (drop_id, user_id) IN 查 fd_draw_result 的 1 条，不逐行查，acceptance 里改成 4 条。
- verify_draw.py --online：按 draw.json 里的链 hash 和轮次去 drand 取 randomness 比对（这是脚本唯一访问外网的地方，测试里不用）。

## 前端
- 用户端：发售详情加「抽签公示」区（轮次和它的产生时间、承诺状态、是否迟到、随机数、四个文件下载、复算命令）；/drops/:id/draw 公示页（承诺时间线、公示日志里这一条）；「我的结果」（中签、候补第 N 位、未中签）；「我的登记」显示 entry_ref 和结果。
- 管理端：/admin/drops/:id/draw 控制台：开抽前检查结论、名单冻结倒计时（文案写「按时冻结的截止时间，到时还没准备好会顺延轮次」。自动冻结会提前一个余量开始，余量不在 draw.json 里，见 build/draw-api.md 7.1）、剔除名单增删、「立即冻结」按钮、状态时间线、等待随机数的提示。
- 承诺以后取消的发售（build/draw-api.md 第 23 节）：
  - 公示区和公示页对 status=CANCELLED 显示「已取消」、原因、「取消记录上的时间比第 N 轮随机数产生时间早 X 秒」，承诺和两份名单照常，没有结果，不再轮询；
  - 「我的登记」里已取消、带 entryRef 的，链到公示页看原因；
  - 管理端发售列表的取消框加原因输入：已发布的必填，提示「原因会永久公开，不要填个人信息」，最多 200 字；DRAW_CANCEL_CLOSED、CANCEL_REASON_REQUIRED 显示接口给的文案。

## 不做
- 服务端验 BLS 签名；换随机数源；申诉。

## 测试
- DrandBeacon 用本地 HTTP 桩：正常、第一个 base 失败换第二个、全部失败时停在 COMMITTED、恢复后继续。/draw/me 各种状态。「我的登记」SQL 条数断言。前端组件测试：公示区、我的结果三种状态。Playwright 走查：一场发售从登记到公示（FixedBeacon，短周期）。

## 验收标准

- DrandBeacon 用本地桩测试通过：换 base、全部失败停在 COMMITTED、恢复继续
- /api/drops/{id}/draw/me 返回 entry_ref、名次、中签、候补位次；PUBLISHED 前不泄露结果
- 「我的登记」带 entryRef、drawResult，SQL 条数是 4 条
- verify_draw.py --online 可用（文档里有用法），测试不访问外网
- 用户端公示区、公示页、我的结果和管理端控制台可用，Playwright 走查通过并重截截图
- README「可复算抽签」挪到「已实现」

## 要交付的压测或演练脚本（构建阶段只跑冒烟，不出正式数字）

不新写压测脚本（抽签压测在 draw-core 的 bench/draw-bench.sh）。

## 对已有表和接口的改动

表结构不变。新接口 GET /api/drops/{id}/draw/me；「我的登记」列表加 entryRef、drawResult（加法）。dev 默认随机数源变为 drand。

## 这个模块要支撑的简历条目

最后统一压测时要靠这里的脚本测出下面的指标。脚本和数据口径要能直接测出它们。

### draw-replay

- 草稿：可复算抽签：针对抽签结果由平台说了算、用户没法自证公平，发布时按抽签时间定死要用的 drand 公开随机数轮次并写进配置哈希，截止后在这一轮产生之前冻结名单、公布名单哈希，再用该轮随机数以 HMAC-SHA256 给每条登记打分、按款式取前 K 名，其余排成候补；公示文件加一个只依赖 Python 标准库的脚本，任何人都能复算出同一份名单。{10} 万条登记从取到随机数到公布用时 {x} 秒。
- 指标：抽签用时 = fd_draw.seeded_at 到 published_at（FixedBeacon，不含等随机数的时间），另记冻结、打分排序、写结果三段各自的用时；3 个种子取最小到最大。逐条一致、篡改检出、承诺先于实际轮次、命中发布时定的轮次这四项是每次都必须成立的前提（draw-bench 里不成立就不写用时），只进话术和测试，不当简历数字。
- 怎么测：w1 的 draw 块：bench/draw-bench.sh 用 bench 接口往 fairdrop_bench 批量插 10 万条登记（两个款式），发售按「截止后静置期 + 承诺提前量」之后的 draw_at 建好，不改已发布发售的时间；应用分别用种子 s1、s2、s3 启动各跑一次（FixedBeacon，bench 下承诺提前量 5 秒、轮次周期 3 秒）；每次导出四个公示文件跑 tools/draw-verify/verify_draw.py（含 --log 校验公示日志），跑预设篡改用例，10 个并发开抽请求只产生一场抽签。结果在 bench/results/w1/draw/seed-<n>/。
- 脚本：bench/draw-bench.sh、tools/draw-verify/verify_draw.py（draw-core 模块）
- 面试官会追问：
  - 平台能不能挑一个对自己有利的随机数？——答：轮次在发布时由 draw_at 和链参数算出来，写进配置哈希，用户登记前就能看到；冻结承诺必须在这一轮产生前完成
  - committed_at 是你自己写的，怎么证明承诺在随机数之前？——答：证明不了全部。轮次在发布时就定了，这一点谁都能核；承诺另写进只追加、带前一条哈希的公示日志，外部有人定期存档就能发现事后改写。没人存档时平台理论上能重写日志，照实说
  - 承诺迟到了怎么办？——答：按公开规则顺延到承诺之后满提前量的第一个轮次，draw.json 里标「承诺迟到」并公示原轮次
  - 分数为什么用 entry_ref，不用登记号？公开名单会不会泄露用户？——答：entry_ref 是加了 pepper 的 HMAC 前 16 位，公示文件里没有 user_id；用户在自己的页面看到自己的 entry_ref
  - 这套机制能证明什么、不能证明什么？名单里都是真人吗？——答：能证明给定名单和随机数下结果没被改；证明不了名单里没有小号，那靠实名和剔除名单
  - 剔除名单为什么要在冻结前定稿并进哈希？——答：否则拿到随机数后可以挑着剔人
  - drand 取不到怎么办？为什么不在服务端验 BLS 签名？——答：一直重试，不换源不换轮次；复算脚本 --online 可以去 drand 核对这一轮
  - 国内有没有类似做法？——答：面试前先核实一个公开摇号的例子再讲，不确定就不举
