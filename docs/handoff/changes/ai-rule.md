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

第 07 章继续演示无 key 创建草稿和发布，dev 的 fairdrop.announcement.required 为 false。第 14 章的链顺序可从同场第 0 轮公告锚定行讲到第 1 轮名单承诺，公示文件直接给出 anchor 和可选 overrideRecord 的规范原文。完整链被重写的核对仍需要旧存档。第 21 章讲字段引文、网关失败、配置变更和两人放行，演示中区分桩流水线与真模型评测。当前 draw 快照还没有价格，配置有价格时的比较由领域测试与评测覆盖。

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
