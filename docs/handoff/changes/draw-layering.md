# draw-layering 改了什么

## 表和接口

本次沿用 draw-core 的表、列、迁移和配置。HTTP 路径、请求、响应、错误码、公示文件格式延续原约定。对外的 Java 入口和模块内的改动如下。

| 跨模块访问 | 现在的调用和数据归属 |
|---|---|
| 1. draw 用 drop 的 Mapper 读发售和款式 | `DropQueryService.requireInActiveSkin` 检查当前外壳，两种 `publishingView` 构造发布视图。持锁调用方直接传已读到的发售行。 |
| 2. 配置快照三列 | 三列仍归 draw 写。`DrawConfiguration.preview(long)` 和 `preview(PublishingDrop)` 按当前链参数算出现在发布会得到的快照。发布、预览都按款式 id 排序。 |
| 3. 公布修改发售状态 | `DropStateService.markDrawn` 条件更新 PUBLISHED → DRAWN，与抽签公布同一事务。 |
| 4. runner 读发售表 | `publishedClosedIds` 和 `statusesInActiveSkin` 提供当前外壳的截止场次与候选状态。draw 另查冻结窗口、抽签轮次和租约。锁内的 JOIN 从发售行只取配置快照。 |
| 5. 锁发售行 | `DropStateService.lockForUpdate` 加入调用方事务。冻结、改剔除名单、推进和 bench 提前截止都先锁发售。 |
| 6. 流式读取登记 | `registration.RegistrationScanService.scan` 在调用方事务内按场次打开游标，回调消费 `ScannedRegistration`，适配成 draw 的 `EntrySource.Registration`。 |
| 7. 发布和种子固定 | `AdminDropService.publish` 将同一个不可变的 `PublishingDrop` 传给有序钩子。bench 和 dev 在插入种子的事务中直接调 `DrawConfiguration.pinPublished`，重复固定已有哈希会抛异常。 |
| 8. bench 提前截止 | `DrawRoster.closeForBench` 锁行后检查冻结，调用 `DropStateService.shortenCloseForBench`，成功后清除配置哈希。由 READ_COMMITTED 事务一起提交，重建时沿用原链参数和提前量。 |
| 9. skin 依赖 draw 的快照类型 | `QuotaBucketing.quotaOf` 收到快照中的 `List<SkuQuota>`。潮玩只按款式分桶。 |

## 用到的模式

- **发布扩展点。** drop 定义 `PublishHook`，draw 的 `DrawPinHook` 在顺序 100 固定快照。业务检查可以在后续钩子否决整笔发布，快照与状态一起回滚。发布方只依赖自己的接口。
- **端口和适配器。** draw 定义流式输入端口 `EntrySource`。`RegistrationEntrySource` 接收 registration 游标回调，将行转换成抽签输入。冻结仍在原事务中读完整名册，登记 SQL 集中在拥有该表的模块。

## 行为与课程

- 第 5 章的模块图和分桶接口可对照此次实现。draw 依赖 drop、registration、skin，三个模块及其基础依赖都不引用 draw。第 9 章的分桶骨架在抽签阶段开始消费固定的款式名额。
- 第 7 章的发布事务可用作扩展点示例。条件更新先锁发售，校验后调用钩子，提交后才预热。第 12 章解释窗口预热时，这个提交顺序仍适用。
- 自动冻结使用应用时间加冻结余量，公示时间使用信标的应用时钟，租约比较留在数据库。课程核对公示文件时继续使用原 JSON、哈希和 CSV 向量。
- bench 下提前截止可重建快照。以后 ai-rule 接入后，对已有公告的场次这样操作，公告保留旧哈希，复算会报告不一致。

## 测试与提交

- 基线后端 271 项，本分支 `make test` 283 项，失败、错误、跳过均为 0，用时 4 分 20 秒。
- 两条金样路径均得到 `43e7daeddb46a0b0c4412dd7382d55764c613b576e7aeb6fb59ab67a1c590384`。公示文件在集成测试中通过在线和离线复算，四种篡改均被检出。独立 Python 套件通过 3 项。
- 迁移检查通过，新库及三份历史 schema 与当前建表结果一致。本分支前端 lint、类型检查和 60 项测试通过。
- 实现及事务回归在 `341ad4d`，余量临界点的候选断言在 `963bf3b`，到期查询收紧为显式时间参数在 `b51ce85`。
