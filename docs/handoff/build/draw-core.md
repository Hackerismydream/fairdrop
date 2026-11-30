# 模块 draw-core：可复算抽签：表、状态机、轮次承诺、打分、公示文件和复算脚本

- 依赖（必须已经合进 main）：cache
- 对应课程章节：第 14 章 可复算抽签
- 需求编号：DRAW-1, DRAW-2, DRAW-3, DRAW-4, DRAW-5, DRAW-6, ANN-2
- 规模：L

## 任务说明

## 通用约束
- 仓库在 ~/code/fairdrop。从最新的 main 拉分支 feat/draw-core，做完 rebase 到 main，在本地合并，不推送。不改 course/ 下任何文件；README、docs 冲突时以 main 上的新内容为底；改了标题要 grep course/ 里的链接并在 CHANGELOG 列出。
- 整台机器只有一套 compose（项目名、端口固定，只有独立的 docker-compose 命令）；跑测试、起应用、跑压测之前先拿 compose 锁（make 里的 lock 目标）。
- Maven：make test MVN_ARGS='-s ~/.cache/fairdrop-maven/settings.xml'，路径只在命令行里用。
- 代码、文档、提交信息里不能出现公司名、公司邮箱、内网源、本机绝对路径、密钥；HMAC pepper 在 dev 的默认值只能是明显的演示值。合并前 grep 一遍。
- 测试和 e2e 不访问外网：只用 FixedBeacon（本模块只做这一种随机数源；drand 在 draw-web 模块）。
- 改表：schema.sql 写最终形态，交 db/migrations/ 下可重复执行的迁移文件，新表按依赖顺序加进 test-drop-tables.sql；新对象沿用 docs/database.md 第 1 节约定，对已有表只做加法。
- 压测脚本只在 bench profile 上跑，用 bench/lib.sh 的 bench_begin、bench_end，在 bench/window.sh 里加 draw 块，在 bench/resume-metrics.yaml 里登记指标；构建阶段只冒烟，结果放 bench/results/local-*。
- 文档中文、句子平实，不写金句，不写「不是 A，而是 B」这类对照句；没测过的数不写。
- 开工先跑 make test、make web-test 记基线；交付前 make test、make web-test、npm run e2e 全过。更新 requirements.md 状态、database.md、architecture.md、design.md、api.md、testing.md、benchmark.md、CHANGELOG.md。README「功能」等 draw-web 合并后再挪。

## 先读
- docs/requirements.md 4.4、5.2、DRAW-1 到 DRAW-6、ANN-2、第 6 节（外壳的抽签差异）；docs/database.md 4.2（fd_draw、fd_draw_exclusion、fd_draw_result）、2.3、2.5、chk_drop_draw；docs/architecture.md 7.2、第 8 节；docs/design.md「开抽前检查」。
- 代码：registration/readiness/*（DrawReadinessService）、skin/QuotaBucketing.java、skin/trendytoy/TrendyToyQuotaBucketing.java、drop/AdminDropService.publish、DropStatus、drop/DropChangeNotifier（cache 模块）、bench/BenchController.java。

## 范围
剔除名单 → 冻结名单 → 承诺 → 取随机数 → 打分排序 → 写结果 → 公布；公示文件接口和公示日志；复算脚本；管理端开抽和剔除名单的接口；压测脚本。drand、用户查结果、前端页面在 draw-web。订单不在这里生成（payment-core 做）。

## 轮次和时间规则（关键）
- 轮次在发布时就定死：R = 链参数下第一个产生时间 ≥ draw_at 的轮次。轮次时间按 genesis_time + (round − 1) × period 算。链参数（链 hash、genesis、period）和 R 都进配置快照，所以进 config_hash，用户登记前就能看到。
- 冻结和承诺必须在第 R 轮产生前至少 lead 完成（fairdrop.draw.commit-lead，默认 10 分钟；test、bench 5 秒）。冻结时刻 freeze_at = R 的时间 − lead。DrawRunner 从 freeze_at 前一个余量起（fairdrop.draw.freeze-margin，小于 commit-lead，启动时校验；PR #11 审查 M2），只要开抽前检查 ready 就自动冻结并承诺，所以准时 ready 的发售在 freeze_at 以前承诺、用的是第 R 轮。余量不进快照，draw.json、复算脚本和哈希都不变。管理员也可以在 ready 之后提前点「立即冻结」。
- 到了 freeze_at 还没 ready（队列没排空等），等到 ready 再冻结，这时已经来不及赶第 R 轮：按公开规则顺延到「承诺时刻 + lead 之后的第一个轮次」，draw.json 里记 lateCommit=true 和原轮次 R，公示页显示「承诺迟到」。
- 承诺以后能不能取消（PR #11 审查 S1）不在本模块改：由 draw-layering 加扩展点 CancelHook、draw-api 实现（build/draw-api.md 第 23 节）。本模块保持现状。
- 不加新的发布规则（第 07 章的发布行为不变）。管理端编辑页在 draw_at 早于「截止 + 静置期 + lead + 余量」时给提示（余量见上，M2）。
- 不提供修改已发布发售 draw_at 的 bench 操作。BenchController.close 改截止时间时把 fd_drop.config_hash 置空（开抽时按库重算），轮次只看 draw_at，不受影响；design.md 写明这是 bench 专用的例外。
- 测试和压测建发售时直接把 draw_at 设成「截止 + 静置期 + lead + 余量 + 几秒」，FixedBeacon 的周期在 test、bench 下设 1–3 秒，用真实等待，不改时钟。

## 状态机
- fd_draw 每场发售每一轮一行，FROZEN → COMMITTED → SEEDED → DRAWN → PUBLISHED，每一步都是 UPDATE … WHERE id=? AND status=<当前状态>。冻结和承诺在同一个事务里完成（直接写到 COMMITTED，frozen_at、committed_at 都记）。
- 多实例：DrawRunner 每秒扫一遍没完成的 draw，先认领：UPDATE fd_draw SET runner_id=?, lease_until=NOW(3)+30s WHERE id=? AND status=? AND (lease_until IS NULL OR lease_until < NOW(3))，认领到的才往前推；任何一步失败，下一轮重试。
- 写结果：打分、排序后，结果插入（每批 1000 条）和改 DRAWN 放在同一个事务里（10 万行可以）；中途失败整个回滚，重试时没有残留。下一个事务把 fd_draw 改 PUBLISHED、fd_drop 条件更新为 DRAWN，提交后调 DropChangeNotifier.drawn。PUBLISHED 之前用户端看不到结果。
- 并发开抽：撞 (drop_id, round_no) 唯一键就返回已有的那一场。

## 冻结
- SELECT … FOR UPDATE 锁 fd_drop 这一行（剔除名单的增删也锁这一行），读剔除名单，按发售流式读 fd_registration（MyBatis Cursor）。读的入口抽成 EntrySource 接口，shard-route 模块会换成逐分片读。
- 名单存进新表 fd_draw_entry（drop_id、round_no、entry_ref、user_id、bucket_key、seats 默认 1、weight 可空），按 entry_ref 排序后批量写；公示文件和复算都以它为准，冻结以后登记表怎么变都不影响。
- entry_ref = HMAC-SHA256(fairdrop.draw.entry-pepper, drop_id:user_id) 取前 16 个十六进制字符。公示文件里只有 entry_ref，不出现 user_id。pepper 在配置里，dev 有演示默认值，其他环境从环境变量读。冲突时冻结失败并报错。
- 规范格式：entries.csv 每行 entry_ref,bucket_key,seats，按 entry_ref 升序，UTF-8，每行以换行符结尾，没有表头；exclusions.csv 每行 entry_ref,reason_code，同样排序。list_hash、exclusion_hash 是这两个文件字节的 SHA-256。格式写进 algorithm_version = v1 的说明。

## 配置哈希
- 新类 DropConfigSnapshot：schemaVersion、dropId、skin、opensAt、closesAt、drawAt、paymentWindowMinutes、skus（按 id 排序的 id、name、quota）、beacon（链 hash、genesis、period、round R）。规范 JSON（键排序、无空白、时间带 +08:00），SHA-256。
- 发布时算出来写进新列 fd_drop.config_hash（可空）；开抽时为空就按库现算并写回（发布后不可变，所以等价；本模块之前发布的发售也这样处理）。
- 后面的模块往快照里加字段时 schemaVersion 加一，旧发售的哈希不重算。ai-rule 模块的公告校验用同一个类。

## 随机数源
- 接口 BeaconSource；本模块实现 FixedBeacon：randomness = SHA-256(fixed:<配置的种子>:<round>)，只有当前时间 ≥ 这一轮的产生时间才返回（让「等随机数」这条路径在测试里是真的）；周期、genesis 可配。test、bench 默认用它。
- 取不到随机数时一直重试，不改承诺，不允许换源、换轮次。

## 打分
- seed = randomness（十六进制原样）；score = HMAC-SHA256(key = seed 的字节, msg = drop_id:entry_ref) 小写十六进制；每个桶按 score 升序、相同按 entry_ref，名次从 1 开始，前 K 名 won=true。K 来自 QuotaBucketing：给接口加 quotaOf(快照, bucketKey)，潮玩是款式的 total_quota。
- 桶只按款式分。「款式 × 门店」（REG-6）这次不做：提货门店在付款之后预约时选，requirements.md 里 REG-6 标「这次不做」并写原因。
- 给外壳留的字段：fd_draw 有 round_no（默认 1，唯一键 (drop_id, round_no)，校园二次抽取用）；fd_draw_entry 和 fd_draw_result 带 seats（演唱会按组抽）、weight（校园降权）。v1 算法 seats 恒为 1、忽略 weight。
- 结果：每个参与者一行，全量排名都存，不截断候补深度（requirements 待定 2 改成已决定）。内存：10 万条一次排序没问题，100 万条在已知的不足里写「没测」。

## 公示日志
- 新表 fd_draw_commit_log（seq 自增、drop_id、round_no、draw_json_sha256、prev_hash、entry_hash = SHA-256(prev_hash 加本条内容)、created_at），只追加，承诺事务里写一条。公开接口 GET /api/draws/log?after=<seq> 返回 JSON 行。
- design.md 写明能证明什么、不能证明什么：轮次由发布时的配置定，任何人可核；日志只追加带链，外部有人定期存档就能发现事后改写；没人存档时平台理论上能重写，这一点证明不了。

## 表（以 database.md 4.2 为底）
- fd_draw：加 round_no、beacon_chain、beacon_period_s、beacon_genesis、beacon_round、late_commit、runner_id、lease_until；唯一键 (drop_id, round_no)。
- fd_draw_exclusion：照 4.2。
- fd_draw_entry：新表；唯一键 (drop_id, round_no, entry_ref)、(drop_id, round_no, user_id)。
- fd_draw_result：加 round_no、entry_ref、seats、weight；唯一键 (drop_id, round_no, user_id)、(drop_id, round_no, bucket_key, bucket_rank)；score 按 entry_ref 算。
- fd_draw_commit_log：新表。
- fd_drop：加 config_hash CHAR(64) NULL。

## 接口和鉴权
- 管理端（ADMIN）：GET/POST/DELETE /api/admin/drops/{id}/draw/exclusions（冻结前才能改，reason_code 取 MULTI_ACCOUNT、RATE_ABUSE、MANUAL，note 不写个人信息）；POST /api/admin/drops/{id}/draw（立即冻结：没 ready 回 409 并写原因）；GET /api/admin/drops/{id}/draw（状态、每一步时间、人数、freeze_at、是否迟到、是否在等随机数）。
- 公开（@PublicApi，发售对当前外壳可见）：GET /api/drops/{id}/draw（draw.json：承诺字段、配置快照原文、链参数和轮次、lateCommit；SEEDED 之后有 randomness、seed；PUBLISHED 之后有各桶中签人数）；GET /api/drops/{id}/draw/entries.csv、exclusions.csv（COMMITTED 之后）；GET /api/drops/{id}/draw/results.csv（PUBLISHED 之后，每行 bucket_key,bucket_rank,entry_ref,score,won）；GET /api/draws/log。

## 复算脚本 tools/draw-verify/verify_draw.py
- 只用 Python 3 标准库。输入一个目录（四个文件）或 --base-url 加 --drop。
- 检查：list_hash、exclusion_hash；config_hash（对快照原文重算）；从快照里的 draw_at 和链参数算出 R，和快照里的 R 一致；lateCommit 为 false 时实际轮次等于 R，为 true 时实际轮次大于 R 并提示；seed 等于 randomness；逐条重算 score、名次、won，和 results.csv 比。--log 时下载公示日志校验链，并确认这一场的 draw.json 哈希在日志里。--online 留给 draw-web 实现（去 drand 核对这一轮）。
- 输出一致行数、第一处不一致、退出码。README 和 docs 写怎么用。
- tools/draw-verify/test_verify.py 用和 Java 相同的已知向量。

## 不做
- drand、用户查结果、前端页面（draw-web）；款式 × 门店分桶；服务端验 BLS 签名；生成订单；分片；申诉补偿。

## 测试
- 单元：规范化序列化、哈希、轮次计算、打分排名的已知向量（固定 seed 写死 3–5 条期望结果，Java 和 Python 用同一组）。
- 集成：登记 → 截止 → ready → 到 freeze_at 前一个余量自动冻结（lateCommit=false，beaconRound=R）→ 等随机数 → PUBLISHED 全流程；没 ready 时手动冻结 409；冻结后改剔除名单 409；到了 freeze_at 没 ready、之后才 ready 时顺延轮次并标 lateCommit；10 个并发冻结只有 1 行；两个 DrawRunner 同时扫只有一个认领到；DrawRunner 在每一步中途抛异常后重试能走完、结果不变、结果表没有残留；冻结后往登记表插行不影响名单；接口导出的四个文件用 verify_draw.py 复算一致；改 results.csv 一行、entries.csv 一行、draw.json 的 seed、公示日志一条，脚本都报错；FixedBeacon 未到轮次时间时停在 COMMITTED，到了继续；公布后 DropChangeNotifier.drawn 被调用、详情接口阶段变化；公示文件里没有 user_id。

## 压测脚本（bench/draw-bench.sh）
- 新的 bench-only 接口直接往 fairdrop_bench 批量插 N 条登记（用已有压测用户，两个款式），发售按上面的时间规则建好；等 ready、自动冻结、等随机数；记冻结、打分排序、写结果各段耗时和 seeded_at 到 published_at；导出四个文件跑 verify_draw.py --log；跑预设的篡改用例；10 个并发冻结请求。种子由应用启动参数给，脚本支持 --seed，换种子时重启应用。
- 冒烟用 1 万条跑一次。window.sh 加 draw 块（3 个种子各一次），resume-metrics.yaml 登记 draw-replay 的用时和三个前提（all-true）。

## 验收标准

- 一场发售从登记到 PUBLISHED 能自动走完，fd_drop 变成 DRAWN，详情接口阶段随之变化
- 轮次 R 在发布时写进配置快照和 config_hash；verify_draw.py 能从快照独立算出 R
- 到了 freeze_at 没 ready 时顺延轮次并标 lateCommit，复算脚本能识别
- entries.csv、exclusions.csv 的 SHA-256 等于 draw.json 里的 list_hash、exclusion_hash，config_hash 能由快照原文重算
- verify_draw.py 对接口导出的文件逐条复算一致；改结果、改名单、改 seed、改公示日志都让脚本退出码非 0；Java 和 Python 用同一组已知向量测试
- FixedBeacon 未到轮次时间时停在 COMMITTED，不换源不换轮次
- 10 个并发冻结只产生一行 fd_draw；两个 DrawRunner 只有一个认领；中途失败重试后结果不变且没有残留
- 公示文件里没有 user_id，只有 entry_ref
- fd_draw 有 round_no，fd_draw_entry、fd_draw_result 有 seats、weight
- bench/draw-bench.sh 冒烟（1 万条）跑通，接进 window.sh 的 draw 块

## 要交付的压测或演练脚本（构建阶段只跑冒烟，不出正式数字）

bench/draw-bench.sh：批量造 10 万条登记，用固定种子抽签，记冻结、打分排序、写结果各段耗时和取到随机数到公布的用时；导出公示文件跑 verify_draw.py（含公示日志）；跑篡改用例；10 并发冻结验证只抽一次。构建阶段用 1 万条冒烟。

## 对已有表和接口的改动

fd_drop 加 config_hash CHAR(64) NULL（发布时写；bench close 时置空），status 第一次有代码写 DRAWN（条件更新）。新表 fd_draw（在 database.md 4.2 基础上加 round_no、链参数、beacon_round、late_commit、runner_id、lease_until，唯一键 (drop_id, round_no)）、fd_draw_exclusion、fd_draw_entry、fd_draw_result（加 round_no、entry_ref、seats、weight）、fd_draw_commit_log。AdminDropService.publish 多算一个哈希，接口不变，发布规则不变。QuotaBucketing 加 quotaOf 方法。requirements.md 的 DRAW-4 分数定义、DRAW 的时间规则（轮次由 draw_at 定）、REG-6（这次不做）、待定 2（不截断）要改。

## 这个模块要支撑的简历条目

最后统一压测时要靠这里的脚本测出下面的指标。脚本和数据口径要能直接测出它们。

### draw-replay

- 草稿：可复算抽签：针对抽签结果由平台说了算、用户没法自证公平，发布时按抽签时间定死要用的 drand 公开随机数轮次并写进配置哈希，截止后在这一轮产生之前冻结名单、公布名单哈希，再用该轮随机数以 HMAC-SHA256 给每条登记打分、按款式取前 K 名，其余排成候补；公示文件加一个只依赖 Python 标准库的脚本，任何人都能复算出同一份名单。{10} 万条登记从取到随机数到公布用时 {x} 秒。
- 指标：抽签用时 = fd_draw.seeded_at 到 published_at（FixedBeacon，不含等随机数的时间），另记冻结、打分排序、写结果三段各自的用时；3 个种子取最小到最大。逐条一致、篡改检出、承诺先于轮次这三项是每次都必须成立的前提（draw-bench 里不成立就不写用时），只进话术和测试，不当简历数字。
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
