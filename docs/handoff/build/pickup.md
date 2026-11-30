# 模块 pickup：门店分时提货、改约与核销

> **第四版里 pickup 是备选，排在最后；这份依赖已经砍掉的 antiscalper（D6），开工前由 Claude 重写，不要照这份做。** 重写时核销用的限流由 pickup 自己带；做了以后给 ai-cs 加改提货门店和时段两个工具（D8）。见 `docs/handoff/2026-11-30-plan-v4.md`。

- 依赖（必须已经合进 main）：payment-core
- 对应课程章节：第 17 章 提货预约与核销
- 需求编号：AUTH-5, PICK-1, PICK-2, PICK-3, PICK-4, PICK-5, PICK-6
- 规模：L

## 任务说明

## 通用约束
- 仓库在 ~/code/fairdrop。从最新的 main 拉分支 feat/pickup，做完 rebase 到 main，在本地合并，不推送。不改 course/ 下任何文件；README、docs 冲突时以 main 上的新内容为底；改了标题要 grep course/ 里的链接并在 CHANGELOG 列出。
- 整台机器只有一套 compose（项目名、端口固定，只有独立的 docker-compose 命令）；跑测试、起应用、跑压测之前先拿 compose 锁。
- Maven：make test MVN_ARGS='-s ~/.cache/fairdrop-maven/settings.xml'，路径只在命令行里用。
- 代码、文档、提交信息里不能出现公司名、公司邮箱、内网源、本机绝对路径、密钥；核销码的两个密钥 dev 默认值只能是明显的演示值。
- 测试不访问外网。
- 改表：schema.sql 写最终形态，交可重复执行的迁移文件（含改 CHECK），新表加进 test-drop-tables.sql；新 Redis key 前缀（geo:drop:、user:tokens:）登记进 TestStateReset。
- 压测脚本只在 bench profile 上跑，用 bench/lib.sh 的 bench_begin、bench_end，在 bench/window.sh 里加 pickup 块，在 bench/resume-metrics.yaml 里登记指标；构建阶段只冒烟。
- 前端照 web/ 现有写法，不放假数据和占位页面；Playwright 走查补新页面（用户、店员、管理端），重截受影响的截图。新加的前端依赖写精确版本。
- 文档中文、句子平实，不写金句，不写「不是 A，而是 B」这类对照句；没测过的数不写。
- 开工先跑 make test、make web-test 记基线；交付前 make test、make web-test、npm run e2e 全过。更新 README「功能」（「门店分时提货」挪到「已实现」）、requirements.md 状态、database.md、architecture.md、design.md、api.md、testing.md、frontend.md、benchmark.md、CHANGELOG.md。

## 先读
- docs/requirements.md 4.6、AUTH-5、PICK-1 到 PICK-6、第 2 节角色、待定 1、4、5；docs/database.md 2.2（门店经纬度为什么按 GEO 定）、4.1（fd_drop_store）、4.5；docs/design.md「登录和鉴权」（按路由模板判 ADMIN 的写法）。
- 代码：store/*、auth/LoginRequiredInterceptor.java、TokenStore.java、config/WebMvcConfig.java、user/UserRole.java、skin/FulfillmentMethod.java、skin/trendytoy/TrendyToyFulfillmentMethod.java、payment 包的订单、drop/DropChangeNotifier。

## 范围
参与发售的门店、附近门店、提货时段、预约和改约、核销码、店员角色和核销、爽约回收、提货期结束的未提货订单、压测。

## 关键设计决定
- 待定 1：管理员不拆角色，只加 STORE_CLERK。fd_user.role 的 CHECK 加 STORE_CLERK，UserRole 加枚举；fd_store_staff 绑定门店（一人一店）；登录时把 storeId 写进 token Hash；/api/store-staff/** 按路由模板要求 STORE_CLERK（照 /api/admin 的写法，路径花招的测试也照着补）。
- 解绑或改绑店员时让旧 token 失效：TokenStore 加用户到 token 的索引（Redis SET user:tokens:<userId>，登录时加、登出和过期时删），解绑时删掉这个店员的全部 token。测试覆盖：解绑后旧 token 调核销接口 401。
- 参与门店：草稿里选门店（fd_drop_store），发布后不可改，进配置快照（schemaVersion 加一）。提货期：fd_drop 加 pickup_starts_on、pickup_ends_on（DATE，可空；配置了参与门店时发布前检查要求两者都有且在 draw_at 之后，没配参与门店的发售发布规则不变）。
- 附近门店（PICK-1）：Redis GEO key geo:drop:<dropId> 放参与这场发售且启用的门店（发布时经 DropChangeNotifier 写，取消时删），GEOSEARCH … BYRADIUS … ASC；GEO 不可用或 key 不在时回退到库里参与门店的全量列表按直线距离排序（门店少）。前端用浏览器定位，拒绝授权时手选城市。
- 时段（PICK-2）：管理端按「门店 × 日期范围 × 每段时长 × 每段容量」批量生成 fd_pickup_slot，必须落在门店营业时间内、提货期内（应用检查）。
- 预约：订单 PAID 才能约；一个事务里 UPDATE fd_pickup_slot SET booked = booked + 1 WHERE id = ? AND booked < capacity，再插 fd_pickup_booking；一张订单一个预约（uk）；CHECK (booked <= capacity) 兜底。
- 改约（PICK-3）：一个数据库事务，按时段 id 从小到大 SELECT … FOR UPDATE 两个时段，新时段 booked < capacity 才继续，原时段减一、新时段加一、booking.slot_id 改、reschedule_count 加一；遇到死锁（MySQL 1213）自动重试至多 3 次，记重试次数指标；失败时事务回滚，原预约不变。不用 Redis 方案，理由写进 design.md（流量小、少一份要对账的数据）。
- 待定 5：爽约 = 时段结束后 30 分钟（可配）仍 BOOKED，定时任务条件更新为 NO_SHOW 并回收名额（booked 减一）；提货期内允许重新预约，和改约共用次数上限（默认 2 次）。
- 待定 4：提货期结束仍未核销的 PAID 订单，定时任务条件更新为 UNCLAIMED，不自动退款，管理端可见。
- 核销码（PICK-4）：码 = base32(HMAC-SHA256(码密钥, booking_id:code_version)) 取前 20 个字符（100 位），分组显示；库里存 code_hash = HMAC-SHA256(另一个密钥, 码)；用户每次打开页面服务端重算；换码 code_version 加一，旧码作废。前端同时显示二维码（用开源库生成，写精确版本）和分组的文本码作备用。不用雪花 ID 或订单号当码，原因写进 design.md。
- 核销（PICK-5）：店员 POST /api/store-staff/redemptions（body 带 code）：UPDATE fd_pickup_booking SET status = REDEEMED … WHERE code_hash = ? AND store_id = <token 里的门店> AND status = BOOKED；0 行统一 409 REDEMPTION_FAILED，同一个 detail；1 行在同一事务里插 fd_redemption、订单 PAID → FULFILLED。核销时间窗：时段开始前 30 分钟到结束后 30 分钟（可配），窗口外也回同一个失败码。核销接口按店员限频（复用 antiscalper 的限流，规则单列）。
- 外壳：TrendyToyFulfillmentMethod 第一次有调用方，订单 PAID 后告诉前端下一步是「预约提货」。

## 表
- database.md 4.1 的 fd_drop_store，4.5 的 fd_store_staff、fd_pickup_slot、fd_pickup_booking、fd_redemption；fd_reconcile_run 加 kind PICKUP_SLOT（时段计数和预约数的对账，每小时一次）。

## 接口和鉴权
- 用户：GET /api/drops/{id}/stores/nearby?lng=&lat=&radiusKm=；GET /api/drops/{id}/stores/{storeId}/slots?date=；POST /api/orders/{orderNo}/pickup（slotId）；PUT /api/orders/{orderNo}/pickup（改约）；GET /api/orders/{orderNo}/pickup（预约和核销码）；POST /api/orders/{orderNo}/pickup/code/rotate。
- 店员（STORE_CLERK）：POST /api/store-staff/redemptions；GET /api/store-staff/redemptions?date=。
- 管理端：发售的参与门店（草稿内）、时段批量生成和查看、店员绑定和解绑、提货报表（每店每日预约、核销、爽约、未提货）。

## 前端
- 用户端：订单详情里的「预约提货」：附近门店（定位或手选）、日期和时段格子（显示剩余）、预约、改约、核销码页（二维码加分组文本码，可换码）。店员端：/staff/redeem 输入核销码，显示成功或统一的失败提示，当天核销记录。管理端：发售编辑里选参与门店和提货期；时段管理页；店员管理页；提货报表。

## 不做
- 扫码硬件；动态码定时刷新；一人多店；快递。

## 测试
- 并发：容量 C 的时段 5C 人同时约，正好 C 人成功；两个人互换时段并发 200 次，没有未处理的死锁、计数和预约始终一致；改约到满的时段失败后原预约不变；同一个码并发核销 100 次只成功 1 次；别家门店的码、已核销的码、随机码都回同一个错误码和同一个 detail；店员接口的路径花招测试；解绑后旧 token 401；爽约回收和重新预约次数上限；提货期结束转 UNCLAIMED；GEO key 不在时回退到库。

## 压测脚本
- bench/pickup-race.sh：bench 接口造 N 张已付款订单、3 家门店各 10 个时段（容量 50）；N 人并发抢 3 个热门时段；500 对用户在两个时段间互相改约共 1000 次；100 个码各并发核销 100 次；随机码 1 万次只当冒烟；结束后 SQL 审计（超约、计数差、原预约丢失、核销成功数、死锁重试和最终失败次数），并记录「不存在的码」和「别家门店的码」两种失败的耗时分布（P50、P99）。冒烟用 N=200。window.sh 加 pickup 块，resume-metrics.yaml 登记指标（只进话术）。

## 验收标准

- STORE_CLERK 角色可用，/api/store-staff/** 只给店员，路径花招绕不过；店员只能核销本店；解绑后旧 token 失效
- 附近门店按距离返回参与这场发售且启用的门店；GEO 不可用时回退到库
- 并发预约不超过容量；互换改约并发测试里计数和预约始终一致、没有未处理的死锁
- 改约失败时原预约不变
- 同一个码并发核销只成功一次；各类失败返回同一个错误码和 detail；库里只存 code_hash；前端显示二维码和文本码
- 爽约回收名额、重新预约次数上限、提货期结束转 UNCLAIMED 都有测试
- 没配参与门店的发售发布规则不变（第 07 章不受影响）
- bench/pickup-race.sh 冒烟跑通并接进 window.sh 的 pickup 块

## 要交付的压测或演练脚本（构建阶段只跑冒烟，不出正式数字）

bench/pickup-race.sh：热门时段并发预约的超约数、互换改约的计数差和死锁重试、同码并发核销成功数、两类核销失败的耗时分布；随机猜码只当冒烟。构建阶段 N=200 冒烟。

## 对已有表和接口的改动

fd_user.role 的 CHECK 改为 IN ('USER','ADMIN','STORE_CLERK')（改 CHECK，取值只增不减）；fd_drop 加 pickup_starts_on、pickup_ends_on DATE NULL；配置快照 schemaVersion 加一（加参与门店）。新表 fd_drop_store、fd_store_staff、fd_pickup_slot、fd_pickup_booking、fd_redemption（database.md 4.1、4.5）。token Hash 多 storeId 字段，新增 user:tokens:<userId> 索引；WebMvcConfig 多一条 /api/store-staff 的路由规则。新错误码 REDEMPTION_FAILED。requirements 待定 1、4、5 改成已决定。
