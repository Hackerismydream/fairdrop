# ai-rule 给课程的改动

## 表

迁移 `0007-ai-rule.sql` 新增三张表，已有库运行 `make db-migrate`。公告以 (drop_id, version) 定位，标题和正文创建后不可改。校验以 (announcement_id, attempt) 定位，单独留存规范配置快照、网关调用编号和逐项结果。每次校验最多一条放行记录。生成列唯一索引分别限制同场已发布版本、同版并行校验。人工确认的管理员必须异于申请人。

## 接口和行为

- 管理端在 `/api/admin/drops/{dropId}/announcements` 下新建和读取版本，提交同步校验，查看校验历史，申请和确认放行。`GET /api/admin/drops/{dropId}/publish-gate` 可预览发布能否通过。
- 校验在两个短事务之间调用网关。首个事务锁发售、提交 RUNNING 和快照。结果写回时重新锁发售并校验该次仍为 RUNNING。超过 90 秒的旧校验可由下一次请求接管。
- 生产默认要求最新版本有 DONE 校验且哈希仍相同。CONSISTENT 可直接发布。其余结论需要本次校验的两人放行。开启可选门槛时，满足条件的公告仍会锚定。
- `GET /api/drops/{dropId}/announcement` 展示发布时锚定的结论、原因和字段，模型与提示词版本从调用记录读取。公示文件把原文放在顶层 announcement，登记期间即可离线核对。
- dev 增加第二位演示管理员，手机号由 fairdrop.dev.second-admin-phone 配置。bench profile 增加公告评测入口。dev/frozen 分别有 30 和 120 条，窗口的 ai 块在网关演练后编排公告评测，真模型统一窗口由协调人运行。

## 课程

第 07 章继续演示无 key 创建草稿和发布，dev 的 fairdrop.announcement.required 为 false。第 14 章的链顺序可从同场第 0 轮公告锚定行讲到第 1 轮名单承诺，公示文件直接给出 anchor 和可选 overrideRecord 的规范原文。完整链被重写的核对仍需要旧存档。第 21 章讲字段引文、网关失败、配置变更和两人放行，演示中区分桩流水线与真模型评测。新发布的 v2 快照固定每款价格，含零元。历史 v1 快照没有该字段，仍显示 NOT_CONFIGURED。

## 用到的模式

| 模式 | 类 | 原因 |
|---|---|---|
| 策略 | FieldRule、TimeFieldRule、IntFieldRule、SkuRule、VerdictPolicy | 时间补年、整数和款式匹配各有独立规则。正式校验和评测复用同一个判定入口 |
| 适配器 | RuleConfigTranslator | 把 draw 的快照投影为本模块的 RuleConfig，评测可直接提供同型配置 |
| 扩展点 | PublishGateService 实现 PublishHook，AnnouncementPublicationSection 实现 PublicationSection | 发布钩子可在事务内否决发布或追加锚定行。draw 收集公示字段，不依赖公告模块 |
| 状态迁移 | Announcement.Status、AnnouncementCheck.Status、AnnouncementOverride.Status，SqlAnnouncementRepository | 枚举定义允许的前后状态，仓储条件更新使迟到结果和重复确认失效 |

## 测试和提交

`b89f4a4` 实现发布、校验和锚定。`8bf2bca` 增加评测入口和冻结集。`ab0cde2` 补可选门槛和公开字段回归，`b864154` 按生产规则重放标注并核对全部注入项。

开工基线 `87a77fc` 的后端 327 项、前端 60 项通过。同步登记超时和前端登记重试改动后，`make test` 374 项通过，失败、错误和跳过均为 0，用时 4 分 08 秒。迁移校验覆盖新库的空操作与五个历史版本的重复迁移。

`079f456` 补充自定义必填项，`6e2a1a8` 保留无效评测，`fd0463a` 修正测试库逆序清理，`bef56d9` 接入统一窗口并隔离凭据。`41b4484` 修复重复走查时新门店翻页后选不中的问题。

浏览器走查 4 项、前端 17 个文件 99 项、公告评测脚本单测 3 项通过。冒烟，不上简历。真实后端和本机桩处理 dev 30 条，0 条跳过，0 次复用。
统一窗口编排回归 30 项通过。公告评测从窗口入口再次运行的 30 条也全部结束，0 条跳过、0 次复用。

### 第一轮审查修订

| 受审版本的反例 | 修订后的行为与覆盖 |
|---|---|
| 参考日 2026-12-01，正文“11月1日12点起，2027年11月2日12点止”，配置取较早的 2026 年时可判一致 | `YearResolver` 仅接受窗口中的唯一候选。两个 11 月 1 日都合格时返回 UNDETERMINED / MODEL_OUTPUT_INVALID，沿用人工放行门槛。明确写 2026 年仍判一致。用例在 `GatewayFailureTest`；`VerdictPolicyTest` 保留唯一跨年日期和闰日的覆盖。 |
| 同 ID、同条数的另一份标签可覆盖原成绩，仍挂旧散列 | `score.py` 对同一次读取的字节验 SHA-256 后再解析。标签被替换或缺少散列会返回失败，保留原成绩。 |
| 并发 4 的 DONE 可被并发 1、预算 1 或缺少并发记录的请求复用 | 直接入口和窗口续跑都核对实际标注、模型提供方和模型名、提示词 ID、版本和内容散列、并发、maxCalls、桩模式和指定的 runId。缺运行条件的旧成绩仍可查阅。 |
| 第二条断连后丢失第一条结果，无法判断下一条是否花过预算 | `attempts.jsonl` 在发送前落盘，确认的同批结果逐项追加。停止新批次后按原调用键只读轮询，等待网关结账，终态可用同键取回结果；仍在途或查不到的保留 UNKNOWN 和最坏预留。失败轮次保留 .partial，脚本拒绝自动重发。本轮的 HTTP 假端点覆盖顺序断连和并发断连。 |
| 公告读取详情时拿到带表映射和可写字段的 AiCall | `AiCallQueryService.callInfo` 返回六字段只读 record。网关旧 detail 调用方仍可取原详情。集成测试逐字段核对管理端 aiCall 和公众 verification 的 JSON。 |

#49 已合入 main（`79babd9`）。`RuleConfigTranslator` 从快照读取 priceCents。历史 v1 使用已发布的 draw 公示样本解析；v2 使用真实草稿、校验和 HTTP 发布入口：0 分与 1998 分对 19.99 元均被拦截，0 分对 0.00 元、1999 分对 19.99 元可发布。发布锚定的配置哈希与校验记录、已固定快照一致。

两份公告标注逐字节复验。#48 后续先合入主线，共用评测由 #50 完成接线。课程第 21 章讲评测时可用派发记录区分未发请求和费用未决的请求。

本地使用 `python3 -BI bench/ai/announcements/test_eval.py` 复验重算、DONE 和传输中断，6 项通过。`python3 -BI bench/test_scaffold.py` 的 31 项窗口回归和支付审计的 10 项回归通过。`bench/window.sh --window local-pr50-r1 --only ai --dry-run` 列出网关三轮和公告 frozen 三轮，公告每轮 120 条、并发 4。

冒烟，不上简历。窗口公告 dev 组在真实后端和本机模型桩上处理 30 条。归档 `bench/results/local-pr50-r1-7397/ai/announcements-dev-1` 保留 60 条派发及完成记录，已知 30 次、跳过 0、复用 0、未知 0。窗口续跑、指定原 runId 的直接入口和原标注重算均通过，改预算或并发会失败并保留原档。

`make test` 在合入 #49 后发现测试库清表次序与建表次序不符，`4608cc8` 将 24 张表按逆序清理。复跑时清表断言通过，`MyDrawIntegrationTest` 的 7 个用例在冻结时收到 DRAW_NOT_READY，日志未给出具体未就绪项。同一提交和同一把锁下再跑全量，406 项通过，失败、错误、跳过均为 0，用时 4 分 57 秒。`make web-test` 的 lint、类型检查及 17 个文件的 99 项测试均通过。迁移检查通过新库空操作及 6 次历史对照（5 个不同版本）。

完整后端通过后，在同一把锁下用 dev 后端和 Vite 运行 `npm run e2e`，4/4 通过（4.2 分钟），含浏览器后退缓存与用户端、管理端发布走查。此前 dev 首轮有一次未观察到后退缓存恢复，另一次用生产构建预览时，打开刚创建的门店后编辑框名称为空（两次分别 3/4）。本轮保留该预览问题供前端跟进。

### 同一持锁窗口的原始回执

本地原件目录为 `bench/results/local-pr50-r1-7397/validation/`。以下 SHA-256 均按日志原始字节计算。2026-12-01 05:13:42 至 05:28:42（UTC+8），三步在同一把 Compose 锁下串行运行，工作树代码头均为 `4608cc83ba0fb98a3e8a7c0e96b30af6298bbe33`。

| 步骤 | 原文件 | 原始输出 | 退出记录 | 日志 SHA-256 |
|---|---|---|---|---|
| 完整后端首跑，05:19:25 结束 | `backend-first.log` | `Tests run: 406, Failures: 0, Errors: 7, Skipped: 0` | 5 分 40 秒，make 退出 2 | `ca270abf3f92e4625e26206a5099203d004e2fe0f056e0f9341b00f8a496644c` |
| 同提交完整后端重跑，05:24:25 结束 | `backend-repeat.log` | `Tests run: 406, Failures: 0, Errors: 0, Skipped: 0` | 4 分 57 秒，make 退出 0 | `43c733e34f71059fff55b8620bdef56a544303ef02800b511a08aa1f1b63e20f` |
| 随后 dev 浏览器走查 | `browser-dev.log` | `4 passed (4.2m)` | Playwright 退出 0 | `b26c6a6234b48517cf5de7f033e4280d6a66644c4b1e1f6f758d82bed6411d6a` |

后端两次均运行 `make test COMPOSE=docker-compose COMPOSE_DIR="$HOME/code/fairdrop" MVN_ARGS="-s $HOME/.cache/fairdrop-maven/settings.xml"`，使用 test profile 和共享 Compose。浏览器通过 `npm run e2e` 顺序执行原仓库的四项 Playwright 测试，使用 dev 后端、Vite、固定信标（承诺提前 5 秒、冻结余量 2 秒、取消余量 1 秒）。应用 JAR 的 SHA-256 为 `23d106e2fad37d0046e93b2a73c2a52f59d8ee882bd7470881b36fdb9b32d9a2`。全程未提供真模型凭据。

首跑 7 个错误均在 `MyDrawIntegrationTest` 的冻结步骤，异常原文为「开抽前检查未通过」。该轮日志没有记录具体未就绪项，根因未查明。同提交复跑该测试类 9/9 通过，全量 66 份 Surefire XML 合计 406 项。批次外层保留首次失败并退出 1，持锁回执在 `compose-window.log`。较早两次浏览器运行分别保存在 `browser-dev-first.log` 和 `browser-preview.log`。

### 合入抽签公示前端

`800fbf82f7de3b546c32c8b33de0b74e817f5379` 合入 #51 的主线提交 `d1dbf781db256a1d0250b9c4a278d94a8efbc581`。走查等待旧门店表单卸载，按本轮名称搜索，等目标行出现再点编辑。随后仍核对发售就绪、冻结、本人结果、公示与取消。相对 #51，走查文件只多一行说明历史门店分页的注释。后端源码、测试、数据库和评测脚本与前述 406 项实跑头逐文件相同。

#51 增加了门店六字段回填的浏览器用例；此前生产预览的 3/4 记录属于合并前。合并后 `make web-test` 通过 lint、类型检查及 21 个文件的 130 项组件测试（49.25 秒），`make web-build` 成功。原件位于上述目录的 `merged-web.log` 和 `merged-build.log`。合并后的 dev 走查与生产预览使用独立日志 `merged-browser-dev.log`、`merged-browser-preview.log`，运行条件和结果列在 PR #50 及该目录的 `report.md`。


### 合入帖子审核与评测

合并 #48 的主线提交 `e7bd0f0886a690357d88eaa3477125dac835f6e4` 后，`bench/ai/eval.sh` 共享参数、临时 JAR、网关 JVM 和凭据交付。各套件的轮次脚本保留自己的成绩、归档和续跑约定。帖子保留 dev/frozen/human、规则和 Schema 身份、脱敏输出、按轮补跑与生产超时对照。公告保留实际数据与提示词散列核验、调用预留、逐项派发记录和断连后的核对。旧原件保存在创建它的窗口，按原提交解读。

`bench/ai/stub_llm.py` 依提示词选择网关探针、帖子标签或公告抽取标注。`compare.py` 核对数据散列及条目来源，帖子联系方式变化只显示变更事实。统一窗口编排网关演练、审核演练、三轮帖子常规评测、一轮帖子生产超时对照和三轮公告评测。两个评测 JVM 均关闭帖子后台作业。使用合成标记检查真实评测应用、只读复用及其余子进程的凭据边界。

离线回归包括 `python3 -BI bench/ai/announcements/test_eval.py`（7 项）、`python3 -BI -m unittest discover -s bench/ai/posts`（15 项）及 `python3 -BI bench/test_scaffold.py`（31 项）。两个冻结文件与各自父提交逐字节相同；网关、帖子、公告三组提示词和 Schema 均符合 LOCK，测试库逆序清理覆盖 28 张表。两个 dev 桩与浏览器的实跑回执见 PR #50 及本地报告。

窗口在评测 DONE 发布后中断时，恢复会无模型凭据复核原轮的身份、时钟和 CPU，合格的回执只补组完成标记；当前主机的负载不会触发已完成轮次重发。身份冲突保留原件。posts 的常规失效轮确认补跑可启动后才转存。

### 公告抽取提示词 v2

应用与公告评测默认使用 `announcement-extract@v2`。课程讲公告抽取时如展示当前提示词，应使用 v2 的 SKU 示例。两版共用同样的输出约定，每款的名称、数量和价格分别携带自己的原文引文，缺省字段填 null，价格值为字符串。评测仍可显式选择 v1。
