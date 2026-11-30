# 模块 concert-core：演唱会外壳（一）：同行人登记、一证一场、按组抽签

> **第四版砍掉了这个模块（场景改成最后写包装章），不要照这份做。** 见 `docs/handoff/2026-11-30-plan-v4.md`。

- 依赖（必须已经合进 main）：shard-route, draw-web
- 对应课程章节：第 22 章 换外壳：演唱会（登记和抽签部分）
- 需求编号：CONCERT-1（新：实名加一个同行人，一证一场一次）, CONCERT-2（新：场次×票档分桶、按组抽签同中同不中）
- 规模：L

## 任务说明

## 通用约束
- 仓库在 ~/code/fairdrop。从最新的 main 拉分支 feat/concert-core，做完 rebase 到 main，在本地合并，不推送。不改 course/ 下任何文件；README、docs 冲突时以 main 上的新内容为底；改了标题要 grep course/ 里的链接并在 CHANGELOG 列出。
- 整台机器只有一套 compose（项目名、端口固定，只有独立的 docker-compose 命令）；跑测试、起应用、跑压测之前先拿 compose 锁。
- Maven：make test MVN_ARGS='-s ~/.cache/fairdrop-maven/settings.xml'，路径只在命令行里用。
- 代码、文档、提交信息里不能出现公司名、公司邮箱、内网源、本机绝对路径、密钥；证件 HMAC 的 dev 默认值只能是明显的演示值。
- 测试不访问外网。
- 改表：schema.sql 写最终形态，改 fd_registration 的列要同时改 db/schema-sharded.sql；交可重复执行的迁移文件，新表加进 test-drop-tables.sql；新 Redis key 前缀登记进 TestStateReset。
- 压测脚本只在 bench profile 上跑，用 bench/lib.sh 的 bench_begin、bench_end，在 bench/window.sh 里加 skins 块（演唱会部分），在 bench/resume-metrics.yaml 里登记 concert-ident、concert-group 的指标。
- 前端照 web/ 现有写法；Playwright 走查补新页面。
- 文档中文、句子平实，不写金句，不写「不是 A，而是 B」这类对照句；没测过的数不写。
- 开工先跑 make test、make test-sharded、make web-test 记基线；交付前它们和 npm run e2e 全过（默认潮玩外壳），另跑演唱会外壳的测试子集（make test-concert）。更新 requirements.md（第 6 节补 CONCERT-1、2）、database.md（4.10）、architecture.md 第 5 节、design.md、api.md、testing.md、frontend.md（外壳）、benchmark.md、CHANGELOG.md。README 等 concert-fulfil 合并后再挪。

## 先读
- docs/requirements.md 第 6 节（三个外壳的差异和「外壳包不住的差异」）、1.3 演唱会出处；docs/database.md 4.10；docs/design.md「外壳扩展点」、登记链路、核对模式（含 walkfix 的重启豁免开关）；docs/frontend.md「外壳」。
- 代码：skin/* 和 SkinRegistry、skin/trendytoy/*、lua/register.lua、registration/RegistrationMessage.java、两个消费者、syncdb/*、draw 包的打分排序和 seats、tools/draw-verify/、web/src/skins/。

## 范围
新外壳 concert（fairdrop.skin=concert）：资格和分桶两个扩展点；同行人登记；一证一场；按组抽签和复算；dev 种子和前端外壳文件、登记面板的同行人表单；演练支持。

## 关键设计决定
- 扩展点：ConcertEligibilityPolicy（本人实名，同行人证件格式和校验位正确且不等于本人）；ConcertQuotaBucketing（桶 = 款式，款式表示「场次 · 票档」，名额是座位数）。履约扩展点在 concert-fulfil。
- 同行人登记：请求体加可选 companion（姓名、证件号，只校验格式和校验位，算 HMAC，明文不落库）。演唱会外壳用新脚本 register_group.lua：窗口、取消标记、去重位、首次受理、冷却、核对模式（含重启豁免开关）和 register.lua 一致，公共部分能抽就抽；另在同一个脚本里把本人和同行人的身份哈希 SADD 到 reg:{dropId}:ident（同一 hash tag），任一已在集合里就回 409 IDENTITY_ALREADY_REGISTERED（不说是谁）；首次受理记录带上同行人哈希，换同行人和换款式一样 409。RegistrationMessage 加可选 companionHash；消费者在同一个事务里写 fd_registration（新列 party_size TINYINT NOT NULL DEFAULT 1）和 fd_registration_identity（SELF、COMPANION 两行，uk (drop_id, identity_hash)）。分片下 fd_registration 在分片库、fd_registration_identity 在主库，仍在同一连接的本地事务里（shard-route 的做法）。
- 切主丢了 ident 集合时以库为准：消费端撞上同行人的唯一键（这个证件已被别的组用了），这一组仍然写入，但 party_size 记 1、fd_registration_identity 这一行记 status = CONFLICT（不占唯一键，实现者选具体做法）；已经回过 200 的登记不能消失；冲突数在开抽前检查里展示。SYNC_DB 模式在一个事务里插登记和身份，撞键回 409。演唱会外壳不支持 REDIS_STREAM 模式，启动时报错并说明原因。
- 按组抽签：entry = 一条登记，seats = party_size；algorithm_version v1-group：每个桶按分数排序，依次分配，剩余座位 ≥ seats 就中签，否则跳过这一组继续往下（同中同不中）；候补顺序是没中签的组按分数排。entries.csv 的 seats 列按实际值写。verify_draw.py 加这个算法，Java 和 Python 用同一组已知向量。
- dev 种子：fairdrop.skin=concert 时种子数据是一个场馆（一家门店）、两场演出、三个票档。
- LoadGen 加 --companion-ratio（一部分登记带同行人，证件号用明显虚构、校验位正确的格式生成），drill.sh 透传。

## 表
- database.md 4.10 的 fd_registration_identity（加 status）；fd_registration 加 party_size（schema.sql 和 schema-sharded.sql 都改）。

## 接口
- 登记请求体加 companion（可选）；/me 和「我的登记」带同行人打码信息。新错误码 IDENTITY_ALREADY_REGISTERED。

## 前端
- web/src/skins/concert.ts（文案、主题色、封面图形）；登记面板在演唱会外壳下显示同行人表单。

## 不做
- 选座；转赠和二级市场；按人数加权的抽签；组订单、退票、电子票（concert-fulfil）。

## 测试
- 演唱会外壳单独的测试上下文（make test-concert）：同行人和本人同证件 400；同一证件在两组 409；并发两组抢同一个同行人只成功一组；切主模拟后库里撞键按冲突处理、已回 200 的登记还在；按组抽签同中同不中、剩 1 座跳过 2 人组；v1-group 复算一致；REDIS_STREAM 下启动失败；sharded profile 下同行人登记通过；潮玩外壳的全部测试不变。

## 压测脚本
- bench/concert-drill.sh --phase draw：造 1 万组登记（一半带同行人），按组抽签，跑 verify_draw.py（v1-group），统计同组不同结果的组数、座位超发数、用时。
- bench/concert-audit.py：演唱会外壳下切主演练之后的审计（同一证件出现在两组的次数、冲突数）。
- 冒烟：1000 组跑一次 --phase draw；drill.sh 在演唱会外壳下用 1 万组、第 5 秒切主跑一次。window.sh 的 skins 块加演唱会部分（drill.sh BROKER_CONFIRM 3 次 + concert-drill --phase draw 3 次），标成可选、放在窗口最后。

## 验收标准

- fairdrop.skin=concert 能启动，资格和分桶扩展点生效；潮玩外壳行为和测试不变
- 同行人登记一个脚本里原子判两个身份；一证一场在 Redis 和库两层都挡住
- 切主后库里撞键时，已回 200 的登记不消失，冲突在开抽前检查里可见
- 按组抽签同中同不中，verify_draw.py v1-group 逐条一致
- sharded profile 下同行人登记和按组抽签通过
- bench/concert-drill.sh --phase draw 和演唱会外壳下的 drill.sh 冒烟跑通，接进 window.sh 的 skins 块

## 要交付的压测或演练脚本（构建阶段只跑冒烟，不出正式数字）

bench/concert-drill.sh --phase draw：按组抽签的同组不同结果数、座位超发数、用时，以及 v1-group 复算；演唱会外壳下的 drill.sh 切主演练加 bench/concert-audit.py。构建阶段小规模冒烟。

## 对已有表和接口的改动

新表 fd_registration_identity（database.md 4.10，加 status）；fd_registration 加 party_size TINYINT NOT NULL DEFAULT 1（schema.sql 和 schema-sharded.sql）。RegistrationMessage 加可选 companionHash，登记请求体加可选 companion（加法）。新脚本 register_group.lua 只在演唱会外壳用。抽签多一个 algorithm_version v1-group。新错误码 IDENTITY_ALREADY_REGISTERED。

## 这个模块要支撑的简历条目

最后统一压测时要靠这里的脚本测出下面的指标。脚本和数据口径要能直接测出它们。

### concert-ident

- 草稿：【演唱会外壳，替换第 1 条】实名登记与同行人：每个登记可带一位同行人，本人和同行人的证件哈希在同一个 Redis Lua 里原子去重（同一个 hash tag），同一证件一场只能出现一次，库里唯一索引兜底；登记经 RabbitMQ 落盘确认后才回成功，切主后只按库里的行回答成功，库里撞键时已回成功的登记保留、冲突进开抽前检查。演唱会外壳下切主演练 {3} 次，提示成功却不在名单 {0} 人，同一证件出现在两组 {0} 次。
- 指标：(1) 告诉了成功却不在名单里的人数，定义同 reg-confirm，在演唱会外壳下（一半登记带同行人）；(2) 同一证件出现在两组的次数 = fd_registration_identity 里 status 正常的行按 (drop_id, identity_hash) 分组多于 1 的组数；另报冲突数（库里撞键被记成冲突的组数）。
- 怎么测：w1 的 skins 块（可选，放在窗口最后，跑不完不影响潮玩简历；没跑这条保留占位）：应用以 fairdrop.skin=concert 启动，bench/drill.sh BROKER_CONFIRM 3 次（复制延迟 1000ms、第 20 秒切主、并发 200、10 万组、--companion-ratio 0.5），每次后跑 bench/concert-audit.py。结果在 bench/results/w1/skins/concert-drill-r<n>/。
- 脚本：bench/drill.sh 的 --companion-ratio、bench/concert-audit.py（concert-core 模块）
- 面试官会追问：
  - 本人和同行人两个证件怎么保证原子？——答：两个哈希在同一个 hash tag 下的集合里，一个脚本里先判后加
  - 切主丢了身份集合会怎样？——答：消费端撞唯一键时这一组照样写入、记成冲突、party_size 记 1，已回 200 的登记不消失，冲突在开抽前检查里展示
  - 为什么演唱会外壳不支持受理即成功的对照模式？——答：它没有确认点，同行人冲突无法按库裁决

### concert-group

- 草稿：【演唱会外壳，替换第 2 条】组队可复算抽签：截止后冻结名单并公布哈希，随机数轮次在发布时定死，用公开随机数以 HMAC 给每个登记组打分，按「场次 · 票档」分桶，同行人同中同不中，剩余座位放不下一组就跳到下一组；公开脚本可复算。{1} 万组登记（一半带同行人）抽签，同组结果不一致 {0} 组、座位超发 {0} 个，用时 {x} 秒。
- 指标：同组结果不一致 = 同一登记组的本人和同行人结果不同的组数（结果按组存，审计 SQL 核对电子票和订单）；座位超发 = Σ max(0, 中签组 seats 之和 − 票档座位数)；用时 = seeded_at 到 published_at。v1-group 复算逐条一致是前提。
- 怎么测：w1 的 skins 块：bench/concert-drill.sh 3 次，--phase draw，1 万组、一半带同行人，FixedBeacon，跑 verify_draw.py（v1-group）。结果在 bench/results/w1/skins/concert-draw-r<n>/。
- 脚本：bench/concert-drill.sh（concert-core 建抽签部分，concert-fulfil 加递补部分）
- 面试官会追问：
  - 跳过大组对大组公平吗？——答：v1-group 是公开规则，跳过的大组保留候补位置；不做按人数加权
  - 按组抽签和单人抽签的中签率有偏差吗？——答：大组在座位紧时吃亏，可以按话术给出演练里的分组中签率
