# 模块 antiscalper：反黄牛：多维限流与一次性购买资格

> **第四版砍掉了这个模块（计划 D6，11-30 定），不要照这份做。** pickup 真做时自带核销用的限流。见 `docs/handoff/2026-11-30-plan-v4.md`。

- 依赖（必须已经合进 main）：fcfs
- 对应课程章节：第 19 章 反黄牛：限流与两段式 token
- 需求编号：RISK-1, RISK-2（新编号：一次性购买资格）
- 规模：M

## 任务说明

## 通用约束
- 仓库在 ~/code/fairdrop。从最新的 main 拉分支 feat/antiscalper，做完 rebase 到 main，在本地合并，不推送。不改 course/ 下任何文件；README、docs 冲突时以 main 上的新内容为底；改了标题要 grep course/ 里的链接并在 CHANGELOG 列出。
- 整台机器只有一套 compose（项目名、端口固定，只有独立的 docker-compose 命令）；跑测试、起应用、跑压测之前先拿 compose 锁。
- Maven：make test MVN_ARGS='-s ~/.cache/fairdrop-maven/settings.xml'，路径只在命令行里用。
- 代码、文档、提交信息里不能出现公司名、公司邮箱、内网源、本机绝对路径、密钥。
- 测试不访问外网。新 Redis key 前缀（rl:、pass 所在的桶 key）登记进 TestStateReset。
- 压测脚本只在 bench profile 上跑，用 bench/lib.sh 的 bench_begin、bench_end，在 bench/window.sh 里加 pass 块，在 bench/resume-metrics.yaml 里登记指标；构建阶段只冒烟。
- 前端照 web/ 现有写法；Playwright 走查补新页面。
- 文档中文、句子平实，不写金句，不写「不是 A，而是 B」这类对照句；没测过的数不写。
- 开工先跑 make test、make web-test 记基线；交付前 make test、make web-test、npm run e2e 全过。更新 README「功能」（「反黄牛」挪到「已实现」）、requirements.md（RISK-1 拆成 RISK-1 限流、RISK-2 购买资格）、architecture.md、design.md、api.md、testing.md、frontend.md、benchmark.md、CHANGELOG.md。

## 先读
- docs/requirements.md 1.3（黄牛的背景）、RISK-1、5.2；docs/design.md 登录和鉴权、验证码限频的写法；fcfs 合并后的 design.md 先到先得一节、fcfs.lua 和桶的 hash tag。
- 代码：auth/*（验证码限频用的 SET NX EX）、fcfs 包的抢购接口、registration/RegistrationController.java。

## 范围
Redis Lua 多维限流、一次性购买资格（pass）的签发和消费、接进先到先得和登记、压测。

## 关键设计决定
- 限流算法：令牌桶，Redis Hash 存 tokens 和上次补充时间，时间用 Redis TIME；一个脚本里按 user、IP、device 三个维度依次判，任一维度没有令牌就 429 RATE_LIMITED 并带 Retry-After。单节点 Redis 下三个 key 在一个脚本里判；文档写明 Redis Cluster 下要按维度分开调用、会有少量多扣。规则按接口配置（fairdrop.ratelimit.rules：接口、维度、速率、桶容量）。
- Redis 出错或超时（比如切主期间）：限流放行（fail-open）并记指标，理由写进 design.md（限流是保护，不能因为它把正常登记变成 5xx）。
- IP 来源：只信 remoteAddr，或配置的可信代理之后 X-Forwarded-For 的最后一跳；客户端伪造的头不信。device：请求头 X-Device-Id（前端首次生成存 localStorage），只当一个维度，不当身份。
- 开关：fairdrop.ratelimit.registration-enabled、fairdrop.ratelimit.purchase-enabled、fairdrop.ratelimit.ip-enabled。bench profile 默认三者都关（压测客户端都在 127.0.0.1，统一压测 modes、drill 两块也要关掉登记限流）；pass 块单独打开，并在 bench profile 里把 X-Forwarded-For 当成可信来源模拟多 IP（只在 bench）。
- 两段式 pass（RISK-2）：POST /api/drops/{id}/passes（登录、实名、在开售前 N 分钟到停售之间、过限流）。签发处集中做限流和资格判断，抢购路径只剩一次 GETDEL 加扣减。同一用户同一发售同时只有一张有效 pass，新签发作废旧的。pass 是 128 位随机数的 base64url；Redis 存 sha256(pass) → userId，key 放在这个用户所在库存桶的 hash tag 里，PX = TTL。抢购请求头 X-Drop-Pass；fcfs.lua 在同一个脚本里 GETDEL 校验并扣库存；没有、过期、别人的、已用过的都回 403 PASS_INVALID（一个错误码）；pass 用掉之后即使售罄也算用过。fairdrop.pass.required-for-fcfs 默认 true（dev），bench 默认 false，pass 压测时打开。
- 登记：只接限流（每用户每发售每秒 5 次一类的规则），pass 可选（required-for-registration 默认 false）：抽签不比快，脚本抢先拿不到好处，写进 design.md。
- TTL 怎么定：签发时记签发时刻，抢购时记使用时刻。LoadGen 的合法流程加用户思考时间（领到资格后等一段对数正态分布的时间，默认中位数 3 秒、P99 20 秒，参数写进结果目录），在并发 500、请求排队的情况下统计签发到使用的间隔分布。文档写定 TTL 的方法：取间隔 P99 的 3 倍和 10 秒中较大的那个，并写明思考时间分布是假设的，不是真实用户的数据。默认 TTL 30 秒（配置）。
- 不做设备指纹、图形验证码、行为分析、黑名单自动封禁；design.md 照实写挡不住的情况（脚本两步都调、群控真机）以及靠什么缓解（签发处限流、实名）。

## 接口
- 新：POST /api/drops/{id}/passes。改：抢购接口读 X-Drop-Pass；登记和抢购接口可能回 429 RATE_LIMITED、403 PASS_INVALID。管理端 GET /api/admin/ratelimit/stats（各规则最近 5 分钟的放行、拒绝计数，Micrometer）。

## 前端
- 先到先得的抢购按钮先领资格再下单，资格有倒计时；429 显示「操作太频繁，X 秒后再试」；403 PASS_INVALID 提示重新领取。管理端限流统计页。前端生成并保存 X-Device-Id。

## 测试
- 令牌桶的补充和上限（用小速率加等待）；三个维度各自触发 429；伪造 X-Forwarded-For 不生效；Toxiproxy 禁用 redis-app 时限流放行、登记不变成 5xx；pass：没有、过期、别人的、重放都 403；同一 pass 并发 50 次只扣一次库存；新签发作废旧的；售罄时 pass 也被消费；bench profile 下已有压测脚本不受限流影响；test profile 放宽规则，已有登记测试不受影响。

## 压测脚本
- bench/pass-ttl.sh：先到先得发售、pass 开启、并发 500；合法流程「领资格 → 思考时间 → 抢购」，记签发到使用的间隔分布；TTL 取 5、15、30 秒轮换，统计合法用户因过期被拒的比例；攻击流量：无 pass、伪造 pass、重放已用的 pass、别人的 pass 各 1 万次，统计拿到 200 的次数（只当冒烟和话术）；再测一组单用户高频请求的 429 比例。冒烟：1 万人、并发 50、只跑 TTL 30 秒。window.sh 加 pass 块，resume-metrics.yaml 登记指标（只进话术）。

## 验收标准

- 令牌桶多维限流按配置生效，429 带 Retry-After；伪造 X-Forwarded-For 不能绕过
- Redis 不可用时限流放行，登记不出现 5xx
- pass 只能用一次，并发 50 次同一 pass 只扣一次库存；各种无效 pass 都回 403 PASS_INVALID；校验和扣库存在同一个 Lua 里
- bench profile 默认三类限流都关，已有压测脚本不受影响；modes、drill 两块能显式关掉登记限流
- design.md 写明 TTL 的定法（含思考时间分布是假设）、登记为什么不强制 pass、挡不住什么
- bench/pass-ttl.sh 冒烟跑通，接进 window.sh 的 pass 块

## 要交付的压测或演练脚本（构建阶段只跑冒烟，不出正式数字）

bench/pass-ttl.sh：带思考时间的合法用户签发到使用间隔分布、不同 TTL 下的过期误伤率；四类无效资格的直打成功数；单用户高频请求的 429 比例。构建阶段小规模冒烟。

## 对已有表和接口的改动

表结构不变。新增 Redis key：限流令牌桶、pass。fcfs.lua 多一步 pass 校验（同一脚本）。新接口 POST /api/drops/{id}/passes、GET /api/admin/ratelimit/stats；登记和抢购接口新增 429 RATE_LIMITED、403 PASS_INVALID。requirements 的 RISK-1 拆成两条。

## 这个模块要支撑的简历条目

最后统一压测时要靠这里的脚本测出下面的指标。脚本和数据口径要能直接测出它们。

### fcfs-failpath

- 草稿：先到先得的失败路径：针对超卖、Redis 扣了库存订单却没落库、抢到后马上查订单查不到，同一个 Lua 判开售、一人一单并扣库存，下单消息经 broker 确认才回「抢到了」，「我的订单」在落库前按 Redis 预留显示生成中，对账任务按订单补偿库存；库存分桶，桶空时跨桶调拨，不少卖。主轮中 kill -9 应用，对账后库存守恒差 {0}、提示抢到却没订单 {0} 人；抢到后马上查不到订单的次数从 {x} 降到 {0}。
- 指标：库存守恒差 = Σ(初始 + 调入 − 调出) − Redis 剩余 − 有效订单 − 在途预留；提示抢到却没订单 = 收到 200 PURCHASED 的用户里、对账和队列排空后库里没有订单的人数；读己之写失败 = 收到 200 之后立刻调「我的订单」没看到这一单（库里的订单或生成中）的次数，只查库和默认两种读法同轮配对；另报超卖（有效订单 − 初始库存，大于 0 即超卖）、重复（有多于一张订单的用户数）、少卖（需求大于库存时，主轮结束并对账后 Redis 各桶和总池剩余之和减去主轮结束后对账补回的数量），后三项要求都是 0，进话术。
- 怎么测：w1 的 fcfs 块：bench/fcfs-suite.sh（10 万用户、库存 1 万、8 个桶加 20% 总池、并发 200，每个 200 之后 LoadGen 马上查「我的订单」），「我的订单」只查库和默认两种读法交替各 3 次；另跑一档倾斜分布（一半用户落在同一个桶）3 次，专测调拨和少卖；bench/fcfs-kill-drill.sh 3 次（主轮第 20 秒 kill -9 应用、5 秒后拉起、跑完触发对账）。结果在 bench/results/w1/fcfs/。
- 脚本：bench/fcfs-suite.sh、bench/fcfs-kill-drill.sh（fcfs 模块）
- 面试官会追问：
  - 单机 Redis 上分桶有没有吞吐收益？——答：没有，分桶是给 Redis Cluster 准备的，这台机器只验证了正确性；要几个桶按单 key 扣减脚本的实测上限和目标峰值推算，写明是推算
  - 用户固定落在一个桶，他的桶先卖完了公平吗？——答：桶空时先从总池调、再按固定顺序从别的桶调，所有桶都空了才回售罄，倾斜分布下少卖是 0
  - 调拨分两步，中间挂了怎么办？——答：先在库里记调拨单 STARTED，对账按 Redis 两边实际值补齐
  - 收到 200 的人会不会被对账补偿掉？——答：200 的消息已被 broker 确认，最终会落库；对账只补偿超过宽限期、队列已排空仍没落库的预留
  - 脚本先领资格再下单怎么办？——答：资格只挡不领资格直打下单的请求；签发处按用户、IP、设备三个维度限流，账号要实名，挡不住群控真机，照实说
  - 资格的有效期怎么定？——答：按签发到使用间隔的 P99 定，压测里用的用户思考时间分布是假设的，照实说
  - 先到先得的订单超时不付，库存怎么回去？——答：关单写 outbox STOCK_RETURN，按订单 id 幂等加回原桶
