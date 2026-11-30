# 模块 campus-core：校园外壳（一）：学号认证、院系配额、二次抽取、信用降权抽签

> **第四版砍掉了这个模块（场景改成最后写包装章），不要照这份做。** 见 `docs/handoff/2026-11-30-plan-v4.md`。

- 依赖（必须已经合进 main）：concert-fulfil
- 对应课程章节：第 23 章 换外壳：校园（认证和抽签部分）
- 需求编号：CAMPUS-1（新：学号认证，一个学号一个账号）, CAMPUS-2（新：院系配额分桶）, CAMPUS-3（新：剩余名额二次抽取，有独立承诺）, CAMPUS-5（新：信用分快照进名单哈希、按公开公式降权）
- 规模：L

## 任务说明

## 通用约束
- 仓库在 ~/code/fairdrop。从最新的 main 拉分支 feat/campus-core，做完 rebase 到 main，在本地合并，不推送。不改 course/ 下任何文件；README、docs 冲突时以 main 上的新内容为底；改了标题要 grep course/ 里的链接并在 CHANGELOG 列出。
- 整台机器只有一套 compose（项目名、端口固定，只有独立的 docker-compose 命令）；跑测试、起应用、跑压测之前先拿 compose 锁。
- Maven：make test MVN_ARGS='-s ~/.cache/fairdrop-maven/settings.xml'，路径只在命令行里用。
- 代码、文档、提交信息里不能出现公司名、公司邮箱、内网源、本机绝对路径、密钥；学号 HMAC 的 dev 默认值只能是明显的演示值。
- 测试不访问外网。
- 改表：schema.sql 写最终形态，改 fd_registration 的列要同时改 db/schema-sharded.sql；交可重复执行的迁移文件，新表加进 test-drop-tables.sql。
- 压测脚本只在 bench profile 上跑，用 bench/lib.sh 的 bench_begin、bench_end，在 bench/window.sh 的 skins 块里加校园抽签部分，在 bench/resume-metrics.yaml 里登记 campus-weighted 的指标。
- 前端照 web/ 现有写法；Playwright 走查补新页面。
- 文档中文、句子平实，不写金句，不写「不是 A，而是 B」这类对照句；没测过的数不写。
- 开工先跑 make test、make test-sharded、make test-concert、make web-test 记基线；交付前它们和 npm run e2e 全过，另跑校园外壳的测试子集（make test-campus）。更新 requirements.md（第 6 节补 CAMPUS-1、2、3、5）、database.md（4.10、4.1）、architecture.md 第 5 节、design.md、api.md、testing.md、frontend.md、benchmark.md、CHANGELOG.md。README 等 campus-checkin 合并后再挪。

## 先读
- docs/requirements.md 第 6 节（校园那一列和「外壳包不住的差异」）；docs/database.md 4.1（fd_drop_quota）、4.10；draw 包的 round_no、weight、轮次规则（轮次由 draw_at 定、冻结在轮次前 lead 完成）、复算脚本；concert-core 的外壳写法；payment-core 金额为 0 的订单。

## 范围
新外壳 campus（fairdrop.skin=campus）：学号绑定和资格；院系配额分桶；二次抽取；信用分表和抽签降权；dev 种子和前端外壳文件。签到、爽约和扣分事件在 campus-checkin。活动免费（价格 0）。

## 关键设计决定
- 学号认证（CAMPUS-1）：fd_student_binding（user_id、school_code、student_no_hash = HMAC、department_code、verified_at），学号格式按学校配置的正则校验，一个学号一个账号（uk (school_code, student_no_hash)），一个账号只绑一次；演示版不对接教务系统，文档写明只挡手误。CampusEligibilityPolicy：绑定了学号才能登记。
- 院系配额（CAMPUS-2）：fd_drop_quota（database.md 4.1，bucket_key = dept:<院系码>，quota）；草稿里配，各院系之和不超过款式总名额（应用校验），进配置快照（schemaVersion 加一）。CampusQuotaBucketing：桶 = 登记人的院系（登记时从绑定里取，写进首次受理记录和消息；fd_registration 加 bucket_key VARCHAR(64) NULL，潮玩、演唱会为空时按款式算）。
- 二次抽取（CAMPUS-3）：第二轮的抽签时间 draw_at_2 = draw_at + 配置的间隔（进配置快照），轮次按同样的规则由它定死。第一轮公布后，各院系没用完的名额（参与人数少于配额）汇总成一个桶，从全体第一轮没中签的人里再抽一轮：fd_draw 新的一行 round_no = 2，独立冻结名单、独立承诺和随机数轮次；复算脚本支持按轮次验证，并检查第二轮的名单等于第一轮没中签的人。
- 信用和降权（CAMPUS-5）：fd_user_credit（score 默认 100，0–100）；本模块建表和读取，扣分事件在 campus-checkin。冻结名单时把每人的信用分快照进 fd_draw_entry.weight，entries.csv 在 v2-weighted 下多一列 weight，进 list_hash。算法 v2-weighted 只用整数运算：份数 t = max(1, ceil(score / 20))（1–5 份），每条登记的分数取 HMAC(seed, drop_id:entry_ref:i)（i = 1..t）里最小的那个，再按 v1 的规则排序。实现者可以换公式，但必须只含整数运算，在 design.md 写清公式、为什么能逐条复现、各档的理论中签率比怎么算；不用依赖平台 ln 实现的公式。
- 订单和履约的衔接在 campus-checkin。
- dev 种子：fairdrop.skin=campus 时种子是一所学校、三个院系、两场讲座。

## 表
- database.md 4.10 的 fd_student_binding、fd_user_credit；4.1 的 fd_drop_quota；fd_registration 加 bucket_key VARCHAR(64) NULL（schema.sql 和 schema-sharded.sql）。

## 接口
- 用户：POST /api/users/me/student-binding；GET /api/users/me/credit（分数）。管理端：院系配额配置（草稿内）、二次抽取在开抽控制台显示第二轮。

## 前端
- web/src/skins/campus.ts；学号绑定页；抽签公示页显示两轮；管理端配额配置；信用分显示。

## 不做
- 对接教务系统；座位选择；信用申诉；信用跨学校；签到（campus-checkin）。

## 测试
- 校园外壳单独的测试上下文（make test-campus）：学号一号一绑；没绑学号不能登记；院系配额分桶抽签；二次抽取的名单等于第一轮没中签的人、承诺和轮次独立；信用分快照进哈希，冻结后改信用分不影响这一轮；v2-weighted 的 Java 和 Python 逐条一致（10 万条）；sharded profile 下登记和抽签通过；潮玩、演唱会外壳的测试不变。

## 压测脚本
- bench/campus-drill.sh --phase draw：造 3 个院系共 1 万条登记（信用分按固定分布，分布写进结果目录），第一轮加二次抽取，两轮都跑 verify_draw.py；按份数分档统计中签率，并按公式算出期望比值写进 score.json。冒烟用 1000 条。window.sh 的 skins 块加这一部分（3 次）。

## 验收标准

- fairdrop.skin=campus 能启动；潮玩、演唱会外壳的测试不变
- 学号一号一绑；没绑学号不能登记
- 按院系配额分桶抽签；二次抽取有独立的承诺和轮次，名单等于第一轮没中签的人，复算脚本按轮次验证通过
- 信用分快照进 entries.csv 和 list_hash，v2-weighted 只用整数运算，Java 和 Python 10 万条逐条一致
- bench/campus-drill.sh --phase draw 冒烟跑通并接进 window.sh 的 skins 块

## 要交付的压测或演练脚本（构建阶段只跑冒烟，不出正式数字）

bench/campus-drill.sh --phase draw：两轮抽签（含加权）的复算，各信用档的中签率和公式期望比值。构建阶段 1000 条冒烟。

## 对已有表和接口的改动

新表 fd_student_binding、fd_user_credit（database.md 4.10）、fd_drop_quota（4.1）；fd_registration 加 bucket_key VARCHAR(64) NULL（schema.sql 和 schema-sharded.sql）；配置快照 schemaVersion 加一（院系配额、第二轮时间）；entries.csv 在 v2-weighted 下多一列 weight；抽签多一个 algorithm_version v2-weighted；fd_draw 第一次用 round_no = 2。

## 这个模块要支撑的简历条目

最后统一压测时要靠这里的脚本测出下面的指标。脚本和数据口径要能直接测出它们。

### campus-weighted

- 草稿：【校园外壳，替换第 2 条】院系配额与信用降权抽签：学号认证一号一绑，按院系配额分桶抽签，剩余名额从第一轮没中签的人里二次抽取，两轮各有独立的承诺和随机数；爽约扣信用分，冻结名单时把信用分快照进名单哈希，按只含整数运算的公开公式降权，Java 和 Python 结果逐条一致。{1} 万条登记中，信用最低一档的中签率是满分一档的 {r} 倍，公式的期望是 {e} 倍。
- 指标：按份数分档（份数 = 公式按信用分算出的整数）统计各档中签率；r = 最低档中签率 ÷ 最高档中签率，3 次取范围；e = 按公式和名额解析计算（或 1 万次蒙特卡洛）得到的期望比值，写进 score.json。两轮复算逐条一致、二次抽取名单等于第一轮没中签的人是前提。
- 怎么测：w1 的 skins 块：应用以 fairdrop.skin=campus 启动，bench/campus-drill.sh --phase draw 3 次，3 个院系共 1 万条登记，信用分按固定分布（写进结果目录），第一轮加二次抽取，两轮都跑 verify_draw.py。结果在 bench/results/w1/skins/campus-draw-r<n>/。
- 脚本：bench/campus-drill.sh（campus-core 建抽签部分，campus-checkin 加签到部分）
- 面试官会追问：
  - 降权公式为什么只用整数？——答：浮点和 ln 在两种语言里可能不一致，按份数取多个 HMAC 分数的最小值，两边逐条一致
  - 二次抽取的承诺为什么要独立？——答：第二轮名单要等第一轮公布后才确定，必须单独冻结、单独选轮次
  - 信用分会不会被事后改？——答：冻结时快照进 entries.csv 和名单哈希
