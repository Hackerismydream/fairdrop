# 模块 campus-checkin：校园外壳（二）：免费订单自动预约、动态码签到、爽约释放与扣分

> **第四版砍掉了这个模块（场景改成最后写包装章），不要照这份做。** 见 `docs/handoff/2026-11-30-plan-v4.md`。

- 依赖（必须已经合进 main）：campus-core
- 对应课程章节：第 23 章 换外壳：校园（签到和信用部分）
- 需求编号：CAMPUS-4（新：现场签到和爽约释放的 CAS）, CAMPUS-5（新：爽约扣分）
- 规模：M

## 任务说明

## 通用约束
- 仓库在 ~/code/fairdrop。从最新的 main 拉分支 feat/campus-checkin，做完 rebase 到 main，在本地合并，不推送。不改 course/ 下任何文件；README、docs 冲突时以 main 上的新内容为底；改了标题要 grep course/ 里的链接并在 CHANGELOG 列出。
- 整台机器只有一套 compose（项目名、端口固定，只有独立的 docker-compose 命令）；跑测试、起应用、跑压测之前先拿 compose 锁。
- Maven：make test MVN_ARGS='-s ~/.cache/fairdrop-maven/settings.xml'，路径只在命令行里用。
- 代码、文档、提交信息里不能出现公司名、公司邮箱、内网源、本机绝对路径、密钥。
- 测试不访问外网。
- 改表：schema.sql 写最终形态，交可重复执行的迁移文件，新表加进 test-drop-tables.sql；新 Redis key 前缀（checkin:）登记进 TestStateReset。
- 压测脚本只在 bench profile 上跑，用 bench/lib.sh 的 bench_begin、bench_end，在 bench/window.sh 的 skins 块里加签到部分，在 bench/resume-metrics.yaml 里登记 campus-checkin 的指标。
- 前端照 web/ 现有写法；Playwright 走查补新页面。
- 文档中文、句子平实，不写金句，不写「不是 A，而是 B」这类对照句；没测过的数不写。
- 开工先跑 make test、make test-sharded、make test-concert、make test-campus、make web-test 记基线；交付前它们和 npm run e2e 全过。更新 README「功能」（「演唱会、校园两个外壳」整条挪到「已实现」，「计划中」一节清空后删掉）、requirements.md（第 6 节补 CAMPUS-4）、database.md、architecture.md、design.md、api.md、testing.md、frontend.md、benchmark.md、CHANGELOG.md。

## 先读
- campus-core 合并后的 design.md 校园一节；payment-core 金额为 0 的订单；pickup 的 fd_pickup_booking 状态（BOOKED、REDEEMED、NO_SHOW）和店员角色；concert-fulfil 抽出的动态码工具类。

## 范围
CampusFulfillmentMethod = CHECK_IN；免费订单自动建预约；签到码和签到；爽约释放；信用事件和信用分更新；前端签到码页、信用分页、工作人员签到页、管理端报表；校园演练的签到部分。

## 关键设计决定
- 订单：金额 0，发订单时直接 PAID（payment-core 已支持）；付款后自动建一个预约（复用 fd_pickup_booking，场地当门店、活动时段当时段，容量 = 名额）。
- 签到（CAMPUS-4）：工作人员（STORE_CLERK 复用）扫学生的动态码（复用动态码工具）；签到是 BOOKED → REDEEMED 的条件更新，同一事务写 fd_credit_event(ATTENDED)，提交后 SETBIT checkin:{dropId}（偏移量用户 id，给统计用）。
- 爽约释放：开场 15 分钟（可配）后定时任务对未签到的做 BOOKED → NO_SHOW 条件更新，谁先成功算谁的；NO_SHOW 同一事务写 fd_credit_event(NO_SHOW, −10)，uk (user_id, drop_id, event_type) 一场只扣一次，fd_user_credit 在同一事务里更新（下限 0）。释放的座位不递补（活动已开始），只计数。

## 表
- database.md 4.10 的 fd_credit_event。

## 接口
- 用户：GET /api/orders/{orderNo}/checkin-code；GET /api/users/me/credit 加最近记录。工作人员：POST /api/store-staff/checkins。管理端：签到和爽约报表。

## 前端
- 签到码页（动态码刷新）；信用分页；工作人员签到页；管理端报表。

## 不做
- 信用申诉；跨学校信用；释放座位递补。

## 测试
- 校园外壳测试上下文：免费订单直接 PAID 并有预约；签到码只能用一次；签到和爽约释放并发 200 次，每个预约只有一个结果、只扣一次分；扣分后下一场冻结名单时的 weight 变化；潮玩、演唱会外壳的测试不变。

## 压测脚本
- bench/campus-drill.sh --phase checkin：3 轮，每轮 200 个预约在释放时刻前后 200ms 内同时发签到和触发释放，审计每个预约的结果唯一、每人每场最多扣一次分，并统计签到先成功、释放先成功各多少（两者都大于 0 这一轮才有效）。冒烟用 50 个预约。window.sh 的 skins 块加这一部分（3 轮）。

## 验收标准

- 免费订单直接 PAID 并自动建预约
- 签到和爽约释放并发时每个预约只有一个结果，一场只扣一次分
- README「计划中」一节的条目全部挪到「已实现」，这一节删掉
- bench/campus-drill.sh --phase checkin 冒烟跑通并接进 window.sh 的 skins 块

## 要交付的压测或演练脚本（构建阶段只跑冒烟，不出正式数字）

bench/campus-drill.sh --phase checkin：签到与爽约释放并发后的结果唯一性、扣分次数和两种先到的数量。构建阶段小规模冒烟。

## 对已有表和接口的改动

新表 fd_credit_event（database.md 4.10）。新增 Redis key checkin:{dropId}。新接口若干。

## 这个模块要支撑的简历条目

最后统一压测时要靠这里的脚本测出下面的指标。脚本和数据口径要能直接测出它们。

### campus-checkin

- 草稿：【校园外壳，替换第 3 条】签到与爽约释放：活动免费，中签即生成入场预约，学生出示定时刷新的动态码签到；签到和「开场后限时未签到即释放」都是带状态条件的 UPDATE，谁先成功算谁的，爽约扣分按（用户, 活动, 类型）唯一索引只扣一次。签到和释放并发 {3} 轮共 {600} 次，一个预约出现两种结果 {0} 个，重复扣分 {0} 次。
- 指标：两种结果 = 同一预约既有签到记录又有爽约记录的数量；重复扣分 = fd_credit_event 同一 (user, drop, type) 多于 1 的数量（唯一索引在，审计核对应用没有绕过）；另报每轮签到先成功、释放先成功各多少，两者都大于 0 这一轮才算数。
- 怎么测：w1 的 skins 块：bench/campus-drill.sh --phase checkin 3 轮，每轮 200 个预约在释放时刻前后 200ms 内同时发签到和触发释放，审计 SQL。结果在 bench/results/w1/skins/campus-checkin-r<n>/。
- 脚本：bench/campus-drill.sh（campus-checkin 模块）
- 面试官会追问：
  - 签到和释放同时到怎么办？——答：两边都是 BOOKED 起点的条件更新，只有一个能成功
  - 释放的座位为什么不递补？——答：活动已开始，只计数
