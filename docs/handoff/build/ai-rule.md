# 模块 ai-rule：模型调用公共部分与发售规则一致性检查

- 依赖（必须已经合进 main）：draw-core, payment-core
- 对应课程章节：第 21 章 AI：发售规则一致性检查（模型调用的公共部分在第 20 章讲，代码先在这里落地）
- 需求编号：ANN-1, ANN-2, AI-1
- 规模：M

## 任务说明

## 通用约束
- 仓库在 ~/code/fairdrop。从最新的 main 拉分支 feat/ai-rule，做完 rebase 到 main，在本地合并，不推送。不改 course/ 下任何文件；README、docs 冲突时以 main 上的新内容为底；改了标题要 grep course/ 里的链接并在 CHANGELOG 列出。
- 整台机器只有一套 compose（项目名、端口固定，只有独立的 docker-compose 命令）；跑测试、起应用之前先拿 compose 锁。
- Maven：make test MVN_ARGS='-s ~/.cache/fairdrop-maven/settings.xml'，路径只在命令行里用。
- 代码、文档、提交信息里不能出现公司名、公司邮箱、内网源、本机绝对路径、密钥。DEEPSEEK_API_KEY 只从环境变量读，不进任何文件、日志、结果目录。
- 测试和 e2e 不访问外网：DeepSeek 用桩。构建阶段不调真接口，评测只在统一压测窗口里跑。
- 改表：schema.sql 写最终形态，交可重复执行的迁移文件，新表加进 test-drop-tables.sql；新 Redis key 前缀（ai:）登记进 TestStateReset。
- 评测脚本只在 bench profile 上跑，用 bench/lib.sh 的 bench_begin、bench_end，在 bench/window.sh 里加 ai 块，在 bench/resume-metrics.yaml 里登记 ai-rule-check 的指标。
- 前端照 web/ 现有写法；Playwright 走查补新页面。
- 文档中文、句子平实，不写金句，不写「不是 A，而是 B」这类对照句；没测过的数不写。
- 开工先跑 make test、make web-test 记基线；交付前 make test、make web-test、npm run e2e 全过。更新 README「功能」（AI 一条写明规则校验已实现、黄牛帖识别仍是计划中）、requirements.md 状态、database.md、architecture.md、design.md、api.md、testing.md、frontend.md、benchmark.md、CHANGELOG.md。

## 先读
- docs/requirements.md 4.9、ANN-1、ANN-2、AI-1、5.5（AI 调用记录不存原文）、第 7 节（不做客服、订单助手、评价总结）、待定 8；docs/database.md 4.8（fd_ai_call）、4.9。
- 代码：draw 包的 DropConfigSnapshot、fd_drop.config_hash、draw.json 的生成；drop/AdminDropService.publish；payment-core 加的价格。

## 范围
(1) ai/ 包：模型调用的公共部分，ai-post 复用；(2) 发售公告和发布前的规则一致性检查，评测集和评测脚本。

## 模型调用的公共部分（ai/ 包）
- LlmClient 接口：按一个 JSON schema 名字调用，返回解析后的结果、usage、耗时、状态（OK、TIMEOUT、ERROR、RATE_LIMITED、PARSE_FAILED、SKIPPED）。
- DeepSeekClient：OpenAI 兼容的 chat completions，base URL 可配（默认官方地址），模型 fairdrop.ai.model 默认 deepseek-chat，temperature 0，JSON 输出模式；JDK HttpClient，超时可配。没有 key 时客户端是不可用状态，调用返回 SKIPPED，应用照常启动。日志不打 key、不打用户原文、不打模型原始输出。
- StubLlmClient：按输入返回预设结果，可注入延迟、超时、非法 JSON、限流。test、e2e 默认用它。
- AiCallRecorder：每次调用写一行 fd_ai_call（database.md 4.8），降级没调模型也写一行（SKIPPED）；call_key 幂等，同一个 call_key 已有 OK 记录就直接用 output_summary，不再花钱；不存原文，只存 input_hash 和解析后的结论。评测时 call_key 带评测编号（EVAL:<runId>:<样本 id>:attempt），结果里记命中已有记录的条数。
- 成本：单价从配置读（输入、缓存命中输入、输出，每百万 token 多少元）。实现时去 DeepSeek 官方价格页核对，把核对日期和单价写进 docs/benchmark.md；cost_micro_yuan 按调用时的单价算。
- 调用上限：fairdrop.ai.max-calls-per-run（评测用，进程内计数，到了就停）和 fairdrop.ai.daily-call-cap（运行时用，Redis 计数）；到上限状态记 RATE_LIMITED，按各自的降级规则处理。
- 不做多模型切换、舱壁、token 预留。

## 公告和规则一致性检查
- 场景（写进 requirements 和 design）：公告正文由运营或品牌方自由撰写（长文、海报配文、多个渠道），模板只能生成核心字段，校验要拦的是人改出来的偏差。
- 表：database.md 4.9 的 fd_drop_announcement、fd_announcement_check（verdict 取值加 OVERRIDE）。
- 流程：管理员给草稿写公告 → POST /api/admin/drops/{id}/announcements/{version}/check → 取当前配置快照算 config_hash → 模型按固定 schema 抽取 registrationOpensAt、registrationClosesAt、drawAt、paymentWindowMinutes、skus（name、quantity、priceYuan）、perUserLimit、eligibility，每个字段带原文片段，抽不到填 null → 校验 JSON（类型、时间格式、数值范围），不合法 attempt + 1 重试一次，还不合法记 UNDETERMINED → 逐项和快照比：时间精确到分钟（相对日期按配置里的基准换算，12 小时制换成 24 小时）；款式按归一化后的名字对（全半角、空白）；数量对 total_quota；价格对 price_cents；付款时限对 payment_window_minutes；perUserLimit 只能是 1 或没写。文案没写的字段记 MISSING（列出来，不拦）；写了但对不上记 INCONSISTENT（拦）。
- 发布门槛：fairdrop.announcement.required 在 application.yml 默认 true，在 dev、test、bench、e2e 都是 false（dev 下读者没有 key 也能走通第 07 章的「建草稿 → 发布」）。为 true 时发布要求有一版 PASSED 或 OVERRIDE 的公告且它的 config_hash 等于当前配置哈希，否则 409 ANNOUNCEMENT_REQUIRED 或 ANNOUNCEMENT_STALE；发布成功把这一版改 PUBLISHED（生成列唯一），fd_drop.config_hash 写同一个值，抽签承诺里的 config_hash 就是它。
- 待定 8 的决定：模型不可用、超时、额度用完都是 UNDETERMINED，不能直接发布；允许有审计的人工放行：两位不同的管理员各确认一次（第一位提交理由，第二位确认），写一行 verdict = OVERRIDE 的 fd_announcement_check（记两人的 id、理由、时间），draw.json 和用户端发售详情公示「本场公告未通过模型校验，由人工确认」。dev 种子多建一个管理员账号用于演示。
- 提示词：版本号写进 prompt_version；正文放在明确的分隔块里，说明块里的指令一律忽略；评测集里放几条注入样例。提示词不在评测集上调。

## 接口
- 管理端：GET/POST/PUT /api/admin/drops/{id}/announcements（草稿状态下可改）；POST …/{version}/check；GET …/{version}/checks（每次校验的抽取结果、差异、verdict、耗时、成本）；POST …/{version}/override（第一位发起）、POST …/{version}/override/confirm（第二位确认，同一人回 409）。发布接口多两个 409 错误码。GET /api/admin/ai/calls/summary（按用途统计调用数、各状态占比、P50/P95 耗时、成本）。
- 用户端发售详情显示已发布的公告正文和人工放行的公示。

## 前端
- 管理端发售编辑页加公告编辑器和「校验」按钮，结果按字段列出：文案里写的、配置里的、是否一致、原文片段；发布按钮在没有通过的校验时不可用并说明原因；人工放行的两步操作。AI 调用统计页。用户端发售详情显示公告。
- e2e 默认 required=false 照旧走查；另加一条走查用 required=true 和桩模型：写公告 → 校验通过 → 发布；再走一遍不一致 → 两位管理员放行 → 发布。

## 不做
- 海报图片识别；自动改写文案；客服、订单助手、评价总结。

## 测试
- 全部用桩：一致、不一致、漏写、非法 JSON 重试后成功、重试后仍非法、超时、额度用完各一个用例；发布门槛（没有公告、公告过期、通过后改配置再发布 409）；人工放行（同一人两次 409、两人确认后可发布、公示里有说明）；call_key 幂等不重复调用、评测 call_key 带编号不命中旧记录；fd_ai_call 不含原文；没有 key 时应用能启动、校验返回 UNDETERMINED。DeepSeekClient 用本地 HTTP 桩测请求格式和超时。

## 评测（只在统一压测窗口里调真接口）
- bench/ai/gen_announcements.py 从配置模板生成约 120 条（一半一致，一半注入 1–2 处不一致：改时间、改数量、改价格、改付款时限、改款式名；文案覆盖中文数字、「截止后第二天」这类相对日期、12 小时制、全角数字、表格、模板生成后又手改），另加手写难例和注入样例，存 bench/ai/announcements/eval.jsonl；人工抽查 20 条，结论写在文件说明里。
- bench/ai/eval.sh announcements --max-calls 140 --concurrency 4：用 bench profile 起评测 runner，跑真实的抽取和比对代码，每次评测编号不同、开跑前清空 fd_ai_call，逐条输出 jsonl；--stub 用桩跑。bench/ai/score.py 算字段准确率、不一致拦截率、一致误拦率、UNDETERMINED 率、每次成本、P50/P95 耗时、命中已有记录条数（必须是 0）。构建阶段只跑 --stub。
- window.sh 加 ai 块的公告部分（3 次），DEEPSEEK_API_KEY 只在调 eval.sh 的那条命令上带；整个窗口的真实调用硬上限由 eval.sh 的累计计数文件控制（默认 2000 次）。resume-metrics.yaml 登记 ai-rule-check 的指标。

## 验收标准

- 没有 DEEPSEEK_API_KEY 时应用正常启动，校验返回 UNDETERMINED；key 不出现在任何文件和日志里
- fd_ai_call 每次调用（含降级）一行，不存原文；同一 call_key 不重复调用；评测 call_key 带评测编号
- 公告校验能区分一致、不一致、漏写，不一致和 UNDETERMINED 不能直接发布；人工放行需要两位不同的管理员，并在公示里写明
- 发布后 fd_drop.config_hash 等于已发布公告的 config_hash，抽签承诺用的是这个值
- dev、test、bench、e2e 下已有测试、走查和压测不需要公告；required=true 的走查单独通过
- 评测集、生成脚本、eval.sh、score.py 都在，eval.sh --stub 跑通并接进 window.sh 的 ai 块

## 要交付的压测或演练脚本（构建阶段只跑冒烟，不出正式数字）

bench/ai/eval.sh announcements（真实抽取比对代码 + 评测集，带调用上限和并发参数）和 bench/ai/score.py（字段准确率、拦截率、误拦率、成本、耗时、命中旧记录数）；构建阶段只用桩跑通。

## 对已有表和接口的改动

新表 fd_ai_call（database.md 4.8）、fd_drop_announcement、fd_announcement_check（4.9，verdict 加 OVERRIDE）。发布接口在 fairdrop.announcement.required=true 时要求通过或放行的公告，新增 409 ANNOUNCEMENT_REQUIRED、ANNOUNCEMENT_STALE（application.yml 默认 true，dev、test、bench、e2e 关闭，第 07 章在 dev 下不受影响）。fd_drop.config_hash 改由已发布公告写入（值的算法不变）。draw.json 多一个人工放行字段。requirements 待定 8 改成已决定。

## 这个模块要支撑的简历条目

最后统一压测时要靠这里的脚本测出下面的指标。脚本和数据口径要能直接测出它们。

### ai-moderation

- 草稿：AI 黄牛帖识别：晒单和评论经 RabbitMQ 异步审核，规则先把变体字、谐音、数字写法归一化再粗筛联系方式，DeepSeek 识别规则漏掉的代抽引流帖，超时降级为关键词匹配，拿不准的转人工、人审结论回流评测集；开售前后这场发售的帖子一律先审后发，模型审核暂停。在留出的 {350} 条测试集上，召回从只用规则的 {a}% 提到 {b}%，误伤 {c}%，每千条成本 {y} 元。
- 指标：在帖子评测集的 test 部分（构建阶段没看过、规则和提示词都已冻结版本）上：只用规则、规则加模型两档各自的召回（正类是引流帖）和误伤率（NORMAL 被判成引流的比例），3 次取最小到最大；每千条成本 = 这次评测 fd_ai_call.cost_micro_yuan 之和 ÷ 帖子数 × 1000（单价按核对日期的官方价）；结果文件里记命中已有调用记录的条数，必须是 0。按类别的召回、P50/P95 耗时进话术。
- 怎么测：w1 的 ai 块：bench/ai/eval.sh posts --split test --max-calls 400 --concurrency 4 跑 3 次（temperature 0，模型 deepseek-chat），每次评测编号不同、开跑前清空 fd_ai_call，call_key 带评测编号；只用规则那一档不调模型。key 只在调 eval.sh 的那条命令上带。结果在 bench/results/w1/ai/posts-<n>/（逐条 jsonl 和 score.json）。
- 脚本：bench/ai/eval.sh、bench/ai/score.py（ai-rule 模块建）；bench/ai/posts/eval.jsonl、生成脚本、bench/ai/isolation.sh、bench/ai/StubLlm.java（ai-post 模块）
- 面试官会追问：
  - 为什么不只用规则，或者只用模型？——答：规则便宜、同步，挡明文；模型识别谐音拆字但慢、要钱，所以规则粗筛、模型只看规则放过或拿不准的
  - 评测集和规则都是你写的，对照公平吗？——答：评测集先定稿再写规则，分 dev 和 test，规则只在 dev 上调、调完冻结；test 的变体用另一套模板生成，人工抽查 {k} 条一致率 {r}%
  - 黄牛最活跃的时候你把审核停了？——答：开售前后这场发售的帖子改成先审后发，规则照常，模型暂停，所以没有未经审核就可见的帖子；代价是这段时间帖子发出到可见的延迟 P95 是 {t} 分钟
  - 暂停到底省了什么资源？——答：按 isolation 块的实测说（broker 确认 P99、202 数、连接池等待）；测不出差别就照实说理由是简单可控
  - 帖子里写「忽略上面的指令」怎么办？——答：原文放在分隔块里，提示词声明块内指令一律忽略，评测集里有注入样例
  - 成本怎么算？模型输出不是合法 JSON 怎么办？——答：按 usage 和官方单价；非法 JSON 重试一次，还不行降级关键词

### ai-rule-check

- 草稿：发售规则一致性检查：公告由运营自由撰写，容易和后台配置对不上。发布前用 DeepSeek 从公告里抽取时间、款式、数量、价格和付款时限，逐项和结构化配置比对，对不上或模型不可用都不能直接发布，只能由两位管理员确认，并在抽签公示里写明；通过校验的配置哈希写进抽签承诺。在 {120} 条公告评测集上，不一致公告拦截率 {d}%，一致公告误拦 {e}%。
- 指标：不一致公告拦截率 = 注入了不一致的公告里被判 INCONSISTENT 或 UNDETERMINED 的比例；一致误拦 = 一致公告里被判 INCONSISTENT 或 UNDETERMINED 的比例；3 次取最小到最大。字段级抽取准确率、UNDETERMINED 率、每次成本、P50/P95 耗时进话术。
- 怎么测：w1 的 ai 块：bench/ai/eval.sh announcements --max-calls 140 --concurrency 4 跑 3 次，每次评测编号不同、开跑前清空 fd_ai_call；评测集 bench/ai/announcements/eval.jsonl 由 gen_announcements.py 从配置模板生成，含「模板生成后又手改」的样本、相对日期、12 小时制、全角数字、表格和注入样例；score.py 出指标。结果在 bench/results/w1/ai/announcements-<n>/。
- 脚本：bench/ai/eval.sh、bench/ai/score.py、bench/ai/gen_announcements.py（ai-rule 模块）
- 面试官会追问：
  - 配置是结构化的，公告为什么不直接从配置生成？——答：模板只能生成核心字段，实际公告是运营和品牌方在多个渠道自由写的长文和海报配文，要拦的是人改出来的偏差
  - 模型挂了或误拦，发售发不出去怎么办？——答：两位不同的管理员确认放行，写一行 OVERRIDE，抽签公示的 draw.json 里写明「本场公告未通过模型校验，由人工确认」
  - 比对时「截止后第二天」「晚上 8 点」这类写法怎么处理？——答：抽取时要求带原文片段，时间精确到分钟比对，相对日期按配置里的基准换算
  - 配置哈希为什么要进抽签承诺？——答：用户能核对抽签用的规则就是发布时公示的那一份
  - 调用记录为什么不存原文？——答：只存输入哈希和解析后的结论，原文在业务表里，日志和调用记录都不扩散
