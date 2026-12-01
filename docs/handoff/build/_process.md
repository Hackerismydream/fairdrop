# 第四版开发流程

从 2026-11-30 起，所有模块按这份文件的流程做。计划和模块表见 `docs/handoff/2026-11-30-plan-v4.md`，依赖和迁移号见 `docs/handoff/build/_deps.json`，分层、模块边界和设计模式的约定见 `docs/handoff/build/_architecture.md`。

## 一、谁做什么

| 角色 | 做什么 | 不做什么 |
|---|---|---|
| 主人 | 拍板设计问题；决定什么时候统一压测 | — |
| Claude（架构师） | 写模块说明和接口约定（`docs/handoff/build/<模块 id>.md`）；审 Codex 的 PR；做前端 | 不合 PR |
| Codex worker | 照说明实现后端和脚本；开 PR；贴本地测试输出；按审查意见改 | 不合 PR，不改说明文件 |
| fairdrop bot（协调） | 派单；把审查意见转给 Codex；合 PR | — |

## 二、一个模块怎么走

1. **Claude 写说明。** 说明用单独的 PR 提交，合进 main 之后才派单，Codex 读的是 main 上的说明。说明里要有：要解决的问题、表结构和迁移（用预留的迁移号）、接口约定（路径、请求、响应、错误码）、状态机、失败路径和降级、测试和演练要求、要撑的简历条目和怎么测，以及 `_architecture.md` 第八节要求的两节：包结构和对外接口、用到的模式。
2. **Codex 实现。** 从 main 拉 `feat/<模块 id>`，实现、测试、写 `docs/handoff/changes/<模块 id>.md`，推分支，开 PR 到 main。PR 描述照下文第四节写。
3. **Claude 审。** 对着说明逐条审 diff，照下文第五节。审查意见写成 PR 评论，分「必须改」和「建议」两类，最后给结论：「可以合」或「要改」。
4. **Codex 改。** 逐条回复审查意见：改了（指到提交）；或者没改，写原因。改完重新跑测试，在 PR 里再贴一次输出摘要。回到第 3 步，直到结论是「可以合」。
5. **bot 合。** 合并方式由 bot 定。合并以后，Claude 在计划的「进度」里加一行：日期、合进来的模块、main 的提交。

说明里没写清、和代码现状对不上、Codex 觉得设计有问题的地方，Codex 不自己拍板：写进 PR 描述「说明里的缺口」一节，能按最保守的理解先做的先做并标明。Claude 在审查里回答；要改说明的，Claude 另开一个只改 `docs/handoff/` 的 PR。

## 三、Codex worker 的共同规矩

下面是派单时用的原文，照抄。和旧文件的冲突怎么处理，见第六节。

> ## 共同规矩（必须照做）
>
> - 仓库是 ~/code/fairdrop（GitHub 私有仓库 Hackerismydream/fairdrop）。你在一个新工作区里，分支从 main 拉。
> - 先读：仓库里的 AGENTS.md 或 CLAUDE.md（有的话）、docs/handoff/2026-11-30-plan-v4.md、docs/handoff/build/_common.md、docs/handoff/changes/walkfix.md，再读你这个模块的说明。
> - Maven 一律加 `-s ~/.cache/fairdrop-maven/settings.xml`。默认的 ~/.m2/settings.xml 走的源连不上。
> - Docker 是 Colima，只有独立的 `docker-compose` 命令。整台机器只有一套 fairdrop compose，别的会话和 worker 也在用：
>   - 跑测试、起应用、跑压测、重启 Redis 之前先拿锁：交互用 `make lock-shell`，脚本用 `bench/with-compose-lock.sh <命令>`。不要自己 mkdir 锁目录。
>   - 不要在你的工作区里起或重建 compose（compose 在主工作区执行，见 _common.md）。绝不 `down -v`。
>   - 不碰 fairdrop compose 以外的容器：fairdrop-ch04、v3-eval-mysql、htx-db-1、sla-local-attu、sla-rag-eval-mysql。
> - 这是个人项目：
>   - 提交身份用仓库本地配置（Hackerismydream），不要改；
>   - 代码、提交信息、PR 描述里不能出现公司名、公司邮箱、内网源、本机绝对路径（/Users/…、/private/tmp/…）和任何密钥；
>   - 推送前用 `git log -p origin/main..HEAD` 扫一遍这些；
>   - 不强推。
> - 不动 course/ 目录（课程归另一个会话），不动 ~/code/huangtongxue 和 ~/code/dianping。
> - 交付：
>   - 推分支，开 PR 到 main，不要自己合。
>   - GitHub Actions 因为账号计费跑不起来，PR 上的 CI 失败不用管。在 PR 描述里贴本地 `make test`（以及本模块要求的其他检查）的输出摘要。
>   - 照 _common.md 写 docs/handoff/changes/<模块 id>.md，给写课程的人看：改了哪些表、接口、行为，课程里哪些说法要跟着改。
>   - 说明里没写清的、和代码现状对不上的、你觉得设计有问题的：不要自己拍板。写进 PR 描述里单独一节「说明里的缺口」，最后的报告里也列出来。能按最保守的理解先做的就先做，并标明。
>   - 压测和演练只交脚本和一次冒烟运行的结果，标明「冒烟，不上简历」。机器上同时有别的任务，正式数字以后在机器空闲时统一测。
>   - 你开的 PR 归你管，直到可以合：审查意见会转给你，改完再报告。

在这份原文之外，Codex 还要读（11-30 起 bot 派单时会在原文里加上「先读 plan-v4 和 _process.md」）：

- `docs/handoff/2026-11-30-plan-v4.md`：模块表、迁移号、待定；
- 这份文件的第四、六节；
- `docs/handoff/build/_architecture.md`：分层、模块之间怎么调用、事务边界、设计模式。

## 四、Codex 的 PR 要写什么

PR 标题：`<模块 id>：<一句话说做了什么>`。描述照下面的格式，每节都要有，没有内容的写「无」。

```markdown
## 做了什么
对着说明的「验收标准」逐条列：
- 验收标准原文 → 实现在哪（文件、类或方法）→ 哪个测试覆盖它
说明没要求、但这个 PR 改了的公开接口、表结构、配置默认值，单独列出来。

## 分层和模式
包结构和说明的「包结构和对外接口」一节对得上吗；用了别的模块的哪些接口；说明「用到的模式」里每一条落在哪个类；架构测试的结果。

## 迁移
迁移文件名（必须是预留号），改了哪些表；`bench/check-migrations.sh` 的结果。

## 本地测试
- 开工时的基线：`make test`（以及 `make web-test`）的测试数；
- 现在：`make test` 的测试数、失败数、跳过数、用时，加上说明要求的其他检查（`make web-test`、`npm run e2e`、`make test-slow`、`bench/check-migrations.sh`）；
- 贴输出的最后几十行，不贴全量。

## 冒烟（冒烟，不上简历）
每个压测或演练脚本：命令、结果目录（`bench/results/local-*`，不进 git）、关键输出。

## 说明里的缺口
每条写四件事：说明怎么写的；代码现状或问题；我先怎么做的（最保守的理解）；需要谁定。

## 安全扫描
`git log -p origin/main..HEAD` 扫过：公司名、公司邮箱、内网源、本机绝对路径、密钥。结果：无。

## 给课程的改动
`docs/handoff/changes/<模块 id>.md` 已写；课程里哪几章的说法要跟着改，列章号。
```

要跟上 main 时，用 `git merge origin/main`，不要 rebase：rebase 以后要强推，规矩里不许强推。

## 五、Claude 审查看什么

Claude 对着说明审 diff，按下面的顺序看，每一项的问题都写进审查意见。

1. **对着说明逐条看。**
   - 每条验收标准都有实现、有测试；
   - 接口的路径、请求、响应、错误码和说明一致，前端是照说明先做的；
   - 状态机里每个状态变化都是条件更新，没有说明之外的状态和变化；
   - 说明没要求的改动（公开接口、表结构、配置默认值、别的模块的代码）要有理由，否则退回。
2. **分层和模块边界**（照 `_architecture.md`）。
   - 类放在说明写的那一层，依赖方向对，架构测试过了；
   - 用别的模块只经它的 application 接口、领域事件或扩展点，没有用对方的 Mapper、没有直接查对方的表；
   - `@Transactional` 只在 application，事务里没有模型调用、外部 HTTP、等 broker 确认；
   - 状态迁移的规则在 domain，条件更新在 infrastructure；
   - 说明「用到的模式」每一条都落了地，没有说明之外为用而用的模式；
   - 只在边界上转换，没有多出 DO、VO 之类的中间层。
3. **失败路径。**
   - 每个外部调用（MySQL、Redis、RabbitMQ、模型）失败、超时、重复投递、返回到一半时，结果是什么；
   - 进程在两步之间被杀，重启后能不能接着走，会不会留下半截数据；
   - 降级是不是说明里写的那种，降级后有没有记录；
   - 并发：两个请求、两个实例同时做同一件事，只有一个成功的保证在哪（唯一索引、条件更新、锁）。
4. **对账。**
   - 有对账或审计脚本的模块：检查口径和说明、简历的口径一致；
   - 冒烟里不变量真的是 0，不是因为没造出那种情况才是 0（看有效性门槛）。
5. **测试是否真测到。**
   - 断言的是结果和状态，不只是「没抛异常」「返回 200」；
   - 并发测试真的并发（屏障或 CountDownLatch 让请求同时出发），不是串行跑了几次；
   - 桩只替换外部依赖，没有把要测的那段逻辑也桩掉；
   - 故障注入测试确认故障确实发生了（Toxiproxy 的状态、桩被调用的次数）；
   - 不用 sleep 碰运气，时间相关的逻辑用可控的 Clock；
   - 测试数和 PR 里贴的输出、开工基线对得上；
   - 新表和新 Redis key 前缀登记进了 `test-drop-tables.sql` 和 `TestStateReset`。
6. **迁移。** 用的是预留号；能重复执行；`schema.sql` 是最终形态；`bench/check-migrations.sh` 通过。
7. **公司信息、绝对路径和密钥。** diff 和提交信息里没有公司名、公司邮箱、内网源、`/Users/`、`/private/tmp/`、key；DeepSeek key 只从环境变量读，不进日志、结果文件和调用记录。
8. **文档。** `docs/handoff/changes/<模块 id>.md` 写了，里面有「用到的模式」一节；`docs/` 下的状态标注跟着改了；没测过的数没写；冒烟结果标了「冒烟，不上简历」。

## 六、和旧文件冲突时以谁为准

以这份文件为准。具体是：

- **`_common.md`「在哪里工作」「合并」两节作废。** 不再在 `~/.cache/fairdrop-wt/` 建工作区，用派单给的工作区；不再本地 `merge --ff-only`，也不在 `~/code/fairdrop` 里推 main。feat 分支要推，要开 PR。
- **`_common.md`「不要做」里「不用 gh 往任何地方发东西」改成：** 可以用 gh 推自己的分支、开自己的 PR、在自己的 PR 上回复；仍然不往别的地方发（issue、别人的 PR、外部服务、聊天工具）。
- **`_common.md` 开头「docs/handoff/ 下的文件模块不要改」改成：** Codex 只新增、修改 `docs/handoff/changes/<自己的模块 id>.md`；说明文件和计划都不改，有问题写进 PR 的「说明里的缺口」。
- **共同规矩说「照 _common.md 写 changes/<模块 id>.md」，格式实际照 `docs/handoff/changes/walkfix.md`：** 表、接口、行为、课程里摘过且这次变了的代码和说法、公共基础（有的话）、用到的模式、测试数、提交。合并前写，提交在 PR 里；提交那一节写分支上的提交，合并后不用回头改。
- **模块说明里的「通用约束」写着「在本地合并，不推送」「做完 rebase 到 main」的**（`bench-scaffold.md`、`draw-core.md` 和旧说明都有）：照第二节推分支、开 PR，跟上 main 用 merge。
- **`_common.md` 里仍然有效的：** Docker 和 compose、Maven 和 npm、这是个人项目、密钥、写作和前端、仓库地址。

## 七、迁移号

迁移文件名按计划第四节预留，规则也在那里。PR 里用的迁移文件名和预留的不一样，审查直接退回。
