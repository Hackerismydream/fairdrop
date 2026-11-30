# 模块 draw-layering：draw-core 合并后的跨模块调整

| 模块 id | 依赖（合并前必须在 main 上） | 迁移文件 | 分支 |
|---|---|---|---|
| draw-layering | draw-core | 无 | `feat/draw-layering` |

计划 D14（11-30 定）。范围以 `_architecture.md` 第七节为准，这份说明把那一节落到类和方法。

- **只调跨模块的部分，不改行为。** 改完以后，draw-core 的测试除了第 8 节点名的两处调用，断言一条都不改，全部通过。
- **另外加一个扩展点 `CancelHook`**（4.11，协调人 11-30 加，PR #11 审查 S1）：只加接口和调用，没有实现，行为不变；承诺以后的取消规则由 draw-api 实现。
- **draw-core 合并时会带上 M2**（PR #11 审查：自动冻结从 `freeze_at` 前一个余量开始）。4.4 搬到期扫描时照 main 上的条件原样搬，余量不能丢。
- **draw 内部不分四层。** draw 照 `_architecture.md` 第三节「还没分层的现有模块」对待，和 D13 一起搬。draw-api、payment、ai-rule 照旧 import `com.fairdrop.draw.X`。
- **对照的代码是 PR #11 的 `257b94a`。** 动手前在 main 上重新 grep 第 3 节列的每一处；对不上的写进 PR 描述「说明里的缺口」。

## 1. 要解决的问题

draw-core 写在 `_architecture.md` 之前，留下了九处跨模块访问。最要紧的是两个环和一处越界读表：

- **drop ↔ draw。** `AdminDropService.publish` 在发布事务里直接调 `DrawConfiguration.pin`，draw 又用 drop 的 Mapper、直接改 `fd_drop.status`。
- **draw ↔ skin。** #11 让 `skin.QuotaBucketing.quotaOf` 收 `draw.DropConfigSnapshot`，draw 又 import `skin.SkinRegistry`。drop 本来就 import `skin.SkinRegistry`，所以只打断 drop → draw 还不够：drop → skin → draw → drop 这条环还在。`_architecture.md` 第七节的表漏了这一处，这里作为第 9 处补上。
- **draw 读 registration 的表。** `RegistrationCursor` 在 draw 包里直接读 `fd_registration`。

后面要做的 draw-api、payment、ai-rule、ai-moderation 都要往 drop 的发布事务里挂东西，或者读 draw 的类。先把这几处理顺，它们就照 `_architecture.md` 第三节的三种入口写，不用各自绕。

## 2. 不做

- draw 内部分层：SQL 抽仓储、domain 定接口。D13 一起做。
- 搬包、改包名：D13 一起做。
- 现有的两个环 drop ↔ registration、drop ↔ skin：D13 一起打断。这次只保证 draw 不在任何环上。
- 改表、加迁移、改接口路径和响应、改错误码。
- 改 draw-core 的时间来源：凡是原来用数据库 `NOW(3)` 的比较，改完还用 `NOW(3)`。

## 3. 现状（`257b94a`）

| # | 跨模块访问 | 在哪 | 处理（第几节） |
|---|---|---|---|
| 1 | 用 drop 的 Mapper 读发售 | `AdminDrawController.exclusions` 用 `DropMapper.selectById`；`DrawRoster.lock` 用 `DropMapper.lockById`；`DrawConfiguration.load` 用 `DropSkuMapper.selectByDropId` | 4.2、4.3、4.10 |
| 2 | 写 `fd_drop` 上 draw 加的三列 | `DrawConfiguration.save` 写 `config_snapshot`、`config_hash`、`draw_freeze_at` | 保留 |
| 3 | 改 `fd_drop.status` | `DrawRunner.step` 的 `DRAWN` 分支：`UPDATE fd_drop SET status='DRAWN' WHERE id=? AND status='PUBLISHED'` | 4.2 |
| 4 | 读 `fd_drop` 上 drop 的列 | `DrawRunner.tick` 两条扫描 SQL JOIN 或直接查 `fd_drop`，用到 `skin`、`status`、`closes_at`；`DrawRunner.step` 读输入的 SQL JOIN `fd_drop` 只读 `config_snapshot` | 4.4 |
| 5 | 锁发售行 | `DrawRoster.lock` → `DropMapper.lockById`（`SELECT * FROM fd_drop WHERE id=? FOR UPDATE`） | 4.2 |
| 6 | 读 registration 的表 | `draw.RegistrationCursor`：`SELECT user_id,sku_id FROM fd_registration WHERE drop_id=?`，流式游标 | 4.5 |
| 7 | drop、bench、dev import draw | `AdminDropService.publish`、`BenchController.create`、`DevDataInitializer` 调 `DrawConfiguration.pin(Drop, List<DropSku>)` | 4.1、4.8 |
| 8 | drop 碰 draw 的表和列 | `DropMapper.benchClose`：`NOT EXISTS (SELECT 1 FROM fd_draw …)`，还把 `config_hash` 置空 | 4.7 |
| 9 | skin import draw | `QuotaBucketing.quotaOf(DropConfigSnapshot, String)`、`TrendyToyQuotaBucketing` | 4.9 |

不算跨模块问题、这次不动的：

- draw 调 drop 的 `DropQueryService.requireVisible`、`DropChangeNotifier.drawn`，调 registration 的 `DrawReadinessService.check`，调 skin 的 `SkinRegistry`。这些都是调对方的服务。
- draw 把 `Drop`、`DropSku`、`DropStatus` 当只读值用（`_architecture.md` 第三节允许）。

## 4. 改法

### 4.1 `PublishHook`（第 7 处）

签名照 `_architecture.md` 第七节，放在 `com.fairdrop.drop`：

```java
public interface PublishHook {
    void onPublishing(PublishingDrop drop);
}

public record PublishingDrop(long id, String skin, LocalDateTime opensAt, LocalDateTime closesAt,
                             LocalDateTime drawAt, int paymentWindowMinutes, List<Sku> skus) {
    public record Sku(long id, String name, int totalQuota) {}

    /** 用发布事务里刚读出的行建；skus 按 id 升序。 */
    public static PublishingDrop of(Drop drop, List<DropSku> skus) { … }
}
```

- `PublishingDrop.of` 里按 id 升序排一次，方便钩子读。`DropConfigSnapshot.of` 照旧自己再排，不依赖调用方排好：record 的构造器谁都能调。
- `skus` 用 `List.copyOf` 存一份不可变的：同一个视图要依次传给几个钩子，前一个改不了后一个看到的。
- `AdminDropService` 构造参数里的 `DrawConfiguration` 换成 `List<PublishHook> hooks`。Spring 注入 `List` 时按 `@Order` 排序；没有实现时是空列表。
- `publish` 事务里，`checkPublishable(drop, skus, now())` 通过以后，原来调 `drawConfiguration.pin(drop, skus)` 的那一行改成：
  ```java
  PublishingDrop view = PublishingDrop.of(drop, skus);
  for (PublishHook hook : hooks) hook.onPublishing(view);
  ```
  位置不变：条件更新成 `PUBLISHED`、`checkPublishable` 之后，事务提交之前；预热登记窗口还在提交之后。
- draw 加 `DrawPinHook implements PublishHook`（`@Component`、`@Order(100)`，包内可见），调 `DrawConfiguration.pin(PublishingDrop)`。
- 钩子抛 `BizException` 时，`tx.execute` 回滚，发售还是 `DRAFT`，错误码原样回前端。这是 Spring 事务的现有行为，不用另写处理。
- 钩子的两条约定，写进 `PublishHook` 的 Javadoc（`_architecture.md` 第七节同步）：
  - 必须加入发布事务，不能 `REQUIRES_NEW`。新事务去改 `fd_drop` 或锁发售行，会等外层事务持有的锁，一直等到锁等待超时。
  - 钩子要锁自己的表时，发售行在前、自己的行在后（发布事务一开始的条件更新已经锁了发售行）。别的模块的事务要同时锁发售行和自己的行，也是发售行在前。比如 ai-rule 的公告事务如果先锁公告、再锁发售，就会和发布事务（先锁发售、再写公告）成环。

### 4.2 drop 新加的方法（第 1、3、5 处）

新类 `com.fairdrop.drop.DropStateService`（`@Service`），三个方法都加入调用方的事务，不另开事务：

```java
/** 在调用方事务里锁发售行。没有这场发售时返回 null。不查外壳，调用方自己查。 */
@Transactional(propagation = Propagation.MANDATORY)
public Drop lockForUpdate(long dropId)      // 内部调 DropMapper.lockById

/** PUBLISHED → DRAWN 的条件更新。改到返回 true，状态不对返回 false。 */
@Transactional(propagation = Propagation.MANDATORY)
public boolean markDrawn(long dropId)       // UPDATE fd_drop SET status='DRAWN' WHERE id=? AND status='PUBLISHED'

/** bench 专用：PUBLISHED 且新截止时间更早时改 closes_at。改到返回 true（4.7）。 */
@Transactional(propagation = Propagation.MANDATORY)
public boolean shortenCloseForBench(long dropId, LocalDateTime closesAt)   // DropMapper.benchShortenClose
```

- `MANDATORY`：没有外层事务就抛 `IllegalTransactionStateException`。锁和状态迁移离开调用方的事务都没有意义，用它把「必须在调用方事务里」写死。
- `markDrawn`、`benchShortenClose` 的 SQL 加进 `DropMapper`，和 `publishDraft`、`cancel` 放在一起。

`DropQueryService` 加五个只读方法（`publishingView` 有两个重载）：

| 方法 | 做什么 | 给谁用 |
|---|---|---|
| `Drop requireInActiveSkin(long dropId)` | 存在且属于当前外壳，任何状态都行；否则 404 `DROP_NOT_FOUND` | `AdminDrawController.exclusions`（4.10） |
| `PublishingDrop publishingView(long dropId)` | 读发售行和款式，`PublishingDrop.of` 建好返回。任何状态都行，草稿也行；没有这场发售时 404 `DROP_NOT_FOUND`。不加锁；不查外壳，和管理端的 `detail` 一样，要查外壳的调用方自己查 | `DrawConfiguration.preview(long)`、`pinPublished`（4.3） |
| `PublishingDrop publishingView(Drop drop)` | 用调用方手里的发售行（比如刚 `lockForUpdate` 出来的）加上款式建视图，不再读发售行 | `DrawConfiguration.load`（4.3） |
| `List<Long> publishedClosedIds()` | 当前外壳、`PUBLISHED`、`closes_at <= NOW(3)` 的发售 id | `DrawRunner.tick` 的到期扫描（4.4） |
| `Map<Long, DropStatus> statusesInActiveSkin(Collection<Long> ids)` | 这些 id 里属于当前外壳的，各自的状态；不在当前外壳或不存在的不出现在结果里；`ids` 为空返回空表、不查库 | `DrawRunner.tick` 的待办扫描（4.4） |

draw 里对应的改动：

- `DrawRoster` 构造参数里的 `DropMapper` 换成 `DropStateService`。`lock(id)` 改调 `lockForUpdate(id)`，外壳检查和 `DROP_NOT_FOUND` 留在 `lock` 里不变。
- `DrawRunner.step` 的 `DRAWN` 分支：`UPDATE fd_drop …` 换成 `dropState.markDrawn(w.dropId)`，返回 false 时照旧抛 `IllegalStateException("公布时发售状态已变")`。
- 先锁发售、再锁抽签的顺序不变。`step` 里 `roster.lock` 在前、`FOR UPDATE` 读 `fd_draw` 在后，取消和冻结也是先锁发售行。

### 4.3 `DropConfigSnapshot` 和 `DrawConfiguration`（第 1、7 处）

`DropConfigSnapshot.of` 只留一个签名，收 `PublishingDrop`：

```java
public static DropConfigSnapshot of(PublishingDrop drop, BeaconSource.Chain chain, long leadMillis)
```

- 原来收 `(Drop, List<DropSku>, …)` 的那个删掉，`DropConfigSnapshot` 不再 import drop 的实体。
- 算法不变：款式按 id 排序，`Sku(id, name, quota)` 的 `quota` 取 `totalQuota`；时间格式、轮次算法都不动。
- **金样不变，并且覆盖 `PublishingDrop.of`。** 这次在哈希路径上新加的代码是 `PublishingDrop.of(Drop, List<DropSku>)` 这段映射，映射错一个字段配置哈希就变了。`DrawAlgorithmTest` 那条快照测试保留原来的输入（那个 `Drop` 和 `[乙, 甲]` 两个 `DropSku`），断言两条路径：
  1. `PublishingDrop.of(drop, [乙, 甲])` 再 `DropConfigSnapshot.of`：得到原样的 JSON 原文和哈希 `43e7daeddb46a0b0c4412dd7382d55764c613b576e7aeb6fb59ab67a1c590384`，测映射；
  2. 用 `PublishingDrop` 的构造器直接传乱序的款式，再 `DropConfigSnapshot.of`：得到同一个哈希，测 `DropConfigSnapshot.of` 自己会排序。

  期望的 JSON 和哈希一个字节都不改。第 1 条过了，说明对这份输入，新路径算出的配置哈希和改之前一样。别的测试（`preview` 等于发布时的哈希、`verify_draw.py` 复算）都是新代码和新代码比，补不上这一条。

`DrawConfiguration` 的入口，都经 `DropConfigSnapshot.of(PublishingDrop, …)` 这一个构造入口：

| 方法 | 可见性 | 谁调 | 做什么 |
|---|---|---|---|
| `DropConfigSnapshot preview(PublishingDrop drop)` | public | ai-rule 的发布门槛（从钩子拿到的 `PublishingDrop` 算当前哈希） | 只算不写：用当前的链参数和 `commit-lead` 建快照返回 |
| `DropConfigSnapshot preview(long dropId)` | public | ai-rule 校验草稿时 | `drops.publishingView(dropId)` 读出来，转给 `preview(PublishingDrop)`。对已发布的发售，它算的是「现在发布会得到的哈希」，不是已经固定的那个，以 `fd_drop.config_hash` 为准 |
| `pin(PublishingDrop drop)` | 包内 | `DrawPinHook` | `preview(drop)` 算出快照，再写三列。和现在的 `pin` 一样 |
| `pinPublished(long dropId)` | public | bench、dev 的种子数据（4.8） | 先用 draw 自己的 SQL 读这场的 `config_hash`（draw 的列），不是 null 就抛 `IllegalStateException("发售已经固定过快照")`；再 `drops.publishingView(dropId)` 读出来，调 `pin`。种子发售刚插进来，这一列本来是 null，不改行为；挡住的是对已固定、已冻结的发售误调，那样会改写快照，复算对不上 |
| `load(Drop locked)` | 包内 | `DrawRoster.freeze`、`DrawPublication.document` | 照旧，三种情况：<br>① 有完整快照：校验后返回；<br>② `config_hash` 被 bench 置空的：`save(DropConfigSnapshot.of(view, old.beacon().chain(), old.commitLeadMillis()))`，按新截止时间、**原**链参数和**原**提前量重建，不经过 `preview`、`pin`（它们用的是当前配置）；<br>③ 从没固定过的：调 `pin(view)`。<br>②③ 的 `view` 用 `drops.publishingView(locked)` 建，不再用 `DropSkuMapper` |

- `load` 仍然收调用方锁出来的 `Drop`，用这一行建视图，不按 id 重读。原因：`DrawPublication.document` 在加锁之前已经用 `requireVisible` 读过同一行，同一个事务里 MyBatis 的一级缓存会把同一条语句、同样参数的结果再返回一次，按 id 重读拿到的是加锁前的旧行。
- `DrawConfiguration` 构造参数里的 `DropSkuMapper` 换成 `DropQueryService`。
- **为什么要一个构造入口、`preview` 为什么在这里加**（#9、#13 复核第五节第 3 条）：ai-rule 校验草稿时算的配置哈希，要和发布时 draw 写进 `fd_drop.config_hash` 的一样，否则每次发布都回 `ANNOUNCEMENT_STALE`。两边如果一条从 `PublishingDrop` 算、一条从 `Drop`、`DropSku` 算，排序或字段只要差一处就对不上。所以只留一个构造入口，两个 `preview` 也在这次加上：ai-rule 校验草稿时用 `preview(long)`，发布门槛里用 `preview(PublishingDrop)`。`ai-rule.md` 第 1 节原来写「ai-rule 在 draw 里加 `preview`」，ai-rule 派单前的小 PR 里改成直接用这里的。

### 4.4 `DrawRunner` 的三条 SQL（第 4 处）

**到期扫描**（`tick` 第一条）。原来一条 SQL 同时看 drop 的列、draw 的列和 `fd_draw`。拆成两步：

1. `ids = drops.publishedClosedIds()`。外壳、状态、截止时间归 drop 判断，比较用数据库的 `NOW(3)`。
2. `ids` 为空就跳过；不空时 draw 只用自己的列再筛：
   ```sql
   SELECT d.id FROM fd_drop d
   WHERE d.id IN (:ids)
     AND (d.draw_freeze_at IS NULL OR d.draw_freeze_at <= NOW(3))
     AND NOT EXISTS (SELECT 1 FROM fd_draw x WHERE x.drop_id = d.id AND x.round_no = 1)
   ```

结果和原来一样，后面逐个 `roster.freeze(id, true)` 不变。

**M2 以后的到期条件。** draw-core 合并前会把自动冻结改成从 `freeze_at` 前一个余量开始（`fairdrop.draw.freeze-margin`，PR #11 审查 M2），上面的 `d.draw_freeze_at <= NOW(3)` 会跟着变，`freeze()` 里自动冻结的判断也一样。上面的 SQL 是 `257b94a` 的样子，拆的时候照 main 上合并后的条件原样搬：余量丢了，自动冻结就又回到每场都迟到。这两步提成 `DrawRunner` 的包内方法 `List<Long> dueIds()`，测试直接断言它返回的列表（第 8 节）。

**待办扫描**（`tick` 第二条）。原来 JOIN `fd_drop` 看外壳和发售状态。改成先从 `fd_draw` 取候选，再问 drop：

1. draw 只查自己的表：
   ```sql
   SELECT x.id, x.drop_id, x.round_no, x.status FROM fd_draw x
   WHERE (x.status IN ('COMMITTED','SEEDED','DRAWN') OR (x.status = 'PUBLISHED' AND x.notified_at IS NULL))
     AND (x.lease_until IS NULL OR x.lease_until < NOW(3))
   ```
2. `statuses = drops.statusesInActiveSkin(候选的 drop_id)`。
3. 在 Java 里留下和原 SQL 条件相同的行：发售在 `statuses` 里，并且
   - 发售是 `PUBLISHED`、抽签状态是 `COMMITTED`、`SEEDED`、`DRAWN` 之一；或者
   - 抽签状态是 `PUBLISHED`（第 1 步已经限定了还没通知），发售状态不限。

   `Work` 记录不变。三步提成包内方法 `List<Work> pending()`，测试直接断言它返回的列表（第 8 节）。

候选集是「还没走完」的抽签，第 1 步不分外壳。取消后留在 `COMMITTED` 的抽签行会一直出现在候选里、在第 3 步被滤掉，和原来一样不推进。按现在的数据量没有影响。

**`step` 读输入**（`step` 里的 `FOR UPDATE`）。这条 JOIN `fd_drop` 只读 `config_snapshot`，是 draw 自己加的列，符合第 2 处的规矩，不改。`FOR UPDATE` 顺带也锁了 `fd_drop` 那一行，但前面 `roster.lock` 已经经 drop 的方法锁过它，这里是重复的锁，不算第 5 处说的「draw 自己锁发售行」。

改完以后 draw 的 SQL 里出现 `fd_drop` 的地方，只碰 `id`、`config_snapshot`、`config_hash`、`draw_freeze_at` 四列。第 9 节的验收用 grep 核对。

### 4.5 `RegistrationCursor` 搬进 registration（第 6 处）

registration 这边：

- `RegistrationCursor` 搬到 `com.fairdrop.registration`，包内可见，SQL 和游标参数（`fetchSize = Integer.MIN_VALUE`、`FORWARD_ONLY`）不变。它不再 `extends EntrySource`，`scan` 返回 registration 自己的记录。
- 新加 `public record ScannedRegistration(long userId, long skuId)`。
- 新加 `@Service public class RegistrationScanService`：
  ```java
  /** 按发售流式读全部登记。游标绑在调用方事务的连接上，所以必须在事务里调。 */
  @Transactional(propagation = Propagation.MANDATORY)
  public void scan(long dropId, Consumer<ScannedRegistration> consumer)
  ```
  里面就是原来 `RegistrationCursor.read` 的默认方法：打开游标、逐条回调、关游标，`IOException` 包成 `UncheckedIOException`。

draw 这边：

- `EntrySource` 和它的 `Registration` 记录留在 draw，是 draw 定义的端口。
- 新加 `RegistrationEntrySource implements EntrySource`（`@Component`，包内可见），把 `ScannedRegistration` 转成 `EntrySource.Registration`，转给 `RegistrationScanService.scan`。

registration **不能** import `draw.EntrySource`：draw 已经 import 了 `registration.readiness.DrawReadinessService`，反过来就成了新的环。

回调里不能再查库。MySQL 的流式结果集占着这条连接，回调里发别的 SQL 会报「Streaming result set is still active」。现在 `freeze` 的回调里只有分桶和算匿名编号，都不查库，改完保持这样。

### 4.6 锁的调用方

`DrawRoster.lock` 的调用方有 `requireEditable`、`freeze`、`DrawRunner.step`、`DrawPublication.document`，都在事务里，`MANDATORY` 能满足。改完跑一遍 draw-core 的集成测试，确认没有在事务外调 `lock` 的路径。

### 4.7 `benchClose` 拆开（第 8 处）

原来是 `DropMapper` 里的一条 UPDATE：改 drop 的 `closes_at`、置空 draw 的 `config_hash`、用 `NOT EXISTS` 查 `fd_draw`。原子性在这一条语句里，`DrawIntegrationTest` 直接测它。整条搬到哪个模块，都会让一个模块写另一个模块的列，所以拆成两半，各写各的列；原子操作放进 draw 的一个方法，测试不开 `bench` 也能测到生产代码：

- drop：`DropMapper.benchClose` 改名 `benchShortenClose`，只管自己的列，由 `DropStateService.shortenCloseForBench`（4.2，`MANDATORY`）调：
  ```sql
  UPDATE fd_drop SET closes_at = #{closesAt}
  WHERE id = #{id} AND status = 'PUBLISHED' AND closes_at > #{closesAt}
  ```
- draw：`DrawRoster` 加一个方法：
  ```java
  /** bench 专用：名单还没冻结时提前截止，并置空配置哈希，下次读的时候按新截止时间重建快照。 */
  @Transactional(isolation = Isolation.READ_COMMITTED)
  public boolean closeForBench(long dropId, LocalDateTime closesAt)
  ```
  依次：
  1. `dropState.lockForUpdate(dropId)` 锁发售行，返回 null（没有这场发售）就返回 false。不走 `lock`，因为 `lock` 带外壳检查，原来的 `benchClose` 不查外壳。
  2. `frozen(dropId)` 为 true 就返回 false。`frozen()` 只查 `round_no = 1`，原来的 `NOT EXISTS` 查任意轮次；两者等价，因为 `fd_draw` 只由冻结插入、轮次默认是 1。
  3. `dropState.shortenCloseForBench(dropId, closesAt)` 为 false（发售不是 `PUBLISHED`，或者新截止时间不更早）就返回 false。
  4. `UPDATE fd_drop SET config_hash = NULL WHERE id = ?`，返回 true。

  返回 false 的路径都还没写任何东西，不用靠回滚。
- `BenchController.close` 把原来那一行换成：
  ```java
  if (!roster.closeForBench(dropId, closesAt))
      throw BizException.conflict("BENCH_ALREADY_CLOSING", "截止时间已变更或名单已经冻结");
  ```
  错误码和文案不变；`gate.warm(drop)` 照旧在后面。`BenchController` 不再注入 `DropMapper` 做这件事，也不用自己开事务。
- **隔离级别用 READ_COMMITTED，和 `freeze` 一样。** 冻结先锁发售行，这里也先锁发售行，两边排队；锁住以后第 2 步要看到刚提交的冻结。`BenchController` 原来的 `TransactionTemplate` 用数据库默认的 REPEATABLE READ，只有锁是事务里第一条语句时才看得到；以后有人在锁之前加一条普通 SELECT，第 2 步就会用加锁前的快照，给已冻结的发售置空哈希，重建出来的配置哈希和承诺对不上。READ_COMMITTED 下每条语句都读最新提交的数据，不依赖语句顺序。
- 已知的边角（#9、#13 复核第五节第 7 条，不改）：ai-rule 合进来以后，dev 加 bench 下对一场已有公告的发售用 bench 的提前截止，快照会按新截止时间重新固定。公告里记的配置哈希还是旧的，`verify_draw.py` 会报配置哈希不一致。这只是 bench 工具的边角，写进 `docs/benchmark.md` 里 bench 提前截止那一段。

### 4.8 bench 和 dev 的种子数据（第 7 处）

`BenchController.create`、`DevDataInitializer.seedOpenTrendyToyDrop` 直接插已发布的发售，原来随后调 `drawConfiguration.pin(selectById, selectByDropId)`。改成在同一个事务里调 `drawConfiguration.pinPublished(dropId)`。

- **不走 `PublishHook` 链。** 种子发售没有公告，ai-rule 合进来以后，它的发布门槛（`@Order(200)`）会拒掉种子发售。种子只需要 draw 固定快照这一步。
- 不绕开 draw 直接写 `fd_drop` 的三列。
- #10 bench-scaffold 的 `BenchSeeder` 只造用户、不造发售，不用改。

### 4.9 skin 不再 import draw（第 9 处）

`QuotaBucketing.quotaOf` 只用到「款式 id → 名额」，改成收 skin 自己的类型：

```java
public interface QuotaBucketing {
    String skin();
    String bucketOf(BucketingInput input);
    int quotaOf(List<SkuQuota> skus, String bucketKey);

    record BucketingInput(long dropId, long userId, long skuId) {}
    record SkuQuota(long skuId, int quota) {}
}
```

- `TrendyToyQuotaBucketing.quotaOf` 照原逻辑找 `"sku:" + skuId` 等于 `bucketKey` 的那一项，找不到抛的异常和文案不变。
- `DrawRunner.step` 的 `SEEDED` 分支，在调 `DrawAlgorithm.rank` 之前把 `snapshot.skus()` 转成 `List<SkuQuota>`，lambda 改调 `quotaOf(quotas, key)`。
- 名额仍然取发布时的快照，不读 `fd_drop_sku`。
- **注释照 REG-6 不做改。** 只按款式分桶，不会再有「款式 × 门店」（`docs/requirements.md` REG-6）。搬的时候看一眼这两个类的注释：
  - `TrendyToyQuotaBucketing` 的类注释写成「潮玩只按款式分桶，名额取发布快照」；
  - `QuotaBucketing` 的接口注释里潮玩的例子写成「按款式」，删掉「之后加上提货门店，变成『款式 × 门店』」。

  main 上这两处还是旧注释（提到门店），`257b94a` 已经改掉了。不管合并后留下的是哪一版，都照上面写，第 9 节有一条 grep 兜底。

### 4.10 `AdminDrawController`（第 1 处）

`exclusions` 原来 `drops.selectById(id)` 再查外壳，改成 `queries.requireInActiveSkin(id)`；构造参数里的 `DropMapper`、`SkinRegistry` 换成 `DropQueryService`。别的接口不动。

### 4.11 `CancelHook`（协调人 11-30 加，PR #11 审查 S1）

协调人定了名单承诺以后的取消规则（`build/draw-api.md` 第 23 节）：规则在 drop 的取消流程里，经扩展点改，draw 实现。本模块只加扩展点和调用，**没有实现**，取消的结果和现在一样；规则由 draw-api 的 `DrawCancelHook` 实现。

签名照 `_architecture.md` 第七节，放在 `com.fairdrop.drop`：

```java
public interface CancelHook {
    void onCancelling(CancellingDrop drop);
}

/** reason 是管理员填的原因，没填是 null。 */
public record CancellingDrop(long id, String skin, DropStatus status, String reason) {}
```

`AdminDropService.cancel` 现在是一条条件 UPDATE，不开事务。改成一个事务：

```java
public DropView cancel(long dropId, String reason) {
    tx.executeWithoutResult(s -> {
        Drop drop = dropMapper.lockById(dropId);              // 和 4.2 的 lockForUpdate 同一条 SQL
        if (drop == null) → 现在 requireExists 回的 404 DROP_NOT_FOUND;
        if (drop.getStatus() 不是 DRAFT、PUBLISHED) → 现在的 409 DROP_NOT_CANCELLABLE，文案不变;
        CancellingDrop view = new CancellingDrop(drop.getId(), drop.getSkin(), drop.getStatus(), reason);
        for (CancelHook hook : cancelHooks) hook.onCancelling(view);
        if (dropMapper.cancel(dropId) != 1) throw new IllegalStateException("取消时发售状态已变");
    });
    return detail(dropId);
}
```

- `AdminDropService` 的构造参数加 `List<CancelHook> cancelHooks`，和 `PublishHook` 一样按 `@Order` 排序；没有实现时是空列表。
- 顺序是锁行、查状态、调钩子、再条件更新。钩子要知道取消前的状态（草稿还是已发布），所以不像发布那样先条件更新。行已经锁住，条件更新必定改到 1 行。
- 钩子的约定同 `PublishHook`（`_architecture.md` 第七节）：加入取消事务，不能 `REQUIRES_NEW`；要锁自己的表时发售行在前；不调模型、不发外部 HTTP。抛 `BizException` 就回滚整个取消，错误码原样回前端。
- 请求体：`AdminDropController.cancel` 收可选的 `CancelForm(String reason)`（`@RequestBody(required = false)`）。`reason` 去掉首尾空白后为空就当 null；最多 200 字，不能有 `\r`、`\n`，否则 400 `INVALID_REQUEST`（`@Size`、`@Pattern`，走现有的校验处理）。不带请求体和现在一样。
- 没有钩子时行为不变：同样的状态能取消，同样的错误码和文案，差别只是一个事务里多一次加锁读。现有的取消测试不改。
- 锁发售行以后再锁抽签行，和冻结、取种子的顺序一样（4.2 最后一条）。

## 5. 包结构和对外接口

draw 不分层，类都还在 `com.fairdrop.draw`。改完以后各模块之间的依赖：

```
drop          ──►  registration、skin   （drop ↔ registration、drop ↔ skin 是现有的两个环，D13 打断）
registration  ──►  drop、skin
skin          ──►  drop                 （EligibilityPolicy 收 Drop，现有）
draw          ──►  drop、registration、skin、auth、common   （单向：draw 直接和间接依赖的模块都不 import draw，第 8 节的架构测试）
bench、dev    ──►  drop、draw、registration、skin   （全局包）
```

新加或改了签名的对外接口：

| 模块 | 类型 | 给谁用 |
|---|---|---|
| drop | `PublishHook`、`PublishingDrop` | draw（100）、ai-rule（200）、以后要在发布时检查或固定东西的模块 |
| drop | `CancelHook`、`CancellingDrop`（4.11） | draw（draw-api 的 `DrawCancelHook`，100） |
| drop | `DropStateService.lockForUpdate`、`markDrawn`、`shortenCloseForBench` | draw |
| drop | `DropQueryService.requireInActiveSkin`、`publishingView`（两个重载）、`publishedClosedIds`、`statusesInActiveSkin` | draw |
| registration | `RegistrationScanService.scan`、`ScannedRegistration` | draw |
| skin | `QuotaBucketing.quotaOf(List<SkuQuota>, String)`、`SkuQuota` | draw |
| draw | `DrawConfiguration.preview(long)`、`preview(PublishingDrop)` | ai-rule（校验草稿、发布门槛算配置哈希） |
| draw | `DrawConfiguration.pinPublished(long)` | bench、dev |
| draw | `DrawRoster.closeForBench(long, LocalDateTime)` | bench |

包内可见的新类：`DrawPinHook`、`RegistrationEntrySource`（draw），`RegistrationCursor`（搬到 registration）。

## 6. 用到的模式

| 模式 | 用在哪 | 为什么 | 不用会怎样 |
|---|---|---|---|
| 扩展点（依赖倒置） | drop 定义 `PublishHook`，draw 的 `DrawPinHook` 实现，`AdminDropService.publish` 在发布事务里按 `@Order` 依次调 | 发布要在同一个事务里固定快照，以后还要让 ai-rule 在这里否决发布。接口归 drop，依赖方向就成了 draw → drop。drop 在接口上写明「这里可以拒绝」，读 `publish` 的人看得出会被谁拦 | drop 继续 import draw，以后每加一个发布时的检查，drop 都要 import 一个后做的模块 |
| 扩展点（依赖倒置） | drop 定义 `CancelHook`，`AdminDropService.cancel` 在取消事务里依次调；本模块没有实现，draw-api 加 `DrawCancelHook`（4.11） | 取消归 drop（协调人定），但「名单承诺以后、随机数产生以前才能取消」要看 draw 的表。接口归 drop，依赖方向还是 draw → drop | drop import draw 成环，或者 drop 直接查 `fd_draw`，违反表归属 |
| 端口和适配器 | draw 的 `EntrySource` 是端口，`RegistrationEntrySource` 把 registration 的 `RegistrationScanService` 接上来 | 冻结的逻辑只认「按发售流式给我登记」，不关心 SQL 在哪；测试里可以换成内存实现。SQL 归 registration，表也只归它 | draw 直接写 `fd_registration` 的 SQL，registration 改表结构时要去 draw 里找 |

考虑过但不用的：

- **用领域事件代替 `PublishHook`、`CancelHook`。** 理由同 `_architecture.md` 第三节：事件说的是「已经发生了」，不该被监听方否决。
- **给 draw 单开一个 `DropFacade`。** draw 要的几个方法分别是查询和状态迁移，放进 drop 现有的 `DropQueryService` 和新的 `DropStateService`，别的模块以后也能用；专给 draw 开一个门面，等于把「draw 需要什么」写进了 drop。
- **把 `benchClose` 整条搬到 bench。** bench 是全局包，规矩上可以查任何表，但写别的模块的列不行。拆成两半，各写各的列。
- **两半由 `BenchController` 在自己的事务里先后调。** 那样原子性在控制器的 lambda 里，而 `BenchController` 只在 `dev`、`bench` 下才有，`make test` 测不到它。放进 draw 的 `closeForBench`，测试直接调生产代码。

## 7. 失败路径

和 draw-core 一样，这次不加新的失败路径。要确认的只有两点：

- 钩子抛异常时发布整体回滚：`fd_drop.status` 还是 `DRAFT`，三列还是 null。
- 取消钩子抛异常时取消整体回滚，发售还是原来的状态（4.11）。
- `lockForUpdate`、`markDrawn`、`shortenCloseForBench`、`scan` 在事务外调用直接抛 `IllegalTransactionStateException`，不会悄悄另开事务。

## 8. 测试

draw-core 的测试原样跑过，只改两处调用：

- `DrawAlgorithmTest` 的快照测试：同一份输入断言两条路径，期望的 JSON 和哈希不改（4.3）。
- `DrawIntegrationTest` 里直接调 `dropMapper.benchClose(…)` 的那一行：改成 `roster.closeForBench(…)`，`isOne()` 改成 `isTrue()`，后面的断言不改。这样测的是生产代码里的原子操作（4.7）。

新加：

- **钩子顺序和回滚**（集成测试，放 `drop` 的测试包，新类 `PublishHookIntegrationTest`）：
  - 这个类加 `@DirtiesContext`，`@Import` 一个测试配置，里面是一个 `@Order(150)` 的钩子。加了测试配置，这个类本来就用自己的 Spring 上下文；`@DirtiesContext` 让它跑完就关掉，免得它的登记消费者留在后台、和别的上下文抢同一个测试队列（`IntegrationTestBase` 的约定，和 `DrawIntegrationTest`、`DevProfileIntegrationTest` 一样）。
  - 钩子有一个模式字段，每个测试方法自己设，`@AfterEach` 复位。
  - 「记录」：发布一场草稿，钩子被调时 `fd_drop.config_hash` 已经写好，说明 draw 的 100 在前。
  - 「抛异常」：钩子抛 `BizException.conflict("TEST_HOOK", …)`，接口回 409 `TEST_HOOK`，发售还是 `DRAFT`，`config_snapshot` 是 null。
- **取消钩子**（集成测试，放 `drop` 的测试包，新类 `CancelHookIntegrationTest`，写法同 `PublishHookIntegrationTest`：`@DirtiesContext`，`@Import` 一个 `@Order(150)` 的测试钩子，带模式字段）：
  - 「记录」：取消一场已发布的发售，带原因：钩子收到的 `status` 是 `PUBLISHED`，`reason` 是去掉首尾空白的原因；取消一场草稿、不带请求体：`status` 是 `DRAFT`，`reason` 是 null；
  - 「抛异常」：钩子抛 `BizException.conflict("TEST_HOOK", …)`，接口回 409 `TEST_HOOK`，发售还是原来的状态；
  - 原因 201 字、带换行：400 `INVALID_REQUEST`，钩子没被调；
  - 已取消、已抽签的发售：409 `DROP_NOT_CANCELLABLE`，钩子没被调；不存在：404 `DROP_NOT_FOUND`。
- **`MANDATORY`**：`DropStateService.lockForUpdate`、`markDrawn`、`shortenCloseForBench`、`RegistrationScanService.scan` 在事务外调用都抛 `IllegalTransactionStateException`。
- **`preview` 和发布一致**：建一场草稿，`preview` 算一次哈希；发布；`fd_drop.config_hash` 等于前面算的哈希。草稿改一次款式再 `preview`，哈希变了。
- **两条扫描的候选列表**：直接断言 `dueIds()`、`pending()` 返回什么，不看「推进没推进」。`step` 和 `freeze` 在锁里还会再核对一次，过滤写错了结果照样是「不推进」，只看结果测不出来。
  - `dueIds()`：截止已过的 `PUBLISHED` 发售在里面；别的外壳的、不是 `PUBLISHED` 的、还没到自动冻结时间的（M2 以后是 `draw_freeze_at` 前一个余量，照 main 上 draw-core 的测试）、已经冻结的都不在。
  - `pending()`：已取消的发售留下的 `COMMITTED` 抽签不在；别的外壳的不在；发售已是 `DRAWN`、抽签 `PUBLISHED` 但 `notified_at` 为 null 的在。
- **bench 截止**（`DrawIntegrationTest`，直接调 `closeForBench`）：
  - 已冻结：返回 false，`closes_at`、`config_hash` 都不变；
  - 发售不是 `PUBLISHED`，或者新截止时间不更早：返回 false，`config_hash` 不变。

  `BenchController` 只剩「false 就回 409」一行，测试 profile 下没有这个接口，不测。
- **`pinPublished`**：对已经固定过的发售调，抛 `IllegalStateException`，`config_hash` 不变。
- **`TrendyToyQuotaBucketing.quotaOf`**（单元测试）：找得到的桶返回对应名额，名额取不同的值（现有测试里名额都是 1，看不出取错）；找不到抛原来的异常和文案。
- **dev 种子**：在 `DevProfileIntegrationTest` 里断言种子发售的 `config_hash` 不为 null。
- **架构测试** `DrawLayeringArchitectureTest`（ArchUnit）：
  - `com.fairdrop.drop..`、`registration..`、`skin..`、`auth..`、`common..`、`config..`、`user..` 都不依赖 `com.fairdrop.draw..`。这是 draw 现在直接和间接依赖的模块，名单里任何一个依赖 draw 都会成环。只写 drop、skin、registration 不够：比如以后 config 为了注册 draw 的配置类去 import draw，就成了 draw → registration → config → draw。
  - 不用切片查环（`slices().beFreeOfCycles()`）：现有的 drop ↔ registration、drop ↔ skin、auth ↔ user、auth ↔ config 都会报出来，那些归 D13。
  - 以后要依赖 draw 的模块（payment、ai-rule 等）本来就不在名单里，不用改。
  - 只导入 main 的类（`ImportOption.DoNotIncludeTests`）：这些模块的测试类可以 import draw。
  - 只查这一条，draw 内部不查。
  - pom 里还没有 ArchUnit 就加 `com.tngtech.archunit:archunit-junit5`（test 范围）；ai-gateway 先合进来、已经加了，就用它的版本。

**不改行为的证据**，PR 描述里逐条贴结果：

1. `git diff main -- src/test/java/com/fairdrop/draw` 只有上面两处改动（加上新加的用例），原有断言一条不动。
2. 金样两条路径都是 `43e7dae…`（4.3）。
3. `DrawIntegrationTest` 里 `verify_draw.py` 端到端复算通过、篡改后失败（在 `make test` 里跑，要有 `python3`）。
4. 单独跑一次 `python3 -m unittest discover -s tools/draw-verify`（`make test` 不跑它）。
5. `tools/draw-verify/`、`src/test/resources/draw/v1-results.csv`、`db/migrations/`、`schema.sql` 没有改动。
6. 架构测试通过，第 9 节的 grep 结果为空。

## 9. 验收

- `make test` 通过，PR 描述里贴摘要。
- 下面几条 grep 结果为空：
  ```
  rg 'com\.fairdrop\.draw' src/main/java/com/fairdrop/{drop,skin,registration,auth,common,config,user}
  rg 'DropMapper|DropSkuMapper' src/main/java/com/fairdrop/draw
  rg 'fd_draw' src/main/java/com/fairdrop/drop
  rg 'fd_registration' src/main/java/com/fairdrop/draw
  rg '门店' src/main/java/com/fairdrop/skin/QuotaBucketing.java src/main/java/com/fairdrop/skin/trendytoy/TrendyToyQuotaBucketing.java
  ```
- `rg -n 'fd_drop' src/main/java/com/fairdrop/draw` 的每一处，只碰 `id`、`config_snapshot`、`config_hash`、`draw_freeze_at`。PR 描述里逐条列出。
- 金样哈希不变（4.3）。
- `CancelHookIntegrationTest` 通过；现有的取消测试不改、全过（4.11）。
- 种子发售的 `config_hash` 不为 null 由 `DevProfileIntegrationTest` 断言（第 8 节）。

## 10. 要改的文档

- `docs/handoff/build/_architecture.md` 第七节：这份说明的 PR 已经补了第 9 行（skin import draw）和「只留一个构造入口」；实现合进来以后，Claude 在计划的进度里记一行，第七节标「已完成」。
- `docs/benchmark.md`：bench 提前截止那一段加上 4.7 的已知边角。
- `docs/architecture.md`：draw 一节写明发布时经 `PublishHook` 固定快照、冻结时经 `RegistrationScanService` 读登记；模块依赖图照第 5 节。
- `docs/design.md` 第 522 行附近：「bench 专用 close」那句改成「draw 的 `closeForBench` 在一个事务里锁发售行、查冻结、调 drop 改截止时间、置空配置哈希」。
- `docs/handoff/changes/draw-layering.md`：九处各怎么改、用到的模式（第 6 节），给写课程的人用：讲模块化单体时，这个 PR 是「把一个直接调用改成扩展点」的现成例子。
- `docs/testing.md`：测试数量和新加的测试类。
- `docs/api.md`：管理端取消接口加可选请求体 `reason`（4.11）。

## 11. 估时和合并顺序

- 估时一到两天。
- 排在 draw-core 之后；draw-api、payment、ai-rule、ai-moderation 之前（它们的依赖里都有 draw-layering）。
- 和 #10 bench-scaffold 不碰同一个文件（它只改 `BenchSeeder`）。和 ai-gateway 可能都改 pom 加 ArchUnit，后合的解一下。

## 12. 简历

不直接撑简历条目。面试问到「模块化单体里模块之间怎么解耦」时，这个 PR 是例子：发布事务里的扩展点、按发售流式读登记的端口、bench 的跨模块写怎么拆成各写各的列，以及架构测试怎么防止环回来。
