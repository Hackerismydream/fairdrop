# 模块 ai-post：社区帖子与黄牛帖识别（含开售时段隔离）

> **第四版把这个模块并入 ai-moderation（黄牛帖识别和线索关联），说明由 Claude 重写，不要照这份做。** 见 `docs/handoff/2026-11-30-plan-v4.md`。

- 依赖（必须已经合进 main）：ai-rule, antiscalper
- 对应课程章节：第 20 章 AI：黄牛帖识别
- 需求编号：POST-1, POST-2, POST-3, POST-4, AI-1
- 规模：L

## 任务说明

## 通用约束
- 仓库在 ~/code/fairdrop。从最新的 main 拉分支 feat/ai-post，做完 rebase 到 main，在本地合并，不推送。不改 course/ 下任何文件；README、docs 冲突时以 main 上的新内容为底；改了标题要 grep course/ 里的链接并在 CHANGELOG 列出。
- 整台机器只有一套 compose（项目名、端口固定，只有独立的 docker-compose 命令）；跑测试、起应用、跑压测之前先拿 compose 锁。
- Maven：make test MVN_ARGS='-s ~/.cache/fairdrop-maven/settings.xml'，路径只在命令行里用。
- 代码、文档、提交信息里不能出现公司名、公司邮箱、内网源、本机绝对路径、密钥。DEEPSEEK_API_KEY 只从环境变量读。
- 测试和 e2e 不访问外网，DeepSeek 用桩；构建阶段不调真接口。
- 改表：schema.sql 写最终形态，交可重复执行的迁移文件，新表加进 test-drop-tables.sql；新队列登记进测试队列清单。
- 压测和评测脚本只在 bench profile 上跑，用 bench/lib.sh 的 bench_begin、bench_end，在 bench/window.sh 的 ai 块里加帖子评测和隔离两部分，在 bench/resume-metrics.yaml 里登记 ai-moderation 的指标。
- 前端照 web/ 现有写法；Playwright 走查补新页面。
- 文档中文、句子平实，不写金句，不写「不是 A，而是 B」这类对照句；没测过的数不写。
- 开工先跑 make test、make web-test 记基线；交付前 make test、make web-test、npm run e2e 全过。更新 README「功能」（AI 一条挪到「已实现」）、requirements.md 状态、database.md、architecture.md、design.md、api.md、testing.md、frontend.md、benchmark.md、CHANGELOG.md。

## 先读
- docs/requirements.md 4.8、POST-1 到 POST-4、AI-1、5.4（模型故障和开售时段的要求）、待定 7；docs/database.md 4.7、4.8；docs/design.md 的确认发送和批量消费（审核队列照这个写法）。
- 代码：ai 包（LlmClient、AiCallRecorder、调用上限）；antiscalper 的限流；registration/broker/RegistrationBrokerConfig.java（队列声明）；bench/ai/eval.sh、score.py。

## 范围
帖子和评论、规则粗筛、异步模型审核、超时降级、人工审核和回流、开售时段隔离、评测集和评测脚本、隔离压测。

## 关键设计决定
- 发帖：登录且实名；内容不超过 2000 字；限流（每用户每分钟 3 条）；帖子挂在发售下（晒单和讨论），评论挂在帖子下。
- 规则阶段（同步，在请求线程里）：归一化（全角转半角、去空白和标点、常见变体映射：薇、威、v、V 映到微，扣扣、Q 映到 QQ，中文数字、圈号数字、emoji 数字映到阿拉伯数字）；明确违规（代抽、包中、收号、出号再加联系方式）→ BLOCK；联系方式模式（手机号、微信号、QQ 号、链接、「加我」后跟数字串）或灰词 → SUSPECT；其余 PASS。规则表放 resources 下的 yaml，带 rule_version。
- 待定 7 的决定：平时 SUSPECT 先审后发（PENDING_REVIEW），PASS 先发后审（VISIBLE），两种都进审核队列等模型；BLOCK 直接 REJECTED，不调模型。
- 模型阶段：消费者读新队列 fairdrop.moderation（持久化、带死信，prefetch 小、并发可配）；call_key = POST_MODERATION:postId:attempt；输出 verdict（PASS、BLOCK、SUSPECT）、labels、简短理由；PASS 让待审的变 VISIBLE；BLOCK 让可见的变 HIDDEN、待审的变 REJECTED；SUSPECT 建人工任务（LLM_SUSPECT）。超时（默认 3 秒）、不可用、额度用完、重试后仍是非法 JSON → 降级 KEYWORD：用更宽的关键词表判，命中建人工任务（KEYWORD_HIT），没命中维持原状态。每个阶段写一条 fd_moderation_record，uk (post_id, stage, attempt) 防消息重投写两遍。帖子原文在 fd_post，fd_ai_call 只存哈希。
- 人工审核和回流：管理端审核队列，PASS 或 BLOCK 加标签，写 HUMAN 记录，改帖子状态（HIDDEN 和 VISIBLE 之间允许改判）。导出接口把人工结论导成评测集格式（含原文，只给管理员，导出文件不进 git），bench/ai/posts/merge_human.py 经人工确认后合进评测集的 dev 部分。
- 开售时段隔离（POST-4，主人定的功能）：ModerationGate 按发售时间表算敏感时段：任何一场已发布发售的 opensAt 前 2 分钟到后 10 分钟、closesAt 前 10 分钟到后 5 分钟、抽签公布前后 5 分钟（都可配）。敏感时段里：(1) 模型消费者的并发降到 fairdrop.moderation.sensitive-concurrency（默认 0 = 暂停，停掉监听容器的消费，消息留在队列）；(2) 这段时间里发在正处于敏感时段的发售下的帖子，规则判 PASS 也改成先审后发（PENDING_REVIEW），所以黄牛最活跃的时候没有未经审核就可见的帖子。规则阶段照常。时段结束恢复，积压按并发上限消化。代价写进 design.md：敏感时段的帖子要等时段结束才可见。管理端显示是否暂停、积压条数。不做舱壁、备用模型。

## 表
- database.md 4.7 的 fd_post、fd_moderation_record、fd_review_task；fd_ai_call 的 purpose 用 POST_MODERATION。

## 接口
- 用户：POST /api/drops/{id}/posts；POST /api/posts/{id}/comments；GET /api/drops/{id}/posts（只返回 VISIBLE，分页）；GET /api/posts/{id}/comments；GET /api/users/me/posts（含自己待审、被拒的，以及被拒的类别）。
- 管理端：GET /api/admin/review-tasks?status=OPEN；POST /api/admin/review-tasks/{id}/decision；GET /api/admin/moderation/stats（各阶段结论分布、降级率、成本、耗时、当前是否暂停、积压、敏感时段发帖到可见的延迟）；GET /api/admin/moderation/export。

## 前端
- 用户端：发售详情加「晒单和讨论」区（列表、发帖、评论，敏感时段发帖提示「审核后可见」）；「我的帖子」页显示审核状态。管理端：人工审核队列页；审核统计页（复用 ai-rule 的 AI 调用统计）。

## 不做
- 图片和二维码识别；多模型切换；账号封禁；客服、订单助手、评价总结。

## 测试
- 全部用桩：规则阶段三种结论；PASS 先发后审、SUSPECT 先审后发；敏感时段 PASS 也先审后发；模型 PASS、BLOCK、SUSPECT 三种结果的状态变化；超时、不可用、非法 JSON、额度用完都降级到关键词；消息重投不重复调用、不重复写记录；人工改判；敏感时段消费者暂停、时段结束恢复（固定 Clock）；暂停期间规则阶段照常；fd_ai_call 不含原文。

## 评测集（构建阶段定稿，规则表之前写）
- bench/ai/posts/eval.jsonl：约 500 条合成帖子，标签 SCALPER 或 NORMAL，类别：明文联系方式、变体字、谐音、拆字、emoji 数字、夹在正常晒单里、正常晒单里有数字和价格（误伤诱饵）、讨论黄牛但不引流（误伤诱饵）、提示注入。联系方式全部用明显虚构的格式，不用真实号码。
- 分成 dev（约 150 条，调规则用）和 test（约 350 条，构建阶段不看结果）。先定稿评测集，再写规则表；规则只在 dev 上用「只用规则」那一档调（不调模型），调完冻结 rule_version；提示词不在评测集上调，prompt_version 冻结。
- test 的变体用另一套模板和字典生成，生成模板和规则词表放在不同的文件里；人工抽查至少 50 条，记下和标签的一致率，并核对模板里的变体不是从规则表复制来的，结论写在文件说明里。

## 评测（只在统一压测窗口里调真接口）
- bench/ai/eval.sh posts --split test --max-calls 400 --concurrency 4：跑真实的规则和模型代码，每次评测编号不同、开跑前清空 fd_ai_call；score.py 输出只用规则、规则加模型两档的精确率、召回率、误伤率、按类别的召回、每千条成本、P50/P95 耗时、命中旧记录条数（必须是 0）；--stub --inject-timeout 0.2 用桩模拟 20% 超时，检查每条都有最终状态。
- bench/ai/isolation.sh：bench/ai/StubLlm.java（JDK HttpServer，固定 800ms 延迟、返回合法 JSON）当模型；先积压 5000 条帖子，再跑 10 万人并发 200 的登记（登记窗口就是敏感时段）；三种情况交替：没有积压、有积压但不暂停（sensitive-concurrency 设成平时的值）、有积压且暂停。每次输出登记 QPS、P99、错误数、202 数（这几项只记录，不进简历），以及真正共享的资源：登记的 broker 确认 P99、Hikari 连接等待时间（hikaricp.connections.pending、acquire）、RabbitMQ 磁盘写入；登记窗口内 fd_ai_call 条数；窗口结束后积压清空用时。测不出差别就照实写进 benchmark.md 和话术。构建阶段每种情况 1 万人跑一次。
- window.sh 的 ai 块加帖子评测（只用规则一次，规则加模型 3 次）、桩故障注入一次、isolation 三种情况交替各 3 次。resume-metrics.yaml 登记 ai-moderation 的指标。

## 验收标准

- 发帖、评论、列表、我的帖子可用；BLOCK 不调模型；SUSPECT 先审后发、PASS 先发后审
- 敏感时段模型消费者暂停、结束后恢复；敏感时段的帖子规则判 PASS 也先审后发；暂停期间规则阶段照常
- 模型三种结论和四种故障的状态变化都有测试，降级后每条帖子都有最终状态
- 消息重投不重复调用模型、不重复写审核记录
- 人工审核能改判，导出接口只给管理员
- 评测集分 dev、test，类别齐全、无真实联系方式，文件说明里有抽查结论和冻结的 rule_version、prompt_version
- eval.sh posts、isolation.sh、StubLlm.java 都在，--stub 跑通并接进 window.sh 的 ai 块

## 要交付的压测或演练脚本（构建阶段只跑冒烟，不出正式数字）

bench/ai/eval.sh posts（test 部分上只用规则和规则加模型两档的召回、误伤、成本、耗时，带调用上限和并发）；bench/ai/isolation.sh（桩模型下三种情况的共享资源指标、登记窗口内模型调用数、积压清空用时）。构建阶段只用桩和小规模跑通。

## 对已有表和接口的改动

新表 fd_post、fd_moderation_record、fd_review_task（database.md 4.7）；fd_ai_call 新增 purpose 取值 POST_MODERATION（CHECK 已含）。新队列 fairdrop.moderation 及死信。新接口若干。requirements 待定 7 改成已决定。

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
