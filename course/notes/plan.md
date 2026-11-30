# 课程计划

这份文件是写课程用的过程材料，读者不看。它管三件事：

- 目录：一共几章、每章的文件名和格式、现在的状态；
- 每章的学习目标、前置知识、对应的代码、计划的图；
- 目录为什么这样排，和最初的方向比改了哪些地方。

怎么写见同目录的 [style.md](style.md)，代码基线见 [pins.md](pins.md)。给读者看的目录是 [../README.md](../README.md)，它从下面的总表派生，两边要一起改。

## 目录总表

格式一列：入门 = 入门章，进阶 = 进阶章，导读和面试章见 style.md 第 3 节。代码一列说的是 main 上有没有这一章要讲的代码：已有、部分、没有，按 [pins.md](pins.md) 里记的提交看。状态有五种：已写、待写、待重写；备选是代码做了才写，没做这一章就不写；待定是要不要写、排在哪由作者定。

| 章 | 文件 | 标题 | 部分 | 格式 | 代码 | 状态 |
|---|---|---|---|---|---|---|
| 01 | `chapters/01-how-to-learn.md` | 这门课怎么学 | 一 | 导读 | 不涉及 | 已写 |
| 02 | `chapters/02-setup.md` | 环境准备 | 一 | 入门 | 已有 | 已写 |
| 03 | `chapters/03-requirements.md` | 需求分析 | 一 | 入门 | 不涉及 | 已写 |
| 04 | `chapters/04-schema.md` | 库表设计 | 一 | 入门 | 已有 | 已写 |
| 05 | `chapters/05-architecture.md` | 架构设计 | 一 | 入门 | 已有 | 已写 |
| 06 | `chapters/06-store-crud.md` | 门店管理 | 二 | 入门 | 已有 | 已写 |
| 07 | `chapters/07-drop-admin.md` | 发售和款式的管理 | 二 | 入门 | 已有 | 已写 |
| 08 | `chapters/08-login.md` | 短信验证码登录 | 二 | 入门 | 已有 | 已写 |
| 09 | `chapters/09-real-name.md` | 实名和资格 | 二 | 入门 | 已有 | 已写 |
| 10 | `chapters/10-first-registration.md` | 第一版登记 | 二 | 入门 | 已有 | 已写 |
| 11 | `chapters/11-load-testing.md` | 压测 | 三 | 进阶 | 部分 | 待写 |
| 12 | `chapters/12-registration.md` | 登记洪峰与截止对账 | 三 | 进阶 | 已有 | 已写 |
| 13 | `chapters/13-drop-cache.md` | 发售页缓存 | 三 | 进阶 | 没有 | 备选 |
| 14 | `chapters/14-draw.md` | 可复算抽签 | 三 | 进阶 | 没有 | 待写 |
| 15 | `chapters/15-payment.md` | 中签支付与递补 | 三 | 进阶 | 没有 | 待写 |
| 16 | `chapters/16-first-come.md` | 先到先得与写热点 | 三 | 进阶 | 没有 | 待写 |
| 17 | `chapters/17-pickup.md` | 提货预约与核销 | 三 | 进阶 | 没有 | 备选 |
| 18 | `chapters/18-ai-gateway.md` | AI：大模型调用网关 | 三 | 进阶 | 没有 | 待写 |
| 19 | `chapters/19-ai-rule-check.md` | AI：发售规则一致性检查 | 三 | 进阶 | 没有 | 待写 |
| 20 | `chapters/20-ai-scalper-posts.md` | AI：黄牛帖识别与线索关联 | 三 | 进阶 | 没有 | 待写 |
| 21 | `chapters/21-ai-fan-agent.md` | AI：粉丝客服 Agent | 三 | 进阶 | 没有 | 待写 |
| 22 | `chapters/22-scene-museum.md` | 场景包装：博物馆 | 四 | 待定 | 没有 | 待定 |
| 23 | `chapters/23-scene-marathon.md` | 场景包装：马拉松 | 四 | 待定 | 没有 | 待定 |
| 24 | `chapters/24-scene-concert.md` | 场景包装：演唱会 | 四 | 待定 | 没有 | 待定 |
| 25 | `chapters/25-scene-course-selection.md` | 场景包装：选课 | 四 | 待定 | 没有 | 待定 |
| 26 | `chapters/26-go-live.md` | 找一个真实用户上线 | 四 | 待定 | 没有 | 待定 |
| 27 | `chapters/27-resume.md` | 简历怎么写 | 五 | 面试 | 不涉及 | 待写 |
| 28 | `chapters/28-pitch.md` | 项目话术和自我介绍 | 五 | 面试 | 不涉及 | 待写 |
| 29 | `chapters/29-interview-questions.md` | 高频追问 | 五 | 面试 | 不涉及 | 待写 |

一共 29 章：第一部分 5 章，第二部分 5 章，第三部分 11 章（其中 13、17 是备选），第四部分 5 章，第五部分 3 章。路径都相对 `course/`。第四部分 22 到 26 的先后由作者定，表里是第四版计划第一节列场景的顺序，真实用户那一章排在最后。

一章写完：把状态改成「已写」，在 [../README.md](../README.md) 里给这一章加上链接，在 [pins.md](pins.md) 记一行。

## 对目录方向的调整

最初的方向见任务说明。下面每一条是改了什么、为什么。

1. **第二部分加了一章「第一版登记」（10）。**
   - 原来第二部分写到实名和资格就结束，读者手上还没有一条从登录走到登记的完整链路。第三部分一上来就是 Redis Lua 加 MQ 的登记，跨度太大。
   - 先用最直接的写法做一版：判阶段、判资格、INSERT 一行，靠唯一索引挡重复。读者入门阶段学的东西都用得上，第二部分也有了一个能交付的结尾。
   - 它也给第 12 章补上了对照组。这一版后来做成了 `ack-mode=SYNC_DB`，第 12 章的方案对比里同步写库那一行现在写的是有 `SYNC_DB`、没有压过，面试追问为什么不直接同步写库，也还只能答没有单独压过。第 11 章给它压出基线以后，第 12 章能拿实测数字比。
2. **压测从第三部分末尾挪到第三部分开头（11）。**
   - 进阶章的「压测和验证结果」一节要带压测数字和测试条件，读者第一次在第三部分看到 QPS、P99 时就要懂这些词，也要能自己跑。放在最后，前面每一章都得重新解释一遍。
   - 这台机器的数字波动很大。`docs/benchmark.md` 里不切主的背靠背 A/B（10 万人、并发 200）：同一个修复前的 jar，第一对跑出 1267 QPS，第二对只有 359；两对的方向也相反（修复前对修复后，第一对 1267 对 1028，第二对 359 对 1147）。交替跑、看 CPU 这些方法要在第一次测之前讲。
   - 压测的对象用第 10 章的同步登记和公开的发售接口，压出来的就是第 12、13 章的「改之前」。
   - 「数字怎么写进简历」的部分放到第 27 章。
3. **登记洪峰（12）挪到发售页缓存（13）前面。**
   - main 上登记已经写完，缓存还没有。按原来的顺序，第 12 章要假装读者已经有了缓存，等缓存写好还得回来改。
   - 第 13 章的痛点可以直接来自读者自己的代码：登记每次按主键查 3 次库（发售、款式、用户），`docs/design.md`「已知的不足」第一条就是这个。
   - 缓存写好之后，第 12 章里登记读发售、款式的那一段要回来改，见下文第 12 章的备注。
4. **「统一返回」按项目现在的做法讲。** 项目里成功直接返回数据，失败统一用 Problem Details（`application/problem+json`，多带一个 `code` 字段），没有黑马点评那种 `Result{success, errorMsg, data}` 包装。第 06 章讲这样选的原因：HTTP 状态码本身有含义，登记要靠 200 和 202 区分结果，网关和监控按状态码统计。「为什么不包一层 Result」放进第 06 章的面试题。
5. **第五部分用单独的面试章格式**（见 style.md）。第四部分原来定的是用进阶章的格式，因为两个外壳都要改核心流程（同行人、按组抽签、二次抽取），有方案取舍，也要自己测数字。第四版把第四部分改成了场景包装，不再新写机制，格式待定，见第 8 条。
6. **01 用导读格式。** 这一章没有代码，套入门章的「跑起来验证」「常见错误」是硬凑。03、04、05 三个设计章照入门章写，「一步步写」换成一步步推导，「跑起来验证」改成拿参考项目或 MySQL 检查：03 拿跑起来的参考项目逐条走用户故事；04 执行几条故意违反约束的 INSERT；05 看启动日志里外壳那一行，再把外壳配错看启动失败。
7. **编号从 01 开始。** 旧稿的「第 0 章」「第 3 章」作废，新旧对应和仓库里还写着旧编号的地方见下文。
8. **第三、四部分照代码的第四版计划改（11-30）。**
   - 代码那边 11-30 定了第四版计划（`docs/handoff/2026-11-30-plan-v4.md`），砍掉和新加了一些模块，课程目录跟着改。已经写好的 01–10、12 编号不动。
   - 分库分表砍了（shard-route、shard-migrate），分布式 ID 并进 payment，只留订单号不可推算，雪花 ID 的分片基因不做。原来的第 18 章「分布式 ID 与分库分表」没有代码了，删掉；订单号推不出来的那部分放进第 15 章。
   - antiscalper 砍了（第四版第六节 D6）：简历第 4 条没有限流和购买资格。原来的第 19 章「反黄牛：限流与两段式 token」删掉，作者定了不改成讲提货的限流；pickup 真做了的话，核销用的限流写成第 17 章里的一节。
   - 新加了大模型调用网关（ai-gateway）和粉丝客服 Agent（ai-cs，DeepSeek Harness 二开加 MCP 工具服务），各一章；黄牛帖识别扩成了黄牛帖识别和线索关联（ai-moderation）。四章按依赖排，网关在前：18 网关，19 规则检查和 20 黄牛帖都要用抽签的配置快照或冻结名单，21 客服要用付款和递补。
   - 演唱会、校园外壳不再新写机制（concert-*、campus-* 砍了）。主场景是潮玩；博物馆、马拉松、演唱会、选课这些场景，最后各写一章讲怎么把潮玩的代码包装成这个场景，各给一个包装仓库。第四部分从换外壳改成场景包装（22–25），状态都是待定，先后由作者定。外壳的扩展点代码还在，第 05、09 章照旧讲。
   - 作者 11-30 还说过要在课程里加一条路：找一个真实用户上线一次，比如校史馆参观预约、社团面试时段、讲座抢票。列成第 26 章，也是待定。
   - 缓存（cache）和提货核销（pickup）在第四版里是备选，第 13、17 章跟着标成备选，代码做了才写。
   - 第五部分顺延成 27–29。第 14、15、16 章的学习目标和对应的代码照第四版简历第 2、3、4 条对过一遍，第 19、20、21 章照第 5、6、7 条写。
   - 第四版 D13 定了现有代码以后按四层搬包：主线模块（到 ai-cs）都合进来以后，单独一个只搬包、不改行为的重构，第 1–12 章引用的类路径要跟着改。这次重构要不要写成一章，以后再定。

保留了方向但要写明的两个决定：

- **门店管理（06）和发售管理（07）排在登录（08）前面。** 这两章只学 CRUD，不同时学鉴权，所以这时 `/api/admin/...` 谁都能调。第 08 章加上拦截器之后，这些管理接口才要求 ADMIN。原版点评「匿名用户能调管理接口」的问题，读者会在自己的代码里先遇到一次，第 08 章的「默认拒绝」就有了来由。
- **AI 分成四章。** 旧稿 00 里是一章，方向里拆成黄牛帖识别、发售规则一致性检查两章。第四版又加了大模型调用网关和粉丝客服 Agent，一共四章（18–21），见第 8 条。

## 读者从哪份代码开始

方向要求「每一章都在上一章的代码上往前走」，但 main 不是一章一章长出来的：第 12 章的登记最先写完，第 06、07 章的管理接口后来才补上，第 10 章的同步登记最后才做成 `SYNC_DB` 模式。所以这样安排：

- 第 02 章分两半：前一半在读者机器上把参考项目（这个仓库的 main）跑起来，走一遍登录、实名、登记、开抽前检查，先看到要做成什么样；后一半读者新建自己的空工程，连上同一套 compose，能启动、健康检查是 UP。
- 从第 04 章起，读者在自己的工程里写：第 04 章写 `schema.sql`，第 06 章起每章加一块。`docker-compose.yml` 和 `docker/` 从参考项目复制。
- 参考项目的 main 是标准答案。章里的代码都从 main 摘，读者写完拿自己的代码和 main 对照。main 里有些代码是给后面的章用的（比如 `TokenRefreshInterceptor` 里给异步请求的那一段），章里只讲这一章用到的部分，并说清楚剩下的那段在哪一章讲。
- 每章结束时代码的快照（tag 或单独的分支）现在没有。要做的话，得在一条单独的分支上按章重新提交一遍，工作量大，等第二部分的代码都进了 main 再定。没有快照之前，章里不写「切到某个 tag」。
- 读者自己的工程也就是他简历上的项目，提交历史是他自己的。

## 现有两份稿子怎么处理

| 旧稿 | 现在在哪 | 怎么处理 |
|---|---|---|
| `course/00-overview.md`（第 0 章 项目总览） | 已用 `git mv` 挪到 `course/notes/legacy/00-overview.md` | 批量写时拆开重写，不整篇搬。取材：第一节「这门课是什么」→ 01；第二节「三种发售方式」→ 03；第三节「30 秒讲清业务」→ 28；第四节「换外壳」→ 01（一段）、05（扩展点），演唱会、校园两个外壳的机制第四版不做；第五节「关于数字」→ 11、27；第六节「怎么把项目跑起来」→ 02。文件里的相对链接（`../README.md`）挪过来以后已经失效，它只当底稿，不修 |
| `course/03-registration.md`（第 3 章 登记洪峰与截止对账） | 已用 `git mv` 挪到 `course/chapters/12-registration.md`，在新路径上按 style.md 重写，旧路径已经没有了 | 旧稿里删掉或挪出来的东西（数字出处、【实测】清单、演唱会外壳那条简历、「放弃的做法」完整表）放在 `numbers/12-registration.md`；挪之前的原文在 git 历史里，提交见 [pins.md](pins.md) |

## 旧编号和新编号

| 旧的说法 | 新的章 |
|---|---|
| 第 0 章 项目总览 | 01 这门课怎么学（主体），内容分到 02、03、28 |
| 第 1 章 登录与实名 | 08 短信验证码登录、09 实名和资格 |
| 第 2 章 发售页缓存 | 13 发售页缓存（备选） |
| 第 3 章 登记洪峰与截止对账 | 12 登记洪峰与截止对账 |
| 第 4 章 可复算抽签 | 14 |
| 第 5 章 中签支付与递补 | 15 |
| 第 6 章 先到先得首发 | 16 |
| 第 7 章 分布式 ID 与分库分表 | 这门课不做，订单号推不出来的部分在 15，原因见下一节 |
| 第 8 章 反黄牛 | 这门课不做，原因见下一节 |
| 第 9 章 AI | 19、20；第四版另加 18 网关、21 客服 |
| 第 10 章 压测 | 11 |

仓库里还写着旧编号、不归课程文件管的地方（改这些文件的人顺手改）：

- `docs/benchmark.md`「丢位后换款式」那一段的「第 3 章 3.3 节」（原来在 README 里，挪进 `docs/` 时带了过去）；
- `bench/REPORT.md` 第一行「第 3 章压测和 Redis 切主演练报告」；
- `pom.xml` 里 amqp 依赖的注释「第 3 章登记削峰会用到」；
- `src/main/resources/application.yml` 里「登记链路（第 3 章：登记洪峰与截止对账）」。

## 原稿章节对照

作者以前写的魔改点评原稿，各篇用在这门课的哪一章。原稿不在仓库里，怎么学它的写法见 [style.md](style.md) 开头。

| 原稿 | 用在哪 | 说明 |
|---|---|---|
| 01 引入多级缓存 | 进阶章的结构都照它排；内容用在 13 发售页缓存（备选） | |
| 02 引入分库分表 | 这门课不做 | 第四版计划砍了 shard-route、shard-migrate，参考项目里没有分库分表的代码，这门课不写没有代码的章。分库分表本来就是简历的备选条：原版点评和站上的 Hello 后端都讲过，容易撞车，旧计划 `docs/handoff/build/_plan.md` 的风险一节写过这一点。第 04 章讲自增主键和外键时，说清这门课不做分库分表，面试被问到怎么答。02 的写法照样学，总结那一节是范本 |
| 03 引入分布式 ID 生成器 | 这门课不做；订单号推不出来的部分在 15 | 第四版把 ids 并进 payment，只留订单号不可推算。雪花 ID 的分片基因只在分库分表时用得上，跟着砍了 |
| 04 秒杀可靠性 | 16 先到先得与写热点，只学结构 | |
| 点评优化后压测与 AB Test | 11、12 讲测出来的结果和排查的写法；原来给反黄牛那一章的 token 15 秒过期的案例不用了 | 第四版砍了 antiscalper（D6），限流和两段式 token 这门课不做：简历第 4 条没有限流和购买资格，限流也是原版点评讲过的通用做法。挡假账号靠第 09 章的实名和第 20 章的线索关联。提货核销真做了，核销用的限流写进第 17 章 |

## 可用的材料

- 根目录 `README.md`：已实现和计划中的功能、架构、技术栈和版本、压测和切主演练的摘要。接口、命令和真实输出、设计取舍、测试、压测和演练的完整数字、前端、常见问题在 `docs/` 下：`api.md`、`getting-started.md`、`design.md`、`testing.md`、`benchmark.md`、`frontend.md`、`faq.md`。
- `bench/REPORT.md` 和 `bench/results/`：压测和切主演练的完整记录。
- `docs/requirements.md`、`docs/database.md`，以及它们引用的 `docs/architecture.md`：别的 agent 在写的产品文档（需求清单和编号、现有表的设计理由、计划中的表）。写这份计划时还在工作区里、没有提交，用之前先确认进了 main。第 03、04、05 章主要取材于它们，第 14、15、17 章的表设计先看 `docs/database.md` 的计划，其中按分库分表写的几处（第 1 节外键和主键那两行的理由、第 3 节的分库分表设想、名额分配单独成表的理由、订单号说换分布式 ID 时改成猜不出来的编号）第四版不做，按款式 × 门店分桶、登记表加 `store_id` 那几处是 REG-6，也不做，用的时候要重新想。`docs/design.md`、`docs/architecture.md` 里分库分表、雪花 ID 的说法也一样，照第四版计划和 `schema.sql` 开头的约定写。
- `course/notes/legacy/00-overview.md`：旧稿，怎么用见上文。`course/03-registration.md` 已经重写成第 12 章。
- 作者的魔改点评原稿：结构和语气都照它写，主要照 c01「引入多级缓存」，其次是 c02「引入分库分表」；「引入分布式 ID」「秒杀可靠性」两篇只学结构。各篇用在哪一章见上一节。原稿不在仓库里，向作者要。详见 [style.md](style.md) 开头的「范本：作者的魔改点评原稿」。

## 写作顺序

1. 样张是第 06 章（入门章）和第 12 章（进阶章），作者看过，认可了这两章的写法。其余的章照这两章写。
2. 01–05 一批、07–09 一批，两批并行写。
3. 10 先实现同步写库的登记（`ack-mode=SYNC_DB`）再写；11 等机器空闲时交替跑、压出基线再写。
4. 13 起，按代码进 main 的顺序写。一章的代码没进 main，不写这一章。13、17 是备选，代码做了才写。
5. 第四部分 22–26 是待定，等作者定了要不要写、先后怎么排再写。场景包装章要等统一压测以后，和包装仓库一起做（第四版模块表最后一行）。
6. 27、28、29 等第三部分写完大半再写，简历条目和追问从各章汇总。

## 各章计划

每章四项：学习目标、前置知识、对应的代码、计划的图。计划的图每一项后面的括号写用什么做，分工照 [style.md](style.md) 6.3：静态的机制、组件之间怎么连、几种做法放在一条轴上比，用 `image_gen`；有先后、有状态的过程用交互组件，分支少的用表格；压测和演练的数字用 matplotlib；精确的表结构、ER 图用 Mermaid `erDiagram` 或 SVG。标了「和第 N 项做成同一个」的几项合成一个组件。第 06、12 章写的是章里实际用的图。

### 01 这门课怎么学

- **学习目标**
  - 说得出学完手上有什么：一个能跑的限量发售后端、自己测出来的数字、一份简历和一套话术；
  - 知道每章怎么跟着做：在自己的工程里写，写完和参考项目的 main 对照；
  - 知道入门章和进阶章各按什么顺序读；
  - 知道外壳和三个扩展点是什么，参考项目只实现潮玩；第四部分有哪几个场景、怎么选，也可以找真实用户上线；
  - 知道简历上的数字为什么必须自己测。
- **前置知识**：不需要。
- **对应的代码**：不涉及。根目录 README 的「功能」「技术栈和版本」可以引用。底稿是 `legacy/00-overview.md` 第一节，以及第四节、第五节「关于数字」的一部分。
- **计划的图**
  1. 全书五个部分和各章的路线图（image_gen）：`01-roadmap`；
  2. 三种玩法放在一起：登记抽签、先到先得、核销提货：没画，写成了 2.1 的表格，比图多一列「在哪几章做」；
  3. 读者的工程和参考项目的关系：每章写完对照 main（image_gen）：`01-follow-along`；
  4. 核心机制共用、三个扩展点可换（image_gen）：`01-skins`；另有组件 `widgets/01-skins.html`，一步步看换一个外壳要动哪些地方；
  5. 入门章和进阶章的结构对照：没画，写成了 3.2、3.3 两张表格。
- **第四版目录调整时改的地方**：`01-roadmap` 的第 3 个框改成 11–21 高并发和 AI（小字压测、登记、抽签、支付、模型调用），第 4、5 个框改成 22–26 场景包装、27–29 面试准备，goal 和图注加了第三部分讲高并发和用大模型做的几个功能，`01-skins` 里演唱会、校园两个框的小字改成参考项目不写，两张图的 prompt 在 `figures/prompts/01.yaml`，图要重出。4.1 末段、4.2 的表最后一行、4.3 选哪个改成参考项目只实现潮玩、在第四部分的场景里挑；组件里演唱会、校园两栏每一项的章号换成参考项目不写，skin 键和步数没动，4.2 末尾那段的组件链接照旧能用。后来需求定了先到先得只放补货和递补剩下的名额、REG-6 不做：2.1 的段落和表、4.2 表的名额怎么分、4.2 末段潮玩那句改了；组件潮玩一栏的 ② 改成只按款式分桶，⑤ 改成不用改核心流程，步数没变，链接照旧。
- **状态**：已写。

### 02 环境准备

- **学习目标**
  - 装好 JDK 17 或更高、Maven 3.9、Docker 和 compose、一个 IDE；
  - 看懂 `docker-compose.yml` 起了哪几个容器、端口表里每个端口是干什么的、为什么应用连的是 Toxiproxy；
  - 跑通 `mvn test` 和 `mvn spring-boot:run`，认得启动日志里外壳和种子数据那两行；
  - 用 curl 走一遍登录、实名、登记、开抽前检查；
  - 新建自己的空工程：`pom.xml` 里每个依赖做什么、`application.yml` 和 profile、为什么不带 profile 启动会失败。
- **前置知识**：01；会在终端里敲命令。
- **对应的代码**：已有。`docker-compose.yml`；`docker/mysql/init/00-databases.sql`、`docker/rabbitmq/20-fairdrop.conf`、`docker/toxiproxy/toxiproxy.json`；`pom.xml`；`src/main/resources/application.yml`、`application-dev.yml`；`FairdropApplication.java`；`dev/DevDataInitializer.java`。`docs/getting-started.md` 里「走一遍登录流程」「走一遍登记」的命令和输出是在空数据卷上真跑出来的，可以照用，输出里的时间和 token 每次不同。读者空工程的起点用 Spring Initializr 生成，依赖照 `pom.xml` 选，不另建模板仓库。
- **常见错误的素材**：端口被占用、没有 `docker compose` 子命令、Maven 走公司镜像卡住、不带 profile 启动失败、改了 `schema.sql` 开发库没变化，都在 `docs/faq.md` 里。
- **计划的图**
  1. compose 起的 5 个容器、端口，以及 Toxiproxy 夹在应用和中间件之间（image_gen）：`02-compose`；
  2. 宿主机、Colima 虚拟机、容器、应用、curl 的位置关系：和第 1 项合成了 `02-compose`，图里外框是你的电脑，Docker 是里面的一个框；Colima 虚拟机没有单独画，在 2.1 和 4.6 用话说；
  3. 启动顺序：没画。compose 等健康、建表脚本只在空数据卷上执行、种子数据那一行，分别写在 2.2、2.4 和 4.6，没有能一步步点的过程；
  4. `application.yml` 和 `application-dev.yml` 怎么叠加（image_gen）：`02-profiles`；
  5. 走一遍登录和登记的请求：组件 `widgets/02-walkthrough.html`，分登录、实名和登记、管理员三条路，每一步的请求和响应都是章里贴的真实输出；
  6. 读者自己的空工程目录长什么样：没画，写成了 2.8 里 `find` 的输出；
  7. 计划外加了一张：参考项目和空工程连同一套中间件（image_gen）：`02-two-projects`。
- **和计划不一样的地方**：start.spring.io 只给 Spring Boot 4.x，生成骨架以后整个换成参考项目的 `pom.xml`；compose 只在参考项目目录里起，读者的空工程连上去，读者自己的 compose 从第 04 章开始。
- **状态**：已写。

### 03 需求分析

- **学习目标**
  - 说清限量发售是什么业务，热门款为什么用登记抽签、不用秒杀；
  - 写出三种玩法的业务流程：登记抽签、先到先得、核销提货；
  - 用「作为……我想……以便……」写用户故事，每条带验收条件；
  - 把洪峰、公平、一致性写成能验证的需求，比如「截止前受理的登记都在名单里」「任何人能用公开数据复算出同一份中签名单」「同一个名额不会递补两次」；
  - 分清这个项目做什么、不做什么（不做盲盒抽赏、不接真实支付和真实实名）。
- **前置知识**：01；02（跑过参考项目更容易对上）。
- **对应的代码**：不涉及。「跑起来验证」拿第 02 章跑起来的参考项目，按用户故事逐条走，标出哪些现在就能走通。材料：`docs/requirements.md`（需求清单、用户故事、主流程）；`legacy/00-overview.md` 第二节「三种发售方式」和「为什么是抽签购，不是盲盒抽赏」。
- **计划的图**
  1. 登记抽签的全流程：实名、登记、截止、抽签、付款或递补、提货：组件 `widgets/03-flows.html` 的「登记抽签」那条路；
  2. 先到先得的流程：同一个组件的「先到先得」；
  3. 核销提货的流程：同一个组件的「到店核销提货」；
  4. 角色和他们能做的事（image_gen）：`03-roles`，另有 2.3 节的表；
  5. 一场发售的时间线（image_gen）：`03-timeline`，洪峰画成登记期两头的两段短条，没有画曲线，因为没有实测的流量形状；
  6. 一个中签名额的状态：写成了 2.2 节的表格；
  7. 非功能需求和验证方法的对照：没画，写成了 2.5 节的表格，多一列章号；
  8. 计划外加了一张：先到先得和登记抽签的对照（image_gen）：`03-fcfs-vs-lottery`。
- **和计划不一样的地方**：「跑起来验证」只验了故事 1 到 4 里不用新建发售的几条；新建草稿、并发发布会改共用库里发售的 id，留给第 07 章。
- **第四版需求调整时改的地方**：发售一律先登记、再抽签，先到先得只放补货的那一批和递补截止、候补用完以后剩下的名额。2.1 末段、2.2 先到先得那段、面试问答里小批量的款走先到先得的说法改掉；组件先到先得的第 1 步（DROP-5）从建一场先到先得的发售改成开放先到先得的名额，步数没变。代码 PR #19 合了以后，2.1 末段改成引 DROP-5 的原文；2.2 名额状态表里已关单那一行照 BACK-3 改成候补用完或到了递补截止时间转去先到先得，组件登记抽签第 8 步同步；2.4 和面试问答里真人这一层靠实名和风控改成靠实名和黄牛帖识别里的线索关联。
- **状态**：已写。

### 04 库表设计

- **学习目标**
  - 从用户故事里找出实体和它们之间的关系；
  - 选字段类型：`BIGINT` 主键、`CHAR(11)` 手机号、`DATETIME(3)`、`VARCHAR` 的长度；
  - 主键先用自增，知道它的两个问题：能被猜出业务量（订单号在第 15 章单独做成推不出来的），分库分表时会重复（这门课不做分库分表，面试被问到怎么答）；
  - 用唯一索引表达业务规则：一证一号、一场发售一人一条登记；
  - 说得出为什么不建外键：很多公司的规范不让建（阿里巴巴 Java 开发手册列成强制）；每张表只归一个模块，外键会让一个模块的写入去查另一个模块的表；当初还想给分库分表留路，这门课最后没做分库分表；
  - 状态字段只记生命周期，「登记中、已截止」由时间现算；
  - 时间和时区：业务时区 Asia/Shanghai、MySQL 的 `default-time-zone`、全应用一个 `Clock`；
  - 用 CHECK 约束兜底；表名为什么加 `fd_` 前缀。
- **前置知识**：03；SQL 的 `CREATE TABLE`、`INSERT`、`SELECT`（章里给最小背景）。
- **对应的代码**：已有。`src/main/resources/db/schema.sql`（`fd_user`、`fd_store`、`fd_drop`、`fd_drop_sku`、`fd_registration`）；`docker-compose.yml` 里 MySQL 的时区设置；`config/ClockConfig.java`；`drop/DropStatus.java`、`drop/DropPhase.java`。后面各章要加的表（中签结果、订单、提货时段、核销记录）在各自的章里设计，这一章只从需求里列出实体名。材料：`docs/database.md` 的约定和第 2 节。第 06 章的代码给 `fd_store` 加了 `enabled` 列（门店只停用、不删除），这一章按加了这一列的表结构写，停用的理由可以在这里先讲，也可以留给第 06 章。
- **计划的图**
  1. 五张表的 ER 图：第一节的 Mermaid erDiagram；
  2. 从用户故事到实体的推导：没画，写成了 2.1 节的表格，多一列章号；
  3. 发售状态：DRAFT、PUBLISHED、DRAWN、CANCELLED：2.5 节的表格；
  4. 状态和阶段（image_gen）：`04-status-phase`；
  5. 唯一索引挡住第二次登记：组件 `widgets/04-unique.html`，两个连接交替执行先查后插，没有唯一索引和有唯一索引两条路；
  6. 分库以后外键为什么跨不了（image_gen）：`04-no-fk`，第四版不做分库分表以后删了，图和 prompt 都删了，2.7 节不补新图；
  7. `accepted_at` 和 `created_at` 的差别（image_gen）：`04-two-times`。
- **和计划不一样的地方**：`ClockConfig` 这一章只讲为什么要一个固定时区的时钟，代码留给第 05 章写（第 07 章说它来自架构设计）；`DropStatus`、`DropPhase` 这一章只讲表里的 status 和现算的阶段，枚举和 `Drop.phaseAt` 留给第 07 章。从这一章起读者在自己的工程里起 compose：复制 `docker-compose.yml` 和 `docker/`，`down -v` 再 `up`，MySQL 按读者的 `schema.sql` 建表；参考项目连的也是这个库。
- **第四版需求调整时改的地方**：2.2 节 `schema.sql` 开头的约定 3、4 照代码 PR #19 改过的原文引（不做分库分表、主键一直自增、对外的编号另外生成），原来用 `-- ...` 省掉的约定 4 现在写全；约定 3 括号里的 `idx_registration_user` 读者的登记表没有，正文说了可以不写。主键那段改成订单号在第 15 章、核销码在第 17 章。
- **状态**：已写。

### 05 架构设计

- **学习目标**
  - 分层：Controller、Service、Mapper 各管什么，为什么不在 Controller 里写 SQL；
  - 按业务分包（`auth`、`user`、`store`、`drop`、`registration`、`skin`）和按层分包的区别；
  - 为什么要 Redis（共享登录态、原子的判断和计数、热点数据）、为什么要 MQ（削峰、确认点、解耦），只讲需求，不讲实现；
  - 配置和 profile：dev、test、bench 分开，公共配置不带连接默认值；
  - 外壳扩展点：三个接口、每个外壳各写一个 `@Component` 实现、按配置选择、启动时校验。
- **前置知识**：03、04；Java 的接口和实现类。
- **对应的代码**：已有。包结构 `src/main/java/com/fairdrop/`；`skin/EligibilityPolicy.java`、`QuotaBucketing.java`、`FulfillmentMethod.java`、`SkinRegistry.java`、`skin/trendytoy/`；`config/FairdropProperties.java`、`ClockConfig.java`、`WebMvcConfig.java`；`application*.yml`；测试 `SkinRegistryTest`。材料：`docs/architecture.md`（进了 main 的话）。
- **计划的图**
  1. 整体架构（image_gen）：`05-architecture`，画的是多个实例和 Redis、RabbitMQ、MySQL，应用里面的层没画（分层在 2.2 节的表格里）；
  2. 一次请求经过的层：没画，第 06 章有组件 `06-request-path`；
  3. 按层分包和按业务分包对照（image_gen）：`05-packages`；
  4. 需求到组件：写成了 2.3 节的表格；另画了一张各个实例各用自己的时钟、截止点不止一个（image_gen）：`05-two-clocks`；
  5. 外壳扩展点（image_gen）：没画，`05-skin-points` 竖版重画两次还错字，2.7 节改成一段文字，2.8 节的组件演示 `SkinRegistry` 怎么挑；
  6. profile 和环境变量：没画，第 02 章讲过 profile，有图 `02-profiles`；
  - 组件 `widgets/05-skin-pick.html`：`SkinRegistry` 按配置挑实现，配对了、配了没有实现的外壳、同一个外壳有两个实现三条路。
- **和计划不一样的地方**：读者在这一章写的是 `application.yml` 的 `fairdrop:` 一段、`FairdropProperties`、`ClockConfig` 和启动类上的 `@ConfigurationPropertiesScan`。`skin` 包的代码这一章只讲、不让读者放进工程：`EligibilityPolicy.check` 要一个 `Drop`，第 07 章才写，现在放进去编译不过；第 07 章 2.7 节让读者把 `skin/` 复制过去。演示配错外壳用的是参考项目。profile 第 02 章讲过，这一章不重复；`WebMvcConfig` 留给第 08 章。第 07 章 2.7 节的搬运清单里 `FairdropProperties`、`ClockConfig`、`@ConfigurationPropertiesScan`、`fairdrop:` 配置这几项读者在第 05 章已经写了，那段是「还没有的话」的写法，不删也对，要不要删短由写第 07 章的人定。
- **状态**：已写。

### 06 门店管理

- **学习目标**
  - 写实体类和 MyBatis-Plus 的 Mapper（`BaseMapper`），知道列名和字段名怎么对上；
  - 写 Service，知道哪些逻辑放这一层；
  - 写 Controller：`@RestController`、`@RequestMapping`、`@PathVariable`、`@RequestBody`；
  - 请求对象、实体、响应对象分开，用 record；
  - 参数校验：Bean Validation 的注解和 `@Valid`，校验范围和表上的 CHECK 约束一致；
  - 统一的错误响应：`BizException`、`GlobalExceptionHandler`、Problem Details 加 `code`；
  - 分页：一条 COUNT、一条 LIMIT / OFFSET，返回总数；
  - 名称重复（唯一索引冲突）转成 409；
  - 门店只停用、不删除，以及原因。
- **前置知识**：02（自己的空工程）、04（`fd_store`）、05（分层）。
- **对应的代码**：已有（`67d2589` 进的 main）。
  - `store/Store.java`、`StoreMapper.java`（分页的 COUNT 和 LIMIT / OFFSET 两条 SQL 写在这里）、`StoreService.java`、`StoreForm.java`（带校验注解的请求）、`StoreView.java`、`StoreController.java`（用户端，只列启用的门店）、`AdminStoreController.java`（`/api/admin/stores`：分页模糊查、按 id 查、新建、修改、停用、启用）；
  - `common/PageResult.java`（没用 MyBatis-Plus 的分页插件，类注释里写了原因）、`BizException.java`、`ErrorCodes.java`、`GlobalExceptionHandler.java`（查询参数的校验失败也转成同一种 400）；
  - `schema.sql` 里 `fd_store` 加了 `enabled` 列，门店只停用、不删除；
  - 测试 `AdminStoreIntegrationTest`，管理接口测试的公共部分 `support/AdminApiTestBase.java`。
  - `StoreService` 没有 `@Transactional`，类注释里写了原因（每个写操作只有一条 SQL），可以顺带讲「什么时候不需要事务」，事务本身放到第 07 章。
  - `StoreController.list()` 上的 `@PublicApi` 是第 08 章的东西，摘代码时先去掉，说一句它是第 08 章加的。
  - 读者这时还没有登录，自己工程里的管理接口谁都能调，章里照实说，第 08 章再加保护。参考项目的 main 上这些接口已经要求 ADMIN，「跑起来验证」对照参考项目时，要先按第 02 章的步骤拿到管理员 token。
- **计划的图**：按章里实际用的写，一共 3 张 image_gen、1 张 Mermaid erDiagram 和 1 个交互组件，另有两张表格（做法见 [figures.md](figures.md)）。
  1. `fd_store` 的表结构，在 2.1（Mermaid erDiagram，原计划里没有）；
  2. 三层和两个包，在 2.2（image_gen，`06-layers.png`）；
  3. 请求对象、实体、响应对象之间的转换，在 2.5（image_gen，`06-request-path.png`）；
  4. 一个请求在各层之间怎么走：正常、校验失败、同名 409、找不到 404 四条路，在 2.7（交互组件 `widgets/06-request-path.html`）。原计划的「新建门店从 Controller 到 MySQL」和「校验失败的响应长什么样，标出 `code` 和 `errors`」都放进了这个组件；
  5. 异常从 Service 抛出，到 `GlobalExceptionHandler` 变成响应，在 2.8（image_gen，`06-error-response.png`）；
  6. 「先查后插」挡不住重名，在 2.6；分页的两条 SQL 和 `total`，在 2.10（表格，按顺序排的步骤）。这两项原计划是「名称重复时的分支」和「分页的两条 SQL」，章里原来是两张 sequence 图，后来改成了表格。
- **写这一章时记下的事**
  - 标题按这张表用「门店管理」；派试写任务时用的名字是「第一个 CRUD：门店管理」，没有采用。
  - 正文（不算代码块、表格和标题）大约 1.3 万字，比较长。作者看过试写以后，如果觉得读者一次跟不完，可以从「修改门店」处拆成两章，同时改这张表和 README。
  - 代码里有几处过程用语。章里照原文摘到的有两处，要改得先改代码、再同步章里的代码段：`StoreForm` 上 `@AssertTrue` 的提示「营业开始时间要早于结束时间（这一批不支持跨零点营业）」，其中「这一批」会被残留检查 A 命中，接口还会把这句原样返回给调用方；`StoreForm` 经纬度前面的注释「范围和 Redis GEO 一致，后续章节把门店写进 GEO 时不会被拒」。`Store.java`、`StoreService.java` 的类注释和 `schema.sql` 的注释里也有「后续章节」「这一批」，章里摘代码时用 `// ...`、`-- ...` 略掉了。
- **状态**：已写。

### 07 发售和款式的管理

- **学习目标**
  - 一对多：一场发售多个款式，怎么建、怎么查，避免一场发售查一次款式的 N+1；
  - `@Transactional`：什么时候回滚、什么时候不生效（同类内部调用、检查型异常）；
  - 状态流转：只允许 DRAFT 到 PUBLISHED、DRAFT 或 PUBLISHED 到 CANCELLED，用带条件的 UPDATE 防止两个人同时改，影响行数为 0 时回 409；
  - 发布前检查：至少一个款式、每个款式名额大于 0、开放早于截止且截止不晚于抽签、截止时间还没过，不满足回 409；
  - 「未开始、登记中、已截止」现算，不落库。
- **前置知识**：06；04（`fd_drop`、`fd_drop_sku`、状态字段）。
- **对应的代码**：已有（`06e5b45` 进的 main）。
  - `drop/AdminDropService.java`（新建和修改草稿用 `@Transactional`，发布用 `TransactionTemplate`，类注释和方法注释里写了为什么：预热要在提交之后做，同类内部调用 `@Transactional` 不生效，异常要一直抛出去才回滚）、`DropForm.java`、`AdminDropController.java`（`/api/admin/drops`：分页列表、详情、新建草稿、修改草稿、发布、取消）、`DropMapper.java`、`DropSkuMapper.java`（条件更新）、`DropQueryService.java`、`DropView.java`；
  - 原有的 `Drop.java`、`DropSku.java`、`DropStatus.java`、`DropPhase.java`、`DropController.java`（公开列表、资格检查）；
  - 规则：只有草稿能改；发布之后整场不能改，要改只能取消了重建；改草稿、发布、取消都是条件更新，看影响行数判断这一次有没有改成；
  - 测试 `AdminDropIntegrationTest`、`PublishRulesTest`。
  - `bench/BenchController.java` 里也有建发售和提前截止，只在 bench profile 下、只给压测用，不当这一章的代码讲。
  - 发布时 `AdminDropService` 会把登记窗口预热进 Redis（调 `RegistrationGate.warm`）。读者这时还没有登记链路，章里先不写这一步，第 12 章讲窗口预热时补上。
  - `DropController` 的公开列表标了 `@PublicApi`（第 08 章的东西），资格检查接口属于第 09 章，摘代码时这两处先不写。
  - 用户端还没有单个发售的详情接口（`GET /api/drops/{id}`），放到第 13 章和缓存一起做。
- **计划的图**
  1. 发售和款式的一对多（Mermaid erDiagram）；
  2. 新建发售的事务边界，款式插入失败时整体回滚（交互组件，和第 4 项做成同一个）；
  3. 状态机和每个状态允许的操作（表格）；
  4. 两个管理员同时发布和取消，条件 UPDATE 怎么挡（交互组件，和第 2 项做成同一个）；
  5. 同一场发售在不同时刻的阶段（时间轴，image_gen）；
  6. N+1 查询和一次查出全部款式（image_gen）。

  实际用的：3 张 image_gen、1 张 Mermaid erDiagram、1 个交互组件，另有两张表格。
  1. `fd_drop`、`fd_drop_sku` 的一对多，在 2.1（Mermaid erDiagram）；
  2. status 和 phase 的时间轴，在 2.2（image_gen，`07-phase-timeline.png`）；
  3. 状态和每个状态允许的操作，在第一节（表格）；
  4. `@Transactional` 的代理和类内部调用，在 2.8（image_gen，`07-tx-proxy.png`，原计划里没有）；
  5. 新建、款式重名回滚、发布没有款式的草稿、补上款式后发布、两个发布请求同时到、取消两次，六条路做成一个组件，右边两张表跟着每一步变，在 2.7（交互组件 `widgets/07-drop-lifecycle.html`，原计划的第 2、4 项）；
  6. N+1 和一次查出全部款式，在 2.12（image_gen，`07-n-plus-one.png`）。
- **写这一章时记下的事**
  - 章里的请求和输出是对着参考项目（dev profile，库里已有两场示例发售）真实跑出来的，命令写成读者工程的样子：8080 端口、不带 token。实际跑的命令和原始输出记在 `numbers/07-drop-admin.md`。
  - 发布时的预热登记窗口（`warmRegistrationWindow`）在 `publish` 里用 `// ...` 略掉了，构造方法照原文摘、正文说明 `RegistrationGate` 先不加；为什么用 `TransactionTemplate`，正文按「提交之后还要预热」讲，读者现在的工程里没有这一步，写 `@Transactional` 结果一样。第 12 章补这一行时可以接着讲。
  - `AdminDropService` 依赖 `SkinRegistry`（`skin` 列不能为空，`setSkin(skins.activeSkin())` 省不掉）和 `Clock`（`ClockConfig` 提供，它又依赖 `FairdropProperties`）。第 06 章没有让读者写这几样，所以 2.7 节列了要从参考项目搬的东西：`config/FairdropProperties.java`、`config/ClockConfig.java`、`skin/` 整个包（`SkinController.java` 除外，它用到第 08 章的 `@PublicApi`）、启动类上的 `@ConfigurationPropertiesScan`、`application.yml` 里 `fairdrop:` 下的 `skin`、`zone`、`auth`、`real-name`（`FairdropProperties` 有 `@NotNull`，缺一个就起不来）。这份清单在一个照读者工程搭的小工程上验证过：编译通过、能启动，新建、发布、取消都对。第 05 章写的时候要对一下：第 05 章已经让读者写了这些的话，第 07 章这段可以删短。
  - 代码里的过程用语，摘代码时略掉的：`DropStatus` 里 `DRAWN` 的注释「已抽签（后续章节）」（用 `// ...` 代替）；`DropController` 资格检查接口注释里的「登记接口本身在后续「登记洪峰」一章实现」（整个方法略掉）。没摘到、但同一批文件里有的：`AdminDropService` 类注释的状态图里「抽签（后续章节）」，`ClockConfig` 类注释「后续章节讲「服务端时间权威」时……」，`schema.sql` 里 `fd_registration` 上面的「后续章节」。
  - 跑的时候发现：请求体里的时间带 `Z`（`2026-12-20T12:00:00Z`）时 Jackson 不报错，按 UTC 读出 12 点存进 `LocalDateTime`，和北京时间差 8 小时；带 `+08:00` 反而回 400。章里写成了常见错误 4.1。要不要在代码里拒掉带时区的时间，由作者定。
  - 第 06 章「跑起来验证」最后一步的 `docker exec ... mysql ...` 没带 `--default-character-set=utf8mb4`，这台机器上中文会显示成问号；第 07 章的命令带上了。第 06 章要不要补，由作者定。
- **状态**：已写。

### 08 短信验证码登录

- **学习目标**
  - 多实例下 Session 的问题，为什么改成 token 加 Redis；
  - 验证码：`SecureRandom`、`SET NX EX` 限频、Lua 里原子地校验并删除、试错上限；
  - token：随机串、Redis Hash、`MULTI` 里 `HSET` 和 `EXPIRE`、每次访问续期；
  - 双拦截器：第一层只续期不拦截，第二层默认要求登录，`@PublicApi` 放行；
  - `ThreadLocal` 和 `afterCompletion` 里的清理；
  - `/api/admin` 按路由模板判 ADMIN，以及 `/api;x=1/admin/drops` 这类写法为什么能绕过按字符串前缀的判断；
  - 和原版点评的差异：登出删 token、验证码不打日志、默认拒绝。
- **前置知识**：05、06、07（要保护的管理接口）；Redis 的几个基本命令（章里给最小背景）。
- **对应的代码**：已有。`auth/AuthController.java`、`AuthService.java`、`TokenStore.java`、`BearerToken.java`、`LoginUser.java`、`UserContext.java`、`PublicApi.java`、`RedisKeys.java`、`TokenRefreshInterceptor.java`、`LoginRequiredInterceptor.java`、`auth/sms/SmsGateway.java`、`SmsGatewayConfig.java`；`config/WebMvcConfig.java`；`user/User.java`、`UserMapper.java`、`UserRole.java`、`UserService.java`、`MeView.java`、`UserController.java`（`GET /api/users/me`）；`lua/verify_login_code.lua`；测试 `AuthFlowIntegrationTest`、`AdminAccessIntegrationTest`、`TokenRefreshInterceptorTest`、`DevProfileIntegrationTest`。
  - `TokenRefreshInterceptor` 里 `afterConcurrentHandlingStarted` 和 ASYNC 二次分派那一段是给登记接口（返回 `CompletableFuture`）用的，这一章只讲同步请求，那一段放到第 12 章。
  - `BenchTokenIssuer` 只给压测用，这一章不讲。
- **计划的图**
  1. 两台实例时 Session 找不到（image_gen）；
  2. 发码、登录、带 token 访问、登出（交互组件，和第 4 项做成同一个）；
  3. 验证码在 Redis 里的三个 key 和各自的过期时间（image_gen）；
  4. 双拦截器：哪些请求过哪一层、谁放行谁拦（交互组件，和第 2 项做成同一个）；
  5. `ThreadLocal` 不清理时，下一个请求读到上一个人（image_gen）；
  6. 路由模板和原始 URL 前缀的区别（image_gen）；
  7. token 续期的时间线（image_gen）。

  实际用的：3 张 image_gen、1 张 Mermaid erDiagram、1 个交互组件，另有一张表格。
  1. `fd_user` 的表结构，在 2.3（Mermaid erDiagram，原计划里没有）；
  2. 两台实例时 Session 找不到，在 2.1（image_gen，`08-session-vs-token.png`）；
  3. 登录用到的四个 Redis key 和各自的过期时间，在 2.4（image_gen，`08-redis-keys.png`，比原计划多了 token 那一个）；
  4. 发码、再发码、登录、输错、查看自己、不带 token、管理接口、登出八条路做成一个组件，泳道是 Spring MVC、两层拦截器、Controller 和 Service、Redis、异常处理，右边是 Redis 里的 key 和 `UserContext`，在 2.7（交互组件 `widgets/08-login-flow.html`，原计划的第 2、4 项）；
  5. `ThreadLocal` 不清理时下一个请求读到上一个人，在 2.9（image_gen，`08-threadlocal-leak.png`）；
  6. 路由模板和原始 URL 前缀：没画。横版、竖版的 prompt 各交给 Codex 一次，都被拒了（理由是请求路径能直接复现越权），没有调生图工具。按协调方的意见不再换说法重试，2.10 节改成一张三行的表（请求里的 URL、Spring 路由到哪、`getRequestURI()` 拿到的）加文字，组件里管理员那条路演示路由模板怎么判断；
  7. token 续期的时间线：没画。续期在组件「查看自己」那条路的第一层拦截器里演示，2.9 节贴了实测的三个 `TTL`，再画一张时间轴重复了。
- **写这一章时记下的事**
  - 章里的请求和输出是对着参考项目（dev profile）真实跑出来的，命令写成读者工程的样子。有几处输出来自照读者工程搭的小工程（2.9 只注册第一层、2.10 的 predict 和 4.3 故意写错、4.4 不带 profile）。实际跑的命令、手机号和用户 id 记在 `numbers/08-login.md`。
  - `TokenRefreshInterceptor` 的 ASYNC 分支和 `afterConcurrentHandlingStarted`、`LoginRequiredInterceptor` 开头的 ASYNC 判断都用 `// ...` 略掉了，类注释照原文摘，正文说这部分在「登记洪峰与截止对账」一章讲。第 12 章已经写好，没有改它；它讲 `afterConcurrentHandlingStarted` 时可以对一下第 08 章留下的这句话。
  - `TokenStore.newToken` 的注释里有 `{@link BenchTokenIssuer}`，照原文摘了，正文说这门课不写这个类、注释里的 `{@link}` 不影响编译（读者工程上编译过）。
  - `UserService` 的构造方法照原文摘（带 `RealNameHasher`），正文让读者先不加这个参数；绑定实名的方法和 `UserController` 的实名接口用 `// ...` 略掉，第 09 章写。
  - `BizException` 的 `unauthorized`（2.3）、`serviceUnavailable`（2.6）、`tooManyRequests`（2.7）三个工厂方法由正文让读者加。第 06 章摘 `BizException` 时略掉了全部工厂方法，第 07 章用到的 `badRequest` 也是第 07 章补的。
  - `@PublicApi` 要补在 `StoreController.list()`、`DropController.list()` 上，`SkinController.java` 这时从参考项目复制，和第 06、07 章「先去掉、第 08 章再加」的说法对上了。
  - 参考项目的 `application.yml` 里有 `spring.jackson.default-property-inclusion: non_null`，第 02 章摘 `application.yml` 时用 `# ...` 略掉了，第 06、07 章也没让读者加。第 08 章 2.7 节让读者加上。第 06、07 章贴的输出里没有值是 `null` 的字段（门店、发售的字段都是必填），不受影响；第 02 章要不要直接摘进去，由作者定。
  - 第 02 章的种子数据里有手机号 13800000000 的管理员，读者工程连的是同一个库，可以直接用它登录拿管理员 token。2.11 节照实说了，演示改角色时用的是自己登录过的手机号。
  - 改角色要重新登录才生效（角色存在 token 的 Hash 里），降权也一样，旧 token 在过期或登出之前还是管理员。参考项目接受这一点，章里写成了常见错误 4.2 和面试题。要不要在改角色时删掉这个用户的 token，由作者定。
  - 第 06 章摘的代码注释里有一处「后续章节把门店写进 GEO」，不是这一章的，没动。
  - 2.7 节 429 的 `Retry-After` 是 59、紧接着查的 `TTL` 是 60，补了一句原因：`getExpire` 按毫秒取剩余时间再往下取整，`redis-cli` 的 `TTL` 是四舍五入。最后一行加了「下一章：[实名和资格](09-real-name.md)」。
- **状态**：已写。

### 09 实名和资格

- **学习目标**
  - 身份证号的格式和校验位（GB 11643），以及它只能挡手误；
  - 为什么不存明文，为什么普通 SHA-256 不够（取值空间小，可以逐个枚举），HMAC 和密钥放在哪；
  - 唯一索引保证一证一号，条件 UPDATE（`real_name_hash IS NULL`）保证一号只实名一次；
  - 证件号不出现在响应、日志和异常信息里（record 的 `toString`、校验失败不回显值）；
  - 外壳扩展点第一次用上：`EligibilityPolicy`、`Registrant`、`EligibilityResult`、`SkinRegistry`；
  - 资格检查接口。
- **前置知识**：08；05（扩展点的设计）。
- **对应的代码**：已有。`user/ChineseIdNumber.java`、`RealNameHasher.java`、`UserService.java`（绑定实名）、`UserController.java`（`POST /api/users/me/real-name`）；`config/FairdropProperties.java`（实名密钥）；`skin/EligibilityPolicy.java`、`EligibilityResult.java`、`Registrant.java`、`SkinRegistry.java`、`skin/trendytoy/TrendyToyEligibilityPolicy.java`、`TrendyToySkin.java`；`drop/DropController.java` 的资格检查；测试 `RealNameTest`、`RealNameIntegrationTest`、`SkinRegistryTest`、`TrendyToySkinTest`。
- **计划的图**
  1. 绑定实名的处理顺序：格式、校验位、HMAC、条件 UPDATE（交互组件，和第 3、4 项做成同一个）；
  2. 普通哈希被枚举、HMAC 枚举不了（image_gen）；
  3. 两个账号绑同一个证件，第二个撞唯一索引（交互组件，和第 1、4 项做成同一个）；
  4. 资格检查的调用关系（交互组件，和第 1、3 项做成同一个）；
  5. 三个外壳的资格规则对照（image_gen）；
  6. 证件号不能出现的地方（image_gen）。

  实际用的：3 张 image_gen、1 个交互组件，另有三张表格。
  1. 绑定实名的处理顺序、两个账号绑同一个证件、资格检查的调用关系做成一个组件，七条路：没实名问资格、校验位不对、第一次绑定、实名以后问资格、同一个账号再绑、另一个账号绑同一个证件、问草稿；泳道是 Spring MVC、Controller、Service、`ChineseIdNumber`、`RealNameHasher`、资格规则、MySQL、异常处理，右边是库里相关的行和代码这一步手上拿着的东西，在 2.6（交互组件 `widgets/09-real-name-flow.html`，原计划的第 1、3、4 项）；
  2. 普通 SHA-256 能逐个算出来、HMAC 没有密钥算不出来，在 2.2（image_gen，`09-hash-vs-hmac.png`）；
  3. 证件号和密钥经过的地方：请求体、应用内存、MySQL 只存哈希，密钥从环境变量读，响应、日志、代码仓库里都没有，在 2.6（image_gen，`09-key-and-hash.png`，原计划的第 6 项，加上了密钥从哪来）；
  4. `fairdrop.skin` 选外壳、`SkinRegistry` 给三个扩展点各挑一个实现、资格检查接口只问它要资格规则，在 2.7（image_gen，`09-skin-registry.png`，原计划里没有）；
  5. 三个外壳的资格规则对照：没画，2.7 节改成一张三行的表。参考项目只实现了潮玩，演唱会和校园在 `docs/requirements.md` 里是计划中的，画成图容易让人以为三个都有了，表里多一列「参考项目里」写清楚。第四版砍了演唱会、校园的机制以后，这一列从计划中改成了不写。
- **写这一章时记下的事**
  - 章里的请求和输出几乎都是在照读者工程搭的小工程 reader09 上真实跑出来的（dev profile，第 08 章的 reader08 加上这一章正文让读者写的全部内容，只有一个 `application.yml`，pepper 只从环境变量读），只有 2.4 节 predict 里「参考项目上绑一次」那一步是在参考项目上跑的。命令写成读者工程的样子。密钥每次用 `openssl rand -base64 48` 现生成、只放在启动它的那个子 shell 的环境变量里，没有写进任何文件。实际跑的命令、手机号和用户 id 记在 `numbers/09-real-name.md`。
  - 第 02 章让读者摘 `application-dev.yml` 时略掉了 `fairdrop:` 那一段，第 07 章照抄了 `application.yml` 里的 `pepper: ${FAIRDROP_REAL_NAME_PEPPER:}`，所以读者工程里 pepper 只有环境变量这一个来源，和 reader09 一样；2.4 节「不设环境变量起不来」和那个 predict 的答案对读者成立。
  - 章里和截图里没有任何真实密钥：`application-dev.yml` 里那个值没有出现，生成的值只写成 `<上面生成的那一串>`。提交前用那个值在 `course/` 和暂存区里搜过，0 处。
  - 参考项目的 `application-dev.yml` 里写了一个只给本机开发用的 pepper。章里让读者的工程从一开始就从环境变量读（dev 也一样），没有照抄这一行，2.4 节说了参考项目为什么这样写、读者为什么不照抄。参考项目要不要也去掉这个值、改成和读者一样，由作者定。
  - 读者工程和参考项目连的是同一个库、用的不是同一个密钥，所以第 02 章在参考项目上绑过的证件号，在读者工程里还能给另一个账号再绑一次（实测回 200）。2.4 节的 predict 和 4.2 节照实写了。第 02 章 4.8「实名回 409 ID_NUMBER_ALREADY_BOUND」说的是在参考项目上重复绑，不受影响，没有改它。
  - 摘代码时略掉的：`ChineseIdNumber` 的类注释（里面有「这一批没有接」）、`UserController` 里 `RealNameRequest` 的 `@param` 注释（「这一批只检查非空和长度」）、`DropController.eligibility` 的方法注释（「后续「登记洪峰」一章实现」），这三处整段注释直接去掉、没有留 `// ...`，正文用自己的话讲了要点；`DropController` 的公开列表和 `DropListView`、`SkinRegistry` 的 `quotaBucketing()` 和 `fulfillment()` 用 `// ...` 略掉了。`EligibilityPolicy` 的「（后续）」和 `Registrant` 的「后续外壳」照原文摘，正文说那是需求文档里计划中的外壳。`QuotaBucketing`、`FulfillmentMethod` 和潮玩的两个骨架实现注释里也有「这一批」，这一章没摘它们。
  - 「发售和款式的管理」里 `DropQueryService` 略掉的 `requireVisible`，这一章 2.8 节补上了。
  - 结尾原来用一句话说下一章「第一版登记」把登录、实名、登记串起来，没有写成链接（当时第 10 章还没有文件）。第 10 章写好以后，这一段换成了「下一章：[第一版登记](10-first-registration.md)」，和第 07、08 章一样。
  - 「面试会怎么问」第一问里的枚举速度（单线程每秒约 250 万个、一个地区码 100 年约 3650 万个、14 秒左右）是在作者机器上测的，条件记在 `numbers/09-real-name.md`。
- **状态**：已写。

### 10 第一版登记

- **学习目标**
  - 把前面几章串成第一条完整的用户链路：登录、实名、登记、查自己的登记；
  - 判资格、判阶段（登记中才收），然后 INSERT 一行（代码里资格在前、阶段在后，取「现在」紧挨着 INSERT）；
  - 用 `(drop_id, user_id)` 唯一索引做一人一签，重复键转成「已登记」；
  - 受理时间取服务端 `Clock`；
  - 看到这一版的两个现象：每次登记都同步写库、截止看的是各实例本机的时钟。只讲现象，方案留给第 12 章。
- **前置知识**：07、09。
- **对应的代码**：规划时没有。后来做成了第三种确认模式 `ack-mode=SYNC_DB`，在 main 上（`95f7eb7` 到 `90ea519`）：`registration/syncdb/SyncDbRegistrationService.java`、`SyncDbRegistrationController.java`，复用 `registration/Registration.java`、`RegistrationMapper.java`、`RegistrationStatus.java`；测试 `SyncDbRegistrationServiceTest`、`SyncDbAckModeIntegrationTest`。截止判断用应用的 `Clock`，第 12 章改的正是这里。
- **计划的图**
  1. 第一版登记的处理顺序（交互组件，和第 2、3 项做成同一个）；
  2. 同一个人并发登记两次，唯一索引挡住第二次（交互组件，和第 1、3 项做成同一个）；
  3. 从登录到登记的完整链路（交互组件，和第 1、2 项做成同一个）；
  4. 两台实例的时钟差几百毫秒时，截止点不一样（时间轴，image_gen）；
  5. 洪峰时每个请求都要等一次 INSERT（image_gen）。

  实际用的：3 张 image_gen、1 个交互组件，另有两张表格。
  1. 处理顺序、同一个人并发登记、完整链路做成一个组件，七条路：没实名就登记、第一次登记、查我的登记、同一个人再登记、换款式再登记、同一个人同时登记（10 个里取两个看）、截止以后登记；泳道是 Spring MVC、Controller、Service、发售和款式、用户和资格规则、Clock、MySQL、异常处理，右边是库里相关的行和代码这一步手上拿着的「现在」、库里那一行，在 2.8（交互组件 `widgets/10-registration-flow.html`，原计划的第 1、2、3 项）；
  2. 截止前不到 1 毫秒的受理时间，不截到毫秒就存会四舍五入成正好截止，在 2.4（image_gen，`10-truncate-millis.png`，原计划里没有）；
  3. 每个登记在自己的请求线程里写一次库，所有 INSERT 落在同一个 MySQL 上，在 2.10（image_gen，`10-sync-write.png`，原计划的第 5 项，图里没有任何数字）；
  4. 同一条登记，应用的时钟说截止前受理、MySQL 的时钟说截止后写进库，两个时钟差 91 到 96 毫秒，在 2.10（image_gen，`10-clock-gap.png`）。原计划的第 4 项是两台实例的时钟差几百毫秒，没有照画：一是「几百毫秒」没有实测，二是两台实例各用各的时钟、截止点不止一个，「架构设计」已经有图 `05-two-clocks`，正文指过去；这里画的是这一章真实跑出来的应用和 MySQL 两个时钟。
- **写这一章时记下的事**
  - 章里的请求和输出几乎都是在照读者工程搭的小工程 reader10 上真实跑出来的（第 09 章的 reader09 加上这一章正文让读者写的全部内容），参考项目用 `SYNC_DB` 起在 18082 上把同样的请求跑了一遍，结果一样。实际跑的命令、手机号、用户 id 和发售记在 `numbers/10-first-registration.md`。
  - 处理顺序照代码写：资格在前、判登记期在后（`eligibility_isCheckedBeforeThePhase` 测的就是这个），没实名的人在截止以后来登记，回 403。上面「学习目标」原来写的是「判阶段、判资格」，按代码改了顺序。2.3 节的 predict 讲的就是这一点。
  - 读者的工程只写同步写库这一个 Controller，不写 `@Conditional(AckModeConditions.SyncDb.class)` 那一行和对应的 `import`，也不写 `ack-mode` 配置；2.8 节照原文摘了参考项目 `application.yml` 的那几行，说明参考项目有三种模式、这一行是做什么的、读者为什么不用写，另外两种一句话带过，指到第 12 章。写第 12 章的人没有让读者加 `RegistrationController` 或 `@Conditional`，这里不会和第 12 章冲突；第 12 章要是以后让读者在自己的工程里同时留着两种登记，到时候再补这一行。
  - `BizException.forbidden` 前几章没让读者加（资格检查接口是把结果放在响应体里回的），2.3 节补上了。
  - 第二个现象「截止看的是各实例本机的时钟」：参考项目的 `ClockConfig` 是 `Clock.system(...)`，没有可以拨快拨慢的配置，不改代码起不了两个时钟不一样的实例。章里用了两样真实跑出来的东西：一是截止演示里应用和 Colima 虚拟机里的 MySQL 两个时钟差 91 到 96 毫秒（机器和办法写在正文和 `numbers/` 里），收下的最后三条按应用的时钟在截止前、按 MySQL 的时钟在截止后；二是参考项目里两个 `Clock.fixed` 的用例，当成两台实例来读，差 1 毫秒判的结果就不一样。没有写「要是换成一个时钟」这类方案。
  - 不写压测数字：截止演示只贴了收下的最后三条，没写收下了几个、每个用了多久；日志去掉了时间；测试输出去掉了耗时。`accepted_at` 和 `created_at` 差将近 100 毫秒，正文按两个时钟的差来解释，给了上下限的算法。
  - 摘代码时略掉的：`Registration` 的 getter 和 setter；`RegistrationMapper` 里第 12 章用的 `insertIgnoringDuplicates`、`countByDrop`、`existsByDrop`、`findAllByDrop`；`SyncDbRegistrationService` 在 2.3 节先略掉 `alreadyRegistered` 和 `findMine`，2.6、2.7 节补上；`SyncDbRegistrationController` 的类注释和 `@Conditional` 那一行直接去掉、没有留 `// ...`，2.8 节用自己的话讲了；`application.yml` 用 `# ...` 略掉了 `fairdrop:` 下别的配置和 `registration:` 上面那行注释（「第 3 章：登记洪峰与截止对账」，章号是旧的）；测试类略掉了另外 9 个用例和几个小工具方法。所有代码块都省掉了 `package` 和 `import`。
  - 写这一章时发现别的章有两处说法对不上，当时没改、报告里提了，后来都改了：第 04 章 2.6 节原来读起来像建议先查后插，现在写的是不先查、撞了唯一索引再查；第 12 章开头原来说同步写库的模式不存在、没有测过，现在写的是有 `SYNC_DB`、没有压过。
  - 结尾用一句话说下一章「压测」，没有写成链接（第 11 章还没有文件）。第 11 章写好以后，把这一句换成「下一章：[压测](11-load-testing.md)」。
- **状态**：已写。

### 11 压测

- **学习目标**
  - QPS、延迟分位数（P50、P95、P99）、并发数、错误率各是什么；
  - 准备压测数据：批量的已实名用户和 token，bench profile 用单独的库、Redis db 和队列；
  - 冒烟、预热、主轮各做什么；
  - 看 CPU：机器先满了，数字只能拿来比方案，不能当容量；
  - 交替跑、至少 3 次；结果存成文件、写清条件；
  - 改之前和改之后怎么比。
- **前置知识**：10（压测对象）、02。
- **对应的代码**：部分。
  - 已有：`bench/LoadGen.java`、`lib.sh`、`load.sh`、`prepare.sh`、`app.sh`、`run-load-suite.sh`、`summarize.py`、`failover_windows.py`；`bench/BenchController.java`、`BenchSeeder.java`、`BenchProperties.java`、`auth/BenchTokenIssuer.java`、`application-bench.yml`；结果在 `bench/results/`；`bench/REPORT.md` 第 1 到 3 节是测试环境和方法。
  - 要测：第 10 章的同步登记，条件和第 12 章一样（10 万个不同用户，并发 50、200、500，两种实现交替跑，每种至少 3 次）。脚本现在按 `ack-mode` 跑，加一个模式值可能就够，实现时核对。
  - 现有可以引用的数字：第 12 章两种模式的压测、不切主时的背靠背 A/B（都在 `docs/benchmark.md`「压测和切主演练的结果」）。
- **计划的图**
  1. 压测拓扑：压测客户端和应用在宿主机，中间件在虚拟机（image_gen）；
  2. 一轮压测的阶段：准备、冒烟、预热、主轮、截止后对账（交互组件）；
  3. 并发 50、200、500 时 QPS 和 P99 的变化，CPU 满了以后 QPS 不涨（matplotlib）；
  4. 延迟分布上的 P50 和 P99（matplotlib）；
  5. 交替跑的 ABAB 和连着跑的 AABB 对照（image_gen）；
  6. 背靠背 A/B 的波动：同一个修复前的 jar 两次跑出 1267 和 359 QPS，修复后的是 1028 和 1147，条件写全（matplotlib）。
- **状态**：待写。

### 12 登记洪峰与截止对账

- **学习目标**
  - 确认点：返回「登记成功」之前，登记至少要落到哪里；四种做法的取舍；
  - `register.lua`：用 Redis 的 `TIME` 判窗口，`SETBIT` 去重，记首次受理，一个原子操作；
  - publisher confirm、`mandatory`，以及被退回的消息 broker 也回 ack；
  - 202 是什么意思，前端拿到 202 之后怎么办；
  - 发送挪出请求线程：有界线程池、从受理那一刻算的截止时刻、连接被阻塞时直接 202；
  - 消费端：一批一条多行 INSERT、提交之后才 ack、数据类错误和库整体写不进去分开处理、死信；
  - 截止判定、静置期、开抽前检查；
  - 切主演练：为什么要先断开复制链路，对照组丢了多少；
  - 切主丢了去重位之后换款式的问题，核对模式和它的代价；
  - 异步请求里 `ThreadLocal` 的清理（第 08 章留下的那一段）。
- **前置知识**：10、11；08。
- **对应的代码**：已有。`lua/register.lua`、`verify_leave.lua`、`warm_window.lua`；`registration/` 下的 `RegistrationService`、`RegistrationGate`、`RegistrationKeys`、`RegistrationWindowWarmer`、`RegistrationVerifyRecovery`、`RegistrationWriter`、`RegistrationProperties`、`AckMode`、`RegistrationMessage`；`registration/broker/` 全部；`registration/stream/StreamRegistrationConsumer.java`；`registration/readiness/` 全部；配置 `application.yml` 的 `fairdrop.registration`；测试见 `docs/testing.md`「测试怎么模拟故障」；压测和演练见 `bench/`。
- **重写时要改的地方**（底稿 `course/03-registration.md`）：
  - 开头的元信息（「这是这门课真正新写的第一章」「这一章我要讲清楚一件事」）去掉，直接从登记的场景写起；
  - 代码片段不标行号，只写文件路径；「下文的代码片段都是从仓库里原样摘的」这类话去掉；
  - 「附：本章的【实测】清单」「附：本章数字的出处」挪到 `course/notes/numbers/12-registration.md`；
  - 演唱会外壳那条带【实测】的简历挪出了第 12 章，草稿暂存在 `numbers/12-registration.md`。第四版不写演唱会外壳的机制，这条简历用不上了，草稿留着，第 24 章写的时候先看一眼再定；
  - 数字照抄 `docs/benchmark.md` 和 `bench/results`，带条件、不带日期；
  - 标题照 style.md 3.2 用「一、」到「六、」编号，正文只有一个 H1；
  - 章里的「第 2 章」「第 3 章」按新编号改，引用别的章用链接；
  - 加粗照 style.md「加粗」：每个小节开头的结论句加粗，别处的整句加粗改掉，新词不加粗。
- **和第 13 章的关系**：现在每次登记按主键查 3 次库（发售、款式、用户），这一章照实写。第 13 章是备选，缓存真的进了 main，再回来改登记读发售和款式那一段。
- **和第 07 章的关系**：发布和改发售时间之后要调 `RegistrationGate.warm`，第 07 章没讲，在这一章讲窗口预热时补上。
- **计划的图**：按章里实际用的写，一共 5 张 image_gen、2 张 matplotlib 和 2 个交互组件（做法见 [figures.md](figures.md)）；改成网站格式时，原来的 8 张 Mermaid 都删了。
  1. 主从异步复制和切主丢写入（image_gen，`12-replication.png`），在 1.2 问题1，换掉原来第 1 张 sequence；
  2. 四种确认点排在一条轴上（image_gen，`12-confirm-point.png`），在 2.2，计划外加的；
  3. 一次登记里请求线程、发送线程池和确认回调怎么交接（image_gen，`12-architecture.png`），原来在 2.3，加了整体架构图以后挪到 3.3；
  3a. 整体架构：八个部件、九根带编号的箭头加一根异步复制（image_gen，`12-overview.png`），在 2.3，五、总结指回它。prompt 在 `figures/prompts/12.yaml`；
  4. 组件 `widgets/12-registration-flow.html`：一次登记走哪条路，正常、确认超时、去重位在库里没行、换款式 409、核对模式五条路，在 2.3，换掉原来第 2 张 sequence；
  5. 开抽前检查的五条和截止后的时间线（image_gen，`12-draw-ready.png`），在 3.6，换掉原来第 5 张 sequence；
  6. 组件 `widgets/12-failover-drill.html`：三次切主演练两种模式并排回放，数据由 `course/figures/src/drill_data.py` 从 `bench/results` 生成，在 4.3；
  7. 主压测三档并发的 QPS 和 P99（`12-bench.png`），在 4.2；并发 200 的四组对比（`12-c200-compare.png`），也在 4.2；两张都由 `course/figures/src/bench_charts.py` 画；
  8. `register.lua` 的分支、消费端处理一批、切主以后换款式、核对模式的进入和退出、Toxiproxy 的两个代理，原来是第 3、4、6、7、8 张 Mermaid，改成了表格或者按顺序排的列表。
- **重写时的取舍**
  - 并发 200 的代价：style.md 第 8、9 节的例子写的是「吞吐低 21.4%、P99 多 123.4ms」，那是主压测里只跑了一次的数。演练主轮同样是 10 万人、并发 200，两种模式交替各 3 次，按序号配对是低 12.6%、15.8%、15.8%，P99 多 42.3、47.0、50.6ms。章里四组一起写，结论和简历用范围「吞吐低 12.6%–21.4%、P99 多 42.3–123.4ms」，不单挑哪个数。style.md 的那两个例子按这个口径改，归 style.md 的维护者。
  - 核对模式压在一节（3.7「切主以后换款式：核对模式」）、一段演练结果和一道追问里，不占章的主线。
- **状态**：已写。基线见 [pins.md](pins.md)，数字出处见 `numbers/12-registration.md`。

### 13 发售页缓存

- **学习目标**
  - 开售那一刻所有人刷新同一个发售详情，库扛的是什么；
  - Cache Aside 的读和写；
  - 穿透（空值、布隆过滤器）、击穿（互斥锁、逻辑过期）、雪崩（过期时间加随机）；
  - 本地缓存加 Redis 两级，多实例时本地缓存怎么失效；
  - 未命中时回源重建，不返回 null（原版点评改一次商户详情就显示「店铺不存在」的问题）；
  - 改发售之后让缓存失效；
  - 用第 11 章的方法量出前后差别。
- **前置知识**：07（发售和款式的管理）、11、12。
- **对应的代码**：没有。第四版里是备选模块 cache，做了才写这一章。现在 `drop/DropQueryService.java` 直接查库，`registration/RegistrationService.java` 每次登记查发售、款式、用户。要实现：用户端的发售详情接口（`GET /api/drops/{id}`，带款式，第 07 章没做）、它的 Redis 缓存和重建策略、本地缓存层和失效通知、登记链路读发售和款式走缓存、管理端发布或取消之后删缓存、前后压测。draw-core 自建了 `drop/DropChangeNotifier`，公布结果时发一个 Spring 事件，缓存以后监听它（第四版 D1）；旧的 `cache.md` 写在 draw-core 之前，开工前要按 draw-core 合并后的代码改。底稿参考作者以前的多级缓存一章（只学结构）。
- **计划的图**
  1. 开售瞬间的请求曲线（image_gen）；
  2. Cache Aside 的读写时序（交互组件，和第 4、5 项做成同一个）；
  3. 穿透、击穿、雪崩各打到哪一层（image_gen）；
  4. 逻辑过期：先返回旧值，异步重建（交互组件，和第 2、5 项做成同一个）；
  5. 两级缓存的查找顺序（交互组件，和第 2、4 项做成同一个）；
  6. 多实例时本地缓存不一致和失效广播（image_gen）；
  7. 前后压测对比（matplotlib，测完再画）。
- **状态**：备选。

### 14 可复算抽签

- **学习目标**
  - 发布时就定死用 drand 的哪一轮公开随机数，轮次写进配置哈希；
  - 截止后、那一轮随机数产生之前冻结名单，公布名单的哈希；
  - 用那一轮随机数做 HMAC-SHA256 的密钥，给每条登记算分数，按款式取前 K 名中签，其余按分数排成候补；
  - 任何人能用公开数据复算出同一份中签名单：公示文件附一个只依赖 Python 标准库的复算脚本；
  - 它能证明什么（平台事后没改名单、没改种子），不能证明什么（名单里都是真人，这一点靠实名和第 20 章的线索关联）；
  - `QuotaBucketing` 第一次用上：潮玩按款式分桶，K 是款式的名额；
  - 抽签的状态机：每一步都是带当前状态的条件更新，多实例靠认领租约，抽签任务重复触发也不会重抽；
  - 10 万条登记从拿到随机数到公布用了多久。
- **前置知识**：12（开抽前检查）、04。
- **对应的代码**：没有。第四版分三个模块：draw-core（表、状态机、轮次承诺、打分、公示文件、复算脚本，审查中）、draw-api（drand 接入、`/draw/me`、我的登记加抽签字段、`verify_draw.py --online`）、draw-web（前端，Claude 做）。draw-core 合并以后马上做 draw-layering（第四版 D14）：只调跨模块的部分，不改行为，用 drop 定义的扩展点 `PublishHook` 打断 drop 对 draw 的依赖，`RegistrationCursor` 挪进 registration；draw 内部的分层和 D13 一起做。draw-api、payment、ai-rule 等它合了再开工。已有的相关部分：`registration/readiness/`（开抽前检查）、`skin/QuotaBucketing.java`（骨架，draw-core 给它加 `quotaOf`）、`fd_drop` 的 `draw_at` 和 DRAWN 状态。桶只按款式分，REG-6（款式 × 门店）不做；pickup 做的话，中签以后预约提货时再选门店，登记时不选。简历第 2 条的【x】秒要等统一压测。
- **计划的图**
  1. 时间线：发布时定轮次、截止、冻结名单、公布哈希、随机数产生、抽签、公布结果（image_gen）；
  2. 打分、排序、取前 K（image_gen）；
  3. 按桶各自抽（image_gen）；
  4. 复算：用公开数据得到同一份名单（交互组件，和第 7 项做成同一个）；
  5. 平台能动手脚的地方和堵法（image_gen）；
  6. 抽签相关的表（Mermaid erDiagram）；
  7. 抽签任务的幂等（交互组件，和第 4 项做成同一个）。
- **状态**：待写。

### 15 中签支付与递补

- **学习目标**
  - 中签名额和订单的状态机：订单状态只用带当前状态和到期条件的 UPDATE 推进；
  - 付款窗口和超时关单；
  - 支付回调按渠道流水号去重，同一个回调来十次只入账一次；
  - 回调和关单同时到达时怎么不出错（条件更新）；
  - 关单之后钱才到账：自动退款；
  - 关单和递补事件在同一个本地事务里写进消息表（Outbox）；
  - 递补给下一位，按（名额, 轮次）唯一索引幂等，同一个名额不递补两次；
  - 放弃中签也走递补，和超时关单一样，候补优先（第四版 D9）；
  - 订单号：外人从订单号推不出顺序和单量（原来第 18 章分布式 ID 留下来的部分）；
  - 到期边界演练和 7 项对账检查。
- **前置知识**：14。
- **对应的代码**：没有。第四版的 payment 模块，依赖 draw-core 和 draw-layering，合并了旧的 ids、payment-core、backfill，说明待写，旧的 `ids.md`、`payment-core.md`、`backfill.md` 作废，不要从里面取机制。已有 `fd_drop.payment_window_minutes`。`fd_drop_sku.price_cents` 归 payment，往配置快照里加价格也由它做（第四版 D12）。简历第 3 条：【3】次到期边界演练，7 项对账检查违例都是【0】，要等统一压测。
- **计划的图**
  1. 订单状态机（交互组件，和第 3、4 项做成同一个）；
  2. 付款、超时、递补的时间线（image_gen）；
  3. 回调和关单同时到（交互组件，和第 1、4 项做成同一个）；
  4. 关单后到账，自动退款（交互组件，和第 1、3 项做成同一个）；
  5. 递补顺位和名额总数不变（image_gen）；
  6. 关单、递补事件和订单在同一个事务里写进消息表（image_gen）；
  7. 7 项对账检查（image_gen）。
- **状态**：待写。

### 16 先到先得与写热点

- **学习目标**
  - 先到先得的名额从哪来：补货的名额，以及递补截止或候补用完以后剩下的名额（第四版 D9）；
  - 原版秒杀的做法：Redis 加 Lua 预扣库存、一人一单、MQ 异步下单；
  - 同一个 Lua 判开售、一人一单并扣名额，不超卖、不重复下单；
  - 下单消息经 broker 确认才回抢到了（接第 12 章的确认点）；
  - 用户抢到了，马上去查订单：落库之前按 Redis 里的预留显示生成中；
  - 对账任务按订单补偿名额；
  - 爆款名额只有一个 key 时的写热点，名额分桶，桶空时跨桶调拨；
  - 主轮中 `kill -9` 应用，守恒差和提示抢到却没订单的人数。
- **前置知识**：12、15。
- **对应的代码**：没有。第四版的 fcfs 模块，依赖 payment，说明待写，旧的 `fcfs.md` 不要照着做。可以复用第 12 章的确认点和消费端、第 15 章的订单和递补。要实现：补货和递补剩下的名额开放先到先得、扣减脚本、分桶和跨桶调拨、下单消息和订单落库、我的订单的读路径、对账补偿、kill 演练。简历第 4 条的两个【0】要等统一压测。底稿参考作者以前的秒杀可靠性一章（只学结构）。
- **计划的图**
  1. 原版秒杀的链路（交互组件，和第 3、5 项做成同一个）；
  2. 扣了名额、消息没发出去（image_gen）；
  3. 抢到了却查不到订单（交互组件，和第 1、5 项做成同一个）；
  4. 单 key 写热点和分桶（image_gen）；
  5. 某个桶空了，从别的桶调拨（交互组件，和第 1、3 项做成同一个）；
  6. kill 演练的对账结果（matplotlib，测完再画）。
- **状态**：待写。

### 17 提货预约与核销

- **学习目标**
  - 附近门店：Redis GEO，`fd_store` 的经纬度范围就是照 GEO 定的；
  - 提货名额按「门店 × 日期 × 时段」管；
  - 预约和改约原子完成；
  - 核销码只能用一次，不能被枚举出来；
  - 防重放：多台终端同时扫同一张码，只核销一次；
  - 核销接口的限流：原来第 19 章的限流不写了，核销用到的这一份写成这一章里的一节（第四版 D6）；
  - 到了时段没来提的，名额回收；
  - `FulfillmentMethod` 第一次用上；店员角色。
- **前置知识**：06（门店）、15。
- **对应的代码**：没有。第四版里是备选模块 pickup，依赖 payment，做了才写这一章；旧的 `pickup.md` 不要照着做。已有 `store/`（门店和经纬度）、`skin/FulfillmentMethod.java`、`skin/trendytoy/TrendyToyFulfillmentMethod.java`（骨架）。要实现：门店写进 GEO、时段名额、预约和改约、核销码的生成和核销接口、防重放、核销用的限流、店员角色、爽约回收、测试。pickup 做了以后，给第 21 章的客服加改提货门店和时段两个工具（第四版 D8）。
- **计划的图**
  1. 用 GEO 查附近门店（image_gen）；
  2. 门店 × 日期 × 时段的名额格子（image_gen）；
  3. 改约：先占新时段再放旧时段，一次完成（交互组件，和第 4 项做成同一个）；
  4. 核销码的状态：生成、展示、核销、作废，两台终端同时扫（交互组件，和第 3 项做成同一个）；
  5. 码空间和枚举（image_gen）；
  6. 爽约回收的时间线（image_gen）。
- **状态**：备选。

### 18 AI：大模型调用网关

- **学习目标**
  - 业务里三处调模型（规则检查、黄牛帖识别、客服），为什么统一走一个网关；
  - 按功能限并发和每日预算，预算用条件更新预留；
  - 超时、重试、熔断，失败时返回明确的状态，由调用方降级到规则或人审；
  - 结构化输出按 JSON Schema 校验；
  - 每次调用留记录：提示词版本、耗时、token 和成本；
  - 提示词按版本管理，改版先在冻结的评测集上对比；评测集分 dev 和 frozen；
  - API key 只从环境变量读，不进文件和日志。
- **前置知识**：05（为什么要中间件、配置怎么读）、11（数字怎么测、怎么写条件）。
- **对应的代码**：没有。第四版的 ai-gateway 模块，说明在 `docs/handoff/build/ai-gateway.md`。要实现：`com.fairdrop.ai` 包（两层接口、DeepSeek 客户端、提示词和 Schema 注册表、预算、熔断、调用记录、清理任务），表 `fd_ai_call`、`fd_ai_budget`。三套评测集的共同约定在它第 15 节。构建阶段的测试一律用桩，不调真模型。
- **计划的图**
  1. 三个调用方、一个网关、模型（image_gen）；
  2. 一次调用怎么走：登记、熔断、预算、请求、校验、结账（交互组件）；
  3. 熔断的三个状态（image_gen）；
  4. 提示词改版在冻结评测集上对比（image_gen）。
- **状态**：待写。

### 19 AI：发售规则一致性检查

- **学习目标**
  - 发布前用模型从运营写的公告里抽出时间、款式、数量、价格和付款时限，得到结构化数据；
  - 和后台配置逐项比对，对不上不能直接发布，模型不可用也不能直接发布；
  - 配置里还没有价格时这一项怎么标（第四版 D12）；
  - 通过校验的配置哈希写进抽签承诺（接第 14 章）；
  - 输出不合 Schema 时怎么办（接第 18 章）；
  - 评测：在一套公告评测集上算不一致公告的拦截率和一致公告的误拦率。
- **前置知识**：07、14、18。
- **对应的代码**：没有。第四版的 ai-rule 模块，依赖 ai-gateway、draw-core 和 draw-layering，说明在 `docs/handoff/build/ai-rule.md`。要实现：抽取的提示词和 Schema、比对规则、接进发布流程（发布门槛用 drop 定义的扩展点 `PublishHook`）、配置哈希进抽签承诺、评测脚本和公告评测集。简历第 5 条的【120】条、【d】%、【e】% 要等统一压测。
- **计划的图**
  1. 公告和配置不一致的例子（image_gen）；
  2. 抽取、校验、比对、放行或拦截（交互组件，和第 4 项做成同一个）；
  3. 配置哈希进入抽签承诺（image_gen）；
  4. 输出不合法、模型不可用时的处理（交互组件，和第 2 项做成同一个）；
  5. 评测结果（matplotlib）。
- **状态**：待写。

### 20 AI：黄牛帖识别与线索关联

- **学习目标**
  - 晒单和评论里的代抽引流帖经 RabbitMQ 异步审核，开售时段和主链路隔离，审核慢了不影响登记；
  - 规则先把变体字、谐音、数字写法归一化再粗筛，模型识别规则漏掉的；
  - 超时降级为关键词匹配，拿不准的转人审，人审结果回流到评测集；
  - 线索关联：从黄牛帖里还原变体的联系方式，和登记的手机号比对；
  - 命中的账号在冻结名单前进人工复核：开抽前检查加一条，还有没复核完的线索就不开抽；复核剔除的原因记 `SCALPER_LEAD`，剔除名单的哈希写进抽签承诺；复核拖延时抽签顺延（第四版 D7）；
  - 评测：同一套帖子测试集上，只用规则和规则加模型的召回、正常帖的误伤。
- **前置知识**：12（MQ 的用法、开抽前检查）、14（冻结名单、剔除名单）、18。
- **对应的代码**：没有。第四版的 ai-moderation 模块，合并了旧的 ai-post 和线索关联，依赖 ai-gateway、draw-core 和 draw-layering，说明待写，旧的 `ai-post.md` 作废。要实现：帖子数据、归一化和规则、经网关调模型、审核队列、人审接口、线索还原和比对、开抽前检查的那一条（用 registration 定义的扩展点加）、评测脚本和帖子数据集。简历第 6 条的【350】条和【a】【b】【c】要等统一压测。
- **计划的图**
  1. 帖子、规则、模型、结果或人审（交互组件，和第 3 项做成同一个）；
  2. 审核和主链路隔离（image_gen）；
  3. 超时降级的分支（交互组件，和第 1 项做成同一个）；
  4. 从帖子里的联系方式到冻结名单前的复核（image_gen）；
  5. 只用规则和规则加模型的对比（matplotlib）。
- **状态**：待写。

### 21 AI：粉丝客服 Agent

- **学习目标**
  - 粉丝问开售时间、抽签规则、付款时限、门店库存，也能查登记和中签、放弃中签、进候补；
  - 在 DeepSeek Harness 上二次开发：TypeScript 插件，会话存 MySQL，每个会话的步数和 token 预算，模型调用的成本审计；
  - Spring Boot 侧把操作做成 MCP 工具服务；
  - 只能操作本人的登记和订单，放弃中签走第 15 章递补的同一套流程；
  - 写操作带幂等键，要粉丝在页面上确认；
  - 评测：答对率、该办的操作办对的比例、越权和绕过抽签的请求拦下的比例、每次对话的平均成本和耗时。
- **前置知识**：08（登录，本人是谁）、15（放弃中签和递补）、18。
- **对应的代码**：没有。第四版的 ai-cs 模块，依赖 ai-gateway 和 payment，说明待写。第四版 D15 定了写说明前先做两个试验：一是把 dsh 的 provider base-url 指到本地的 OpenAI 兼容桩，看能不能指过来、是不是一定要流式、请求里带什么；二是 MySQL 会话存储的写互斥，两种做法各写一个最小实现，两个进程抢同一个会话。进程池、按用户隔离、前端确认，以及会话日志存粉丝原文和需求文档 5.5 的冲突，在 ai-cs 的说明里定。方案 A：dsh 0.2.2-rc.5，provider 用 deepseek-official，base-url 指向 Spring Boot 的内部接口。集成试验在 `spikes/dsh/`（PR #8）。第一版不做改提货门店和时段，pickup 做了再加（第四版 D8）。简历第 7 条的【200】条和【p】到【t】要等统一压测。
- **计划的图**
  1. 粉丝、Harness、MCP 工具服务、网关、模型（image_gen）；
  2. 一次对话：提问、调工具、确认写操作、回答（交互组件）；
  3. 越权和绕过抽签的请求怎么被拦下（交互组件，和第 2 项做成同一个）；
  4. 每个会话的步数和 token 预算（image_gen）；
  5. 评测结果（matplotlib）。
- **状态**：待写。

### 22 场景包装：博物馆

- **学习目标**：待定。第四版第一节：讲怎么把潮玩的代码包装成这个场景，给一个包装仓库；现在不设计，也不在核心代码里为它加机制。
- **前置知识**：待定，至少要读完第三部分。
- **对应的代码**：没有。包装仓库还没建。作者说过这一章用 Rijksmuseum 按 CC0 开放的数据做演示站，演示站要标明是非官方演示、与该馆无关。
- **计划的图**：待定。
- **状态**：待定，先后由作者定。

### 23 场景包装：马拉松

- **学习目标**：待定。讲怎么把潮玩的代码包装成马拉松这个场景，给一个包装仓库；现在不设计，也不在核心代码里为它加机制。
- **前置知识**：待定，至少要读完第三部分。
- **对应的代码**：没有。包装仓库还没建。
- **计划的图**：待定。
- **状态**：待定，先后由作者定。

### 24 场景包装：演唱会

- **学习目标**：待定。讲怎么把潮玩的代码包装成演唱会这个场景，给一个包装仓库；不再新写原来第 22 章那套机制（同行人、按组抽签、电子票）。
- **前置知识**：待定，至少要读完第三部分。
- **对应的代码**：没有。包装仓库还没建。原来的 concert-core、concert-fulfil 砍了。旧稿 03 第五节里演唱会那条简历存在 `numbers/12-registration.md`，数字都是按演唱会外壳的机制写的【实测】，包装章用不上，写这一章时先看一眼再定。
- **计划的图**：待定。
- **状态**：待定，先后由作者定。

### 25 场景包装：选课

- **学习目标**：待定。讲怎么把潮玩的代码包装成选课这个场景，给一个包装仓库；现在不设计，也不在核心代码里为它加机制。原来第 23 章校园外壳那套机制（学号认证、院系配额和二次抽取、签到降权）不再新写。
- **前置知识**：待定，至少要读完第三部分。
- **对应的代码**：没有。包装仓库还没建。原来的 campus-core、campus-checkin 砍了。
- **计划的图**：待定。
- **状态**：待定，先后由作者定。

### 26 找一个真实用户上线

- **学习目标**：待定。作者 11-30 说过要在课程里加一条路：找一个真实用户上线一次，比如校史馆参观预约、社团面试时段、讲座抢票。
- **前置知识**：待定。
- **对应的代码**：没有。
- **计划的图**：待定。
- **状态**：待定，要不要写、排在哪由作者定。

### 27 简历怎么写

- **学习目标**
  - 项目描述怎么写；每条职责写成「背景、难点、方案、效果」；
  - 数字写自己测的，并且答得出条件；
  - 潮玩一份完整的简历，对照第四版简历的 7 条；包装成第四部分的场景时，哪些字跟着换；
  - 两份简历放在一起，撞车到什么程度；
  - 不写什么：上线、日活、用户数。照第 26 章真找了用户上线的怎么写，等那一章定了再补。
- **前置知识**：第三部分各章。
- **对应的代码**：不涉及。材料来自各进阶章的「简历怎么写」、代码第四版计划第二节的简历、`legacy/00-overview.md` 的「关于数字」「能不撞车到什么程度」、作者以前的简历参考（只学结构）。
- **计划的图**
  1. 一条简历的结构（image_gen）；
  2. 同一条简历在潮玩和一个包装场景里的写法（image_gen）；
  3. 数字从压测结果到简历的路径（image_gen）；
  4. 两份简历逐条对比（image_gen）；
  5. 面试官从一条简历往下追问的路径（交互组件）。
- **状态**：待写。

### 28 项目话术和自我介绍

- **学习目标**
  - 30 秒讲清业务：说明是参考真实机制的学习项目、两句业务、三个难点；
  - 1 分钟和 3 分钟的版本；
  - 「这是不是你自己想的」怎么答；
  - 自我介绍里怎么带出项目；包装成别的场景时换掉哪几句。
- **前置知识**：01、03；第三部分至少读过 12、14、15。
- **对应的代码**：不涉及。底稿 `legacy/00-overview.md` 第三节「30 秒讲清业务」。
- **计划的图**
  1. 开场白的结构（image_gen）；
  2. 开场之后面试官最常走的三条路（交互组件）；
  3. 30 秒、1 分钟、3 分钟各讲什么（image_gen）；
  4. 包装成别的场景时换掉的部分（image_gen）；
  5. 自我介绍的顺序（image_gen）。
- **状态**：待写。

### 29 高频追问

- **学习目标**
  - 按主题过一遍追问：Redis（缓存、Lua、主从复制、BitMap）、MQ（确认、幂等、死信）、MySQL（索引、事务、唯一约束）、并发（超卖、竞态、条件更新）、公平和对账、大模型（网关、评测集、Agent 越权）；
  - 每道题的答案落回项目里的某一段代码、某一个数字；
  - 没做的、没测的怎么说：分库分表、限流这门课没做，被问到怎么答。
- **前置知识**：第三部分各章。
- **对应的代码**：不涉及。材料来自各章的「面试会怎么问」「面试追问」。
- **计划的图**
  1. 从一条简历往下五层的追问链（交互组件）；
  2. 知识点和章的对照（image_gen）；
  3. 一道题的回答结构：结论、原因、项目里的证据、没做的部分（image_gen）；
  4. 常被问倒的地方和对应的章（image_gen）；
  5. Redis 主从异步复制丢写入（image_gen，可以复用第 12 章的图）。
- **状态**：待写。
