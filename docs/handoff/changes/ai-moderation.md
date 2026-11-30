# ai-moderation 黄牛帖识别与线索关联

## 表和接口

迁移 0008 新增 fd_post、fd_post_review、fd_scalper_link、fd_scalper_lead。fd_post 记录可见性、审核租约、自动和最终结论。fd_post_review 保留人工决策历史。fd_scalper_link 保存证据，fd_scalper_lead 保存本场登记人的复核状态。剔除原因增加 SCALPER_LEAD。

| 读者 | 入口和变化 |
|---|---|
| 粉丝 | 发售下可浏览晒单，帖子下可展开评论。实名后提交正文和请求编号，重试返回同一条。我的帖子显示 PUBLISHED、REVIEWING、REJECTED |
| 审核管理员 | 在 /api/admin/moderation 下检索帖子和人审、判定、改判、重新派发、查看统计或导出供人工评测用的 NDJSON |
| 抽签管理员 | /api/admin/drops/{id}/scalper-leads 返回候选证据。复核时提交所看到的状态和最新证据编号。剔除与撤销同抽签名单在一笔事务里生效 |
| 压测 | bench profile 的 post-eval 只返回同一条生产审核链的两个结果。独立工作区的 dev,bench 应用使用 bench 库和队列 |

详细字段、错误码和分页约定见 [API 文档](../../api.md)。

## 用到的模式

| 模式 | 类 | 放在这里的原因 |
|---|---|---|
| 责任链 | ModerationChain、RuleStage、ModelStage、KeywordStage、HumanStage | 生产和对照评测共用判定顺序。给 PostJudge 一个不可用结果即可走生产关键词降级路径 |
| 适配器 | GatewayPostJudge | 将网关的状态、结论、耗时和费用转成 PostJudge.Result，领域只处理自己的枚举和字段 |
| 仓储与端口 | PostRepository、ReviewRepository、LinkRepository、LeadRepository、UserDirectory、RegistrationLookup | 将 SQL、用户和登记查询放在基础设施。LeadRules 可独立计算待复核和证据撤销 |
| 状态迁移规则 | PostStatus、ReviewStatus、LeadStatus 与条件更新 | 旧状态参与写入，管理员和消费者同时操作时只产生一个有效结论 |
| 扩展点 | DrawReadinessContributor、ScalperLeadReadiness | 登记的开抽前检查可接收阻塞原因。DrawExclusionQuery 独立读取冻结与剔除，避免引入修改名单的服务 |
| 本地消息表 | fd_post.next_dispatch_at、PostDispatchService | 创建帖子和创建派发意图同事务。broker 确认失败延后再试 |
| 提交后事件 | ScalperEvidenceChanged、LeadSyncService | 审核事务提交后，专用线程读取新证据，再锁发售行更新线索。定时补扫覆盖事件未执行的情况 |

审核消费者调用 common 的 DependencyFailures.classify，并指定后台 MySQL 写入。库只读、语句超时、临时连接和锁冲突都会退避，恢复后再确认同一条消息。HTTP 调用方继续按 dep-timeouts 的请求口径分类。

## 给课程的改动

第 20 章“AI：黄牛帖识别与线索关联”可沿一条黄牛帖讲归一化、先发或先审、消息确认、租约和人审回流。电话变体由程序还原。模型只提供结构化结论。人审改判正常会撤销证据。冻结前的只读检查采用实时证据，能挡住复核剔除后证据已失效的账号。

第 14 章“可复算抽签”补充第四种剔除原因、线索复核入口和登记 readiness 扩展点。证据冻结以后才关联上的账号记 LATE。新的证据不会成为本轮的剔除项。

## 评测与演练

规则、提示词和 Schema 在 dev 集之后单独锁定，rulesCommit 为 `9081957d114a3f5cce9892900514d259c7741bf1`。冻结集由独立作者补入。lockedBeforeFrozen 由脚本核对 git 严格祖先关系。人审导出和本机运行结果不进入仓库。

posts 评测从本轮回执校验过的 JAR 加载 v1 规则。普通应用可配置规则目录。human 导入把合并后的内容暂存在目标同目录，再原子替换 `human.jsonl`。写入或替换失败时会清理暂存文件，进程强制终止留下的 `.human-import-*.tmp` 也受 Git 忽略。

`bench/ai/moderation-drill.sh --smoke` 在共享 compose 锁内对账五段，结果写入本地窗口的 drill-summary.json。该运行标为“冒烟，不上简历”。正式召回、误伤、开售登记 P99 和模型成本由协调人在统一窗口填写。

第 20 章的人工推翻统计按每次改判前的有效结论归因。`human.rejudgedByStage` 的 RULE、MODEL、KEYWORD 分别计首次推翻该自动终局；已有人工结论的每次改判计入 HUMAN。模型 UNSURE 后的首次人工处理计在 byReason，之后的改判才计在 HUMAN。发帖派发的整批时限覆盖同步发送和确认，迟到回调仅影响该批的临时结果。正式 posts 区间需要同一冻结数据的三个独立有效真调回执；生产超时轮另报。
