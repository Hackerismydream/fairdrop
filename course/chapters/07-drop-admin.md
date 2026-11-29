# 发售和款式的管理

<callout kind="info" title="前置知识">
[门店管理](06-store-crud.md)，会写 Controller、Service、Mapper 三层和带校验的请求对象，知道 `BizException` 怎么变成 400、404、409；「库表设计」，知道 `fd_drop`、`fd_drop_sku` 两张表；「架构设计」，知道外壳是什么、`fairdrop.skin` 配在哪。
</callout>

<callout kind="abstract" title="这一章做什么">
写发售管理的 7 个接口：管理员新建、修改、发布、取消发售，分页查看和按 id 查看，用户端列出已发布的发售。一场发售带几个款式，新建时发售和款式在一个事务里写进两张表；发售的状态只能从草稿往已发布、已取消走，靠带条件的 UPDATE 挡住两个人同时改。

读完你应该能：用 @Transactional 让几条 INSERT 一起成功、一起回滚，说出它在哪几种情况下不起作用；用条件更新和影响行数做状态流转；列表页一次查出这一页全部的款式，避开一场发售查一次款式的 N+1。
</callout>

## 一、这一章要做出什么

管理员要办一场潮玩发售，先填一张表：标题，什么时候开放登记、什么时候截止、什么时候抽签，中签以后几分钟内要付款，有哪几个款式（代码里叫 sku），每个款式多少名额。填完先存成草稿，可以反复改，确认没问题再点发布，用户在 App 里才看得到这场发售。发布以后整场就不能改了：款式和名额是用户登记时选的，登记开始以后再改，已经登记的人选的就不是原来那个款式了。真要改，只能取消了重建。

写完一共 7 个接口：

| 方法 | 路径 | 做什么 | 成功时的状态码 |
|---|---|---|---|
| POST | `/api/admin/drops` | 新建草稿，发售和款式一起写 | 201 |
| GET | `/api/admin/drops/{dropId}` | 按 id 查一场发售，任何状态的都能查 | 200 |
| PUT | `/api/admin/drops/{dropId}` | 修改草稿：所有字段整体覆盖，款式整组替换 | 200 |
| POST | `/api/admin/drops/{dropId}/publish` | 发布草稿 | 200 |
| POST | `/api/admin/drops/{dropId}/cancel` | 取消，草稿和已发布的都能取消 | 200 |
| GET | `/api/admin/drops` | 分页列表，草稿和已取消的也列出来，可以按状态过滤 | 200 |
| GET | `/api/drops` | 用户端的发售列表，只列已发布和已抽签的 | 200 |

新建一场有两个款式的草稿，请求和响应是这样的：

```bash
curl -s -X POST -H 'Content-Type: application/json' \
  -d '{"title":"【07】云朵熊「海盐」系列（示例）","opensAt":"2026-12-20T20:00:00","closesAt":"2026-12-20T22:00:00","drawAt":"2026-12-21T12:00:00","paymentWindowMinutes":30,"skus":[{"name":"海盐·常规款","totalQuota":200},{"name":"海盐·隐藏款","totalQuota":12}]}' \
  localhost:8080/api/admin/drops
```

```json
{"id":3,"title":"【07】云朵熊「海盐」系列（示例）","skin":"trendy-toy","status":"DRAFT","phase":"UNAVAILABLE","opensAt":"2026-12-20T20:00:00","closesAt":"2026-12-20T22:00:00","drawAt":"2026-12-21T12:00:00","paymentWindowMinutes":30,"skus":[{"id":5,"name":"海盐·常规款","totalQuota":200},{"id":6,"name":"海盐·隐藏款","totalQuota":12}]}
```

标题里的「【07】」和「（示例）」只是为了在库里一眼认出这一章建的示例数据。`skin` 是这场发售属于哪个外壳，由服务端按配置填，请求里不用带；`status` 和 `phase` 是两样东西，2.2 节讲。

一场发售有四种状态，每种状态下能做的事不一样：

| 状态 | 用户端看得到吗 | 能修改 | 能发布 | 能取消 |
|---|---|---|---|---|
| `DRAFT` 草稿 | 看不到 | 能 | 能 | 能 |
| `PUBLISHED` 已发布 | 看得到 | 不能 | 不能 | 能 |
| `DRAWN` 已抽签 | 看得到 | 不能 | 不能 | 不能 |
| `CANCELLED` 已取消 | 看不到 | 不能 | 不能 | 不能 |

`DRAWN` 是抽完签以后的状态，这一章的接口不会把发售改成 `DRAWN`，抽签在「可复算抽签」那一章做。请求有问题时，还是按「门店管理」里那套格式回错误：

| 情况 | 状态码和 `code` |
|---|---|
| 缺字段、时间先后不对、名额不大于 0 | 400 `INVALID_REQUEST`，并列出是哪几个字段 |
| 同一场发售里款式名重复 | 400 `DROP_SKU_NAME_DUPLICATE` |
| 按 id 找不到发售 | 404 `DROP_NOT_FOUND` |
| 修改、发布的不是草稿 | 409 `DROP_NOT_DRAFT` |
| 发布前检查不过：时间不对、截止时间已经过了、没有款式、有款式名额不大于 0 | 409，`code` 分别是 `DROP_TIME_INVALID`、`DROP_ALREADY_CLOSED`、`DROP_SKUS_EMPTY`、`DROP_SKU_QUOTA_INVALID` |
| 取消已抽签或已取消的发售 | 409 `DROP_NOT_CANCELLABLE` |

和门店一样，现在还没有做登录，`/api/admin` 下的接口谁都能调，「短信验证码登录」一章加上拦截器以后才只让管理员调。

## 二、一步步写

### 2.1 发售表和款式表

一场发售有几个款式，一个款式只属于一场发售，这种关系叫**一对多**。两边各存一张表：发售存在 `fd_drop`，款式存在 `fd_drop_sku`，款式表的每一行用 `drop_id` 记下自己属于哪场发售：

```mermaid
erDiagram
    fd_drop ||--o{ fd_drop_sku : "一场发售有多个款式"
    fd_drop {
        bigint id PK "自增"
        varchar title "最多 128 个字"
        varchar skin "外壳，比如 trendy-toy"
        datetime opens_at "开放登记时间"
        datetime closes_at "登记截止时间，不含"
        datetime draw_at "抽签时间，不早于截止"
        int payment_window_minutes "中签后的付款窗口，1 到 1440 分钟"
        varchar status "默认 DRAFT"
        datetime created_at "插入时 MySQL 填"
        datetime updated_at "更新时 MySQL 刷新"
    }
    fd_drop_sku {
        bigint id PK "自增"
        bigint drop_id "属于哪场发售"
        varchar name "款式名，最多 64 个字"
        int total_quota "总名额，大于 0"
        datetime created_at "插入时 MySQL 填"
        datetime updated_at "更新时 MySQL 刷新"
    }
```

*一场发售对应零到多行款式，款式表靠 `drop_id` 指回它属于的发售。*

`fd_drop` 的规则写在 `src/main/resources/db/schema.sql` 里这张表的最后几行：

```sql
    PRIMARY KEY (id),
    KEY idx_drop_status_opens (status, opens_at),
    CONSTRAINT chk_drop_window CHECK (opens_at < closes_at),
    CONSTRAINT chk_drop_draw CHECK (closes_at <= draw_at),
    CONSTRAINT chk_drop_payment CHECK (payment_window_minutes BETWEEN 1 AND 1440),
    CONSTRAINT chk_drop_status CHECK (status IN ('DRAFT', 'PUBLISHED', 'DRAWN', 'CANCELLED'))
```

- `chk_drop_window`：开放登记要早于截止。截止时间**不含**，也就是说现在的时间正好等于 `closes_at` 时已经截止了，所以两者相等的话一刻也开放不了，这里用的是 `<`；
- `chk_drop_draw`：抽签不能早于截止，可以和截止同一时刻，这里用的是 `<=`；
- `chk_drop_payment`：付款窗口在 1 到 1440 分钟之间，1440 分钟是一天；
- `chk_drop_status`：状态只能是这四个值之一；
- `idx_drop_status_opens` 是 `(status, opens_at)` 上的普通索引，按状态查发售时用得上。

`fd_drop_sku` 的最后几行：

```sql
    PRIMARY KEY (id),
    UNIQUE KEY uk_drop_sku_name (drop_id, name),
    CONSTRAINT chk_drop_sku_quota CHECK (total_quota > 0)
```

`uk_drop_sku_name` 是建在 `drop_id` 和 `name` 两列上的唯一索引，两列合起来不能重复：两场发售都可以有一个叫「海盐·常规款」的款式，同一场发售里不能有两个。`chk_drop_sku_quota` 要求名额大于 0。两张表之间没有建外键，`drop_id` 填的是不是一场存在的发售，由写款式的代码保证：款式只在新建和修改草稿时，和发售在同一个事务里写进去。

### 2.2 状态和阶段

库里一场发售只存一个 `status`：草稿、已发布、已抽签、已取消，只有管理员发布、取消，或者抽签的时候才改。用户在 App 里看到的「未开始」「登记中」「已截止」不存在库里，每次查询时拿服务端的当前时间和 `opens_at`、`closes_at` 比出来，叫**阶段**（phase）。看图里上下两行：上面一行发布以后就一直是 `PUBLISHED`，到了抽签时间也不会自己变，要等抽签真的做完，抽签的代码才把它改成 `DRAWN`；下面一行随着时间往前走自己变：

![一条从左到右的时间轴，刻度是新建草稿、发布、开放登记、登记截止、抽签。上面一行是存在库里的 status，只分 DRAFT 和 PUBLISHED 两段；下面一行是现算的 phase，分 UNAVAILABLE、UPCOMING、OPEN、CLOSED 四段，OPEN 那一段是强调色。](../figures/07-phase-timeline.png)

*库里只存 status，发布以后一直是 PUBLISHED；未开始、登记中、已截止是拿服务端的当前时间和 opensAt、closesAt 比出来的 phase，不落库。*

阶段也可以存进库里，可是那样就得有一段程序在开放时间到的那一刻把它从「未开始」改成「登记中」，截止时间到了再改成「已截止」。这段程序晚跑一分钟，这一分钟里库里写的就和实际不一样。每次查询时现算就没有这个问题：只要服务端的时钟是准的，算出来的阶段就是对的。

### 2.3 建实体类

先写两个枚举。这一章的代码块照「门店管理」的习惯，省掉了文件开头的 `package` 和 `import`。新建 `src/main/java/com/fairdrop/drop/DropStatus.java`：

```java
/**
 * 发售的生命周期状态，只由人或流程显式推进。
 * 「未开始 / 登记中 / 已截止」不是状态，是按服务端时钟现算的 {@link DropPhase}。
 */
public enum DropStatus {
    /** 草稿，用户看不到。 */
    DRAFT,
    /** 已发布，按 opensAt / closesAt 自动处于未开始、登记中、已截止。 */
    PUBLISHED,
    // ...
    DRAWN,
    /** 已取消。 */
    CANCELLED
}
```

`enum` 是 Java 的枚举类型，`DropStatus` 的值只能是这里列出来的四个。实体类的字段用枚举、不用字符串，写错一个字母编译就过不去。存进库里时，MyBatis-Plus 把枚举的名字（`"DRAFT"`）写进 `status` 列，读出来时再按名字变回枚举，所以库里存的就是 `chk_drop_status` 允许的那四个字符串。

再写 `DropPhase.java`：

```java
/** 登记阶段，由发售状态和服务端当前时间算出来，不落库。 */
public enum DropPhase {
    /** 已发布，还没到开放时间。 */
    UPCOMING,
    /** 登记中：opensAt <= now < closesAt。 */
    OPEN,
    /** 已过截止时间，或已抽签。 */
    CLOSED,
    /** 草稿或已取消。 */
    UNAVAILABLE
}
```

然后是发售的实体类 `Drop.java`：

```java
/** 一场发售。表名是 fd_drop（drop 是 MySQL 保留字）。 */
@TableName("fd_drop")
public class Drop {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String title;
    /** 外壳 id，比如 trendy-toy。 */
    private String skin;
    private LocalDateTime opensAt;
    /** 截止时间，不含：now 等于 closesAt 时已截止。 */
    private LocalDateTime closesAt;
    private LocalDateTime drawAt;
    private Integer paymentWindowMinutes;
    private DropStatus status;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    /** 按传入的服务端时间算当前处于哪个登记阶段。 */
    public DropPhase phaseAt(LocalDateTime now) {
        return switch (status) {
            case DRAFT, CANCELLED -> DropPhase.UNAVAILABLE;
            case DRAWN -> DropPhase.CLOSED;
            case PUBLISHED -> {
                if (now.isBefore(opensAt)) {
                    yield DropPhase.UPCOMING;
                }
                yield now.isBefore(closesAt) ? DropPhase.OPEN : DropPhase.CLOSED;
            }
        };
    }

    // ...
}
```

`// ...` 省掉的是每个字段的 getter 和 setter，和 `Store` 一样。`@TableName`、`@TableId` 在「门店管理」里讲过，表名用 `fd_drop` 而不用 `drop`，是因为 `DROP` 是 SQL 的关键字（`DROP TABLE` 的那个 DROP），拿它当表名每次都要加反引号。

`phaseAt` 就是上一节说的「现算」。`switch (status) { ... }` 这种写法叫 switch 表达式，整个 `switch` 算出一个值，`return` 把它返回：

- `case DRAFT, CANCELLED -> DropPhase.UNAVAILABLE;`：状态是草稿或已取消，阶段就是 `UNAVAILABLE`；
- `case PUBLISHED -> { ... }`：箭头后面是一段代码时，用 `yield` 交出这一段的结果，作用和方法里的 `return` 差不多；
- `now.isBefore(opensAt)`：`now` 早于开放时间，就是还没开始。不早于开放时间、又早于截止时间，就是登记中，其余是已截止。`now` 等于 `closesAt` 时 `isBefore` 是 false，落到已截止，和截止时间不含的约定一致。

`now` 由调用方传进来，`phaseAt` 自己不去取当前时间。测试的时候传一个固定的时间，就能检查边界上的每一种情况，参考项目的 `DropPhaseTest` 就是这样测的。

款式的实体类 `DropSku.java`：

```java
/** 发售里的一个款式和它的总名额。 */
@TableName("fd_drop_sku")
public class DropSku {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long dropId;
    private String name;
    private Integer totalQuota;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public static DropSku of(long dropId, String name, int totalQuota) {
        DropSku sku = new DropSku();
        sku.setDropId(dropId);
        sku.setName(name);
        sku.setTotalQuota(totalQuota);
        return sku;
    }

    // ...
}
```

`of` 是一个静态方法，把「new 一个对象再调三个 setter」包成一行，插入款式时写起来短一些。

### 2.4 请求对象

新建和修改草稿用同一个请求对象 `DropForm.java`，里面套着款式的请求对象 `SkuForm`：

```java
/**
 * 新建、修改草稿的请求体。修改是整体覆盖，款式也整组替换。时间是业务时区（Asia/Shanghai）的本地时间，不带时区。
 *
 * <p>草稿可以先不填款式（款式往往最后才定），传空列表 []；发布时才要求至少一个。
 * 时间先后、名额这些规则在存草稿时就要满足：表上有 CHECK 约束，不满足的写不进库。
 */
public record DropForm(
        @NotBlank(message = "标题不能为空")
        @Size(max = 128, message = "标题最多 128 个字")
        String title,

        @NotNull(message = "开放登记时间不能为空")
        LocalDateTime opensAt,

        @NotNull(message = "登记截止时间不能为空")
        LocalDateTime closesAt,

        @NotNull(message = "抽签时间不能为空")
        LocalDateTime drawAt,

        @NotNull(message = "付款窗口不能为空")
        @Min(value = 1, message = "付款窗口要在 1 到 1440 分钟之间")
        @Max(value = 1440, message = "付款窗口要在 1 到 1440 分钟之间")
        Integer paymentWindowMinutes,

        // 不允许省略：修改是整组替换，漏传 skus 不能被当成「清空款式」
        @NotNull(message = "款式列表不能省略，还没有款式时传 []")
        @Size(max = 20, message = "一场发售最多 20 个款式")
        List<@NotNull(message = "款式不能为空") @Valid SkuForm> skus) {

    public record SkuForm(
            @NotBlank(message = "款式名不能为空")
            @Size(max = 64, message = "款式名最多 64 个字")
            String name,

            @NotNull(message = "名额不能为空")
            @Min(value = 1, message = "名额要大于 0")
            Integer totalQuota) {
    }

    // ...
}
```

字段上的注解和 `StoreForm` 是同一套，范围照着表上的列和 CHECK 约束定：标题 128 个字对应 `VARCHAR(128)`，付款窗口 1 到 1440 对应 `chk_drop_payment`，名额 `@Min(1)` 对应 `chk_drop_sku_quota`。新的是 `skus` 这一行：

- `List<@NotNull(...) @Valid SkuForm>`：注解写在尖括号里面，管的是列表里的每一个元素。`@NotNull` 让 `[null]` 这样的元素报错；`@Valid` 让校验继续往里走，检查每个 `SkuForm` 自己的字段。哪个元素错了，`errors` 里的字段名会带上下标，比如 `skus[1].totalQuota`；
- 列表本身的 `@NotNull`：上面那行注释写了原因。修改草稿时款式是整组替换的，请求里漏了 `skus` 这个字段，要是当成空列表处理，这场草稿的款式就被清空了，所以干脆不允许省略。还没定款式时传 `[]`；
- `@Size(max = 20)`：一场发售最多 20 个款式。

`SkuForm` 写在 `DropForm` 里面，是一个嵌套的 record，外面用的时候写 `DropForm.SkuForm`。

时间字段的类型是 `LocalDateTime`，只有日期和时间，没有时区。JSON 里写成 `"2026-12-20T20:00:00"`，日期和时间之间用 `T` 隔开，按业务时区 Asia/Shanghai 理解。

时间先后要比较两个字段，单个字段上的注解做不到。`// ...` 省掉的是这两个方法：

```java
    /** 截止时间不含：opensAt 等于 closesAt 的话一刻也开放不了。 */
    @AssertTrue(message = "开放登记时间要早于登记截止时间")
    public boolean isOpensAtBeforeClosesAt() {
        return opensAt == null || closesAt == null || opensAt.isBefore(closesAt);
    }

    @AssertTrue(message = "抽签时间不能早于登记截止时间")
    public boolean isDrawAtNotBeforeClosesAt() {
        return closesAt == null || drawAt == null || !drawAt.isBefore(closesAt);
    }
```

`@AssertTrue` 要求方法返回 true。Bean Validation 把 `isXxx()` 这种名字的方法当成一个叫 `xxx` 的属性来检查，所以开放时间晚于截止时间时，`errors` 里的字段名是 `opensAtBeforeClosesAt`。两个方法里先判断 `null` 并返回 true，是因为时间没填的情况已经由 `@NotNull` 报了，这里不用再报一次。

### 2.5 返回对象

返回给前端的是 `DropView.java`：

```java
/** 发售详情。phase 是按服务端时间现算的登记阶段。 */
public record DropView(Long id, String title, String skin, DropStatus status, DropPhase phase,
                       LocalDateTime opensAt, LocalDateTime closesAt, LocalDateTime drawAt,
                       Integer paymentWindowMinutes, List<SkuView> skus) {

    public record SkuView(Long id, String name, Integer totalQuota) {
    }

    static DropView of(Drop drop, List<DropSku> skus, LocalDateTime now) {
        return new DropView(drop.getId(), drop.getTitle(), drop.getSkin(), drop.getStatus(), drop.phaseAt(now),
                drop.getOpensAt(), drop.getClosesAt(), drop.getDrawAt(), drop.getPaymentWindowMinutes(),
                skus.stream().map(s -> new SkuView(s.getId(), s.getName(), s.getTotalQuota())).toList());
    }

    // ...
}
```

`DropView` 比 `Drop` 多一个 `phase`，少了 `createdAt`、`updatedAt`；款式只带 `id`、`name`、`totalQuota`，不带 `dropId`，因为它就挂在这场发售下面。`of` 前面没有写 `public`，只有 `com.fairdrop.drop` 包里的类能调，拼返回对象是这个包自己的事。`// ...` 省掉的 `listOf` 是给列表页用的，2.12 节讲。

`skus.stream().map(...).toList()` 把每个 `DropSku` 转成一个 `SkuView`：`stream()` 把列表变成一个流，`map` 对每个元素做一次转换，`toList()` 再收成列表。`s -> new SkuView(...)` 是一个 lambda，意思是「拿到一个 `s`，返回 `new SkuView(...)`」。

### 2.6 写 Mapper

款式的 Mapper `DropSkuMapper.java`，三个方法都是在 `BaseMapper` 现成的方法上拼条件：

```java
@Mapper
public interface DropSkuMapper extends BaseMapper<DropSku> {

    default List<DropSku> selectByDropId(long dropId) {
        return selectList(new LambdaQueryWrapper<DropSku>()
                .eq(DropSku::getDropId, dropId)
                .orderByAsc(DropSku::getId));
    }

    /** 一次查出一批发售的全部款式，列表页不用每场发售查一次。 */
    default List<DropSku> selectByDropIds(Collection<Long> dropIds) {
        if (dropIds.isEmpty()) {
            // IN () 是非法的 SQL
            return List.of();
        }
        return selectList(new LambdaQueryWrapper<DropSku>()
                .in(DropSku::getDropId, dropIds)
                .orderByAsc(DropSku::getId));
    }

    default int deleteByDropId(long dropId) {
        return delete(new LambdaQueryWrapper<DropSku>().eq(DropSku::getDropId, dropId));
    }
}
```

`selectByDropId` 查一场发售的款式，按 id 从小到大排，也就是按插入的先后；`deleteByDropId` 删掉一场发售的全部款式，修改草稿时用；`selectByDropIds` 是列表页用的，2.12 节讲。

发售的 Mapper `DropMapper.java` 先写分页的两个方法，和「门店管理」里的 `StoreMapper` 是一个套路：

```java
@Mapper
public interface DropMapper extends BaseMapper<Drop> {

    // ...

    /** 管理端的一页发售，status 为 null 时不按状态过滤。新建的在前。 */
    default List<Drop> selectPage(DropStatus status, long offset, int limit) {
        return selectList(whereStatus(status)
                .orderByDesc(Drop::getId)
                .last("LIMIT " + limit + " OFFSET " + offset));
    }

    default long countByStatus(DropStatus status) {
        return selectCount(whereStatus(status));
    }

    private static LambdaQueryWrapper<Drop> whereStatus(DropStatus status) {
        return new LambdaQueryWrapper<Drop>().eq(status != null, Drop::getStatus, status);
    }
}
```

`eq(status != null, Drop::getStatus, status)` 的第一个参数是开关：为 true 才拼上 `status = ?`，为 false 这个条件整个不加，所以不传状态时查的是全部发售。`orderByDesc(Drop::getId)` 让新建的排在前面。`whereStatus` 是接口里的 `private static` 方法，Java 9 以后接口里可以写，只给这个接口自己的两个方法用。

`// ...` 省掉的是改状态、改草稿用的三条 UPDATE，后面讲到修改、发布、取消时一条一条加。

### 2.7 新建草稿：一个事务

新建一场草稿要往两张表里写：`fd_drop` 一行，`fd_drop_sku` 每个款式一行。几条 INSERT 一条一条执行，中间任何一条失败，前面写进去的行要一起撤掉，不然库里会留下一场缺了款式的草稿。几条 SQL 要么都生效、要么都不生效，这叫一个**事务**：事务开始以后执行的 SQL，提交（commit）时一起生效，回滚（rollback）时一起作废。

在 `com.fairdrop.drop` 包下新建 `AdminDropService.java`，先写字段和构造方法：

```java
@Service
public class AdminDropService {

    private static final Logger log = LoggerFactory.getLogger(AdminDropService.class);

    private final DropMapper dropMapper;
    private final DropSkuMapper skuMapper;
    private final SkinRegistry skins;
    private final RegistrationGate gate;
    private final TransactionTemplate tx;
    private final Clock clock;

    public AdminDropService(DropMapper dropMapper, DropSkuMapper skuMapper, SkinRegistry skins,
                            RegistrationGate gate, TransactionTemplate tx, Clock clock) {
        this.dropMapper = dropMapper;
        this.skuMapper = skuMapper;
        this.skins = skins;
        this.gate = gate;
        this.tx = tx;
        this.clock = clock;
    }

    // ...
}
```

构造方法的六个参数里，`RegistrationGate gate` 这一章先不写：它和日志对象 `log` 都是发布以后预热登记窗口用的，「登记洪峰与截止对账」一章补上。你的工程里现在没有 `RegistrationGate` 这个类，构造方法里先不加这个参数，`log` 也可以先不写。另外几个：

- `SkinRegistry skins`：当前部署用的是哪个外壳。它的 `activeSkin()` 返回配置项 `fairdrop.skin` 的值，参考项目配的是 `trendy-toy`，也就是潮玩外壳。`SkinRegistry` 在 `com.fairdrop.skin` 包里，它的三个扩展点在「实名和资格」一章第一次用上；
- `TransactionTemplate tx`：发布时用，2.10 节讲。Spring Boot 已经配好了一个，直接注入就能用；
- `Clock clock`：应用里的时钟，由 `com.fairdrop.config` 包里的 `ClockConfig` 提供，时区固定是 Asia/Shanghai。代码里取当前时间一律写 `LocalDateTime.now(clock)`，测试时可以换成一个固定的时钟。

`SkinRegistry`、`ClockConfig` 和它们读的配置是「架构设计」里的东西。你的工程里还没有的话，先从参考项目把这几样搬过来，不然编译时找不到 `SkinRegistry` 这个类，启动时也找不到 `Clock`：

1. `src/main/java/com/fairdrop/config/` 下的 `FairdropProperties.java` 和 `ClockConfig.java`。`FairdropProperties` 把 `application.yml` 里 `fairdrop:` 下面的配置读成一个对象，`ClockConfig` 用它的 `zone` 建出 `Clock`；
2. `src/main/java/com/fairdrop/skin/` 整个包，只有 `SkinController.java` 先不复制：它用到的 `@PublicApi` 注解是「短信验证码登录」一章写的，到那一章再复制；
3. 启动类 `FairdropApplication` 上，`@SpringBootApplication` 下面加一行 `@ConfigurationPropertiesScan`。Spring 看到它，才会去找 `FairdropProperties` 这种带 `@ConfigurationProperties` 的类，把配置填进去；
4. `src/main/resources/application.yml` 里加上 `fairdrop:` 这一段（省掉了原文件里的注释）：

```yaml
fairdrop:
  skin: trendy-toy
  zone: Asia/Shanghai
  auth:
    token-ttl: 30m
    code-ttl: 5m
    code-resend-interval: 60s
    code-max-attempts: 5
  real-name:
    pepper: ${FAIRDROP_REAL_NAME_PEPPER:}
```

`auth` 是登录用的，`real-name` 是实名用的，这一章都用不到，可是 `FairdropProperties` 上写了校验：`zone`、`auth`、`real-name` 缺了任何一个，应用都起不来，所以先照抄。比如少了 `real-name` 这一段，启动时报的是：

```text
Binding to target com.fairdrop.config.FairdropProperties failed:

    Property: fairdrop.realName
    Value: "null"
    Reason: 不能为null
```

`pepper` 那一行的意思是「读环境变量 `FAIRDROP_REAL_NAME_PEPPER`，没有设就是空的」，它是实名用的密钥，怎么配在「实名和资格」一章讲，现在空着就行。

新建草稿的方法：

```java
    /**
     * 新建草稿：一行发售加若干行款式，在一个事务里写。款式写到一半失败（比如款式名重复），
     * 前面写进去的发售和款式一起回滚，库里不会留下一场缺了款式的草稿。
     */
    @Transactional
    public DropView createDraft(DropForm form) {
        Drop drop = new Drop();
        copyForm(form, drop);
        // 外壳由部署决定（fairdrop.skin），不让请求填：这个部署只认得当前外壳的规则
        drop.setSkin(skins.activeSkin());
        drop.setStatus(DropStatus.DRAFT);
        dropMapper.insert(drop);
        insertSkus(drop.getId(), form.skus());
        return detail(drop.getId());
    }
```

`@Transactional` 告诉 Spring：调用这个方法之前开一个事务，方法正常返回就提交，方法里抛出运行时异常（`RuntimeException` 和它的子类）就回滚。`dropMapper.insert(drop)` 执行完，MySQL 生成的 id 已经填回了 `drop`，下一行插款式时用它当 `drop_id`。最后的 `detail` 按 id 把发售和款式查出来，拼成 `DropView` 返回，下面就写。

插款式的 `insertSkus`，和两个小工具方法：

```java
    /**
     * 款式逐个插入。同一场发售里款式名重复时，唯一索引 uk_drop_sku_name 拦下后一条，这里转成 400。
     * 这个异常一直抛出 @Transactional 方法，Spring 才会回滚整个事务；在这里吞掉的话，前面写进去的行都会提交。
     */
    private void insertSkus(long dropId, List<DropForm.SkuForm> skus) {
        try {
            for (DropForm.SkuForm sku : skus) {
                skuMapper.insert(DropSku.of(dropId, sku.name().trim(), sku.totalQuota()));
            }
        } catch (DuplicateKeyException e) {
            throw BizException.badRequest("DROP_SKU_NAME_DUPLICATE", "同一场发售里款式名不能重复");
        }
    }
```

```java
    private static void copyForm(DropForm form, Drop drop) {
        drop.setTitle(form.title().trim());
        drop.setOpensAt(form.opensAt());
        drop.setClosesAt(form.closesAt());
        drop.setDrawAt(form.drawAt());
        drop.setPaymentWindowMinutes(form.paymentWindowMinutes());
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock);
    }
```

款式名重复时，第二条 INSERT 撞上唯一索引 `uk_drop_sku_name`，MySQL 报 1062，Spring 把它翻译成 `DuplicateKeyException`，这里抓住它，换成一个 400 的 `BizException` 再抛出去。门店重名回的是 409，这里回 400，因为两件事不一样：门店重名是和库里已有的另一家门店冲突，款式重名是这一个请求自己写错了。`BizException` 是 `RuntimeException` 的子类，它从 `createDraft` 里抛出去，Spring 看到运行时异常，就把这个事务里已经执行的 INSERT 全部回滚。

`BizException.badRequest` 是「门店管理」里用 `// ...` 省掉的工厂方法之一，这一章第一次用到，在 `common/BizException.java` 里 `notFound` 的上面加上：

```java
    public static BizException badRequest(String code, String message) {
        return new BizException(HttpStatus.BAD_REQUEST, code, message);
    }
```

`createDraft` 最后调的 `detail`，先按 id 查发售，再查它的款式，用 2.5 节的 `DropView.of` 拼起来：

```java
    /** 详情：任何状态、任何外壳的都能看。 */
    public DropView detail(long dropId) {
        Drop drop = requireExists(dropId);
        return DropView.of(drop, skuMapper.selectByDropId(dropId), now());
    }
```

```java
    private Drop requireExists(long dropId) {
        Drop drop = dropMapper.selectById(dropId);
        if (drop == null) {
            throw BizException.notFound("DROP_NOT_FOUND", "发售不存在");
        }
        return drop;
    }
```

`requireExists` 按 id 查一场发售，查不到就抛 404。后面的修改、发布、取消也要用它。

Service 有了，再写接口。在同一个包下新建 `AdminDropController.java`，先写新建和按 id 查看两个：

```java
@RestController
@RequestMapping("/api/admin/drops")
public class AdminDropController {

    private final AdminDropService adminDropService;

    public AdminDropController(AdminDropService adminDropService) {
        this.adminDropService = adminDropService;
    }

    // ...

    @GetMapping("/{dropId}")
    public DropView detail(@PathVariable long dropId) {
        return adminDropService.detail(dropId);
    }

    /** 新建草稿（发售和款式一起）。 */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public DropView createDraft(@Valid @RequestBody DropForm form) {
        return adminDropService.createDraft(form);
    }

    // ...
}
```

和门店的 Controller 一样，这里只做参数和返回，状态怎么变、事务怎么划都在 Service 里。`@Valid` 让 Spring 按 2.4 节写在 `DropForm` 上的规则校验请求体，`@ResponseStatus(HttpStatus.CREATED)` 让新建成功时回 201。前一个 `// ...` 是分页列表，2.12 节加；后一个是修改、发布、取消，后面每写一个 Service 方法，就在这里加一个接口。类上还有一段注释，讲的是登录以后谁能调这些接口，「短信验证码登录」一章再看。

想亲眼看到回滚，启动时把两个日志级别调到 DEBUG：`com.fairdrop.drop` 包会打出 MyBatis 执行的每一条 SQL，`JdbcTransactionManager` 会打出事务什么时候开始、提交还是回滚：

```bash
mvn spring-boot:run -Dspring-boot.run.arguments="--logging.level.com.fairdrop.drop=DEBUG --logging.level.org.springframework.jdbc.support.JdbcTransactionManager=DEBUG"
```

然后建一场两个款式同名的草稿：

```bash
curl -s -X POST -H 'Content-Type: application/json' \
  -d '{"title":"【07】云朵熊「海盐」重名演示（示例）","opensAt":"2026-12-20T20:00:00","closesAt":"2026-12-20T22:00:00","drawAt":"2026-12-21T12:00:00","paymentWindowMinutes":30,"skus":[{"name":"海盐·常规款","totalQuota":200},{"name":"海盐·常规款","totalQuota":50}]}' \
  localhost:8080/api/admin/drops
```

```text
{"type":"about:blank","title":"Bad Request","status":400,"detail":"同一场发售里款式名不能重复","instance":"/api/admin/drops","code":"DROP_SKU_NAME_DUPLICATE"}
```

控制台里是这几行（省掉了每行开头的时间和线程名，只留关键的几行）：

```text
... o.s.jdbc.support.JdbcTransactionManager  : Creating new transaction with name [com.fairdrop.drop.AdminDropService.createDraft]: PROPAGATION_REQUIRED,ISOLATION_DEFAULT
... com.fairdrop.drop.DropMapper.insert      : ==>  Preparing: INSERT INTO fd_drop ( title, skin, opens_at, closes_at, draw_at, payment_window_minutes, status ) VALUES ( ?, ?, ?, ?, ?, ?, ? )
... com.fairdrop.drop.DropMapper.insert      : <==    Updates: 1
... com.fairdrop.drop.DropSkuMapper.insert   : ==> Parameters: 4(Long), 海盐·常规款(String), 200(Integer)
... com.fairdrop.drop.DropSkuMapper.insert   : <==    Updates: 1
... com.fairdrop.drop.DropSkuMapper.insert   : ==> Parameters: 4(Long), 海盐·常规款(String), 50(Integer)
... o.s.jdbc.support.JdbcTransactionManager  : Initiating transaction rollback
... o.s.jdbc.support.JdbcTransactionManager  : Rolling back JDBC transaction on Connection [...]
```

从上往下读：事务开始；`fd_drop` 插进一行，MySQL 给它的 id 是 4；第一个款式插进去了，`drop_id` 是 4；第二个款式只有 `Parameters` 没有 `Updates`，这条 INSERT 失败了；最后事务回滚。这时去查 4 号发售，回的是 404，两行插进去的数据都没了：

```bash
curl -s localhost:8080/api/admin/drops/4
```

```text
{"type":"about:blank","title":"Not Found","status":404,"detail":"发售不存在","instance":"/api/admin/drops/4","code":"DROP_NOT_FOUND"}
```

<callout kind="predict" title="4 号回滚了，接着再建一场草稿，它的 id 是几">
- [ ] 4，回滚以后 4 号又空出来了
- [x] 5
- [ ] 不一定，要看 MySQL 什么时候清理回滚掉的行

新建的草稿拿到的 id 是 5，4 号就这样跳过去了。InnoDB 的自增 id 一旦分配出去就不收回，事务回滚只撤掉了插进去的行，分出去的 4 不会再分给别人。
</callout>

```bash
curl -s -X POST -H 'Content-Type: application/json' \
  -d '{"title":"【07】云朵熊「海盐」补货（示例）","opensAt":"2026-12-27T20:00:00","closesAt":"2026-12-27T22:00:00","drawAt":"2026-12-28T12:00:00","paymentWindowMinutes":30,"skus":[]}' \
  localhost:8080/api/admin/drops
```

```json
{"id":5,"title":"【07】云朵熊「海盐」补货（示例）","skin":"trendy-toy","status":"DRAFT","phase":"UNAVAILABLE","opensAt":"2026-12-27T20:00:00","closesAt":"2026-12-27T22:00:00","drawAt":"2026-12-28T12:00:00","paymentWindowMinutes":30,"skus":[]}
```

所以自增 id 有空洞很正常，代码里不要拿「id 连续」做任何判断。下面这个组件把新建、回滚、发布、两个人同时发布、取消几种情况一步步走一遍，右边的两张表跟着每一步变，没提交的行用虚线框标出来。用上面的下拉框切换请求：

:::widget widgets/07-drop-lifecycle.html height=1040

[组件里看正常新建时，两张表在提交之前的样子](#widget:07-drop-lifecycle?path=create&step=4)，再对比[款式重名时两张表怎么一起回滚](#widget:07-drop-lifecycle?path=rollback&step=end)。

### 2.8 @Transactional 什么时候不起作用

`@Transactional` 是一个注解，注解本身什么都不做，开事务、提交、回滚的是 Spring。Spring 启动时发现 `AdminDropService` 有方法带了 `@Transactional`，就给它生成一个**代理**对象：代理对象有和 `AdminDropService` 一样的方法，注入到 `AdminDropController` 里的其实是这个代理。Controller 调 `createDraft`，先进的是代理，代理开好事务，再去调你写的那个 `createDraft`，等它返回或者抛异常，再决定提交还是回滚。看图里的三根箭头，第三根红色的没有经过代理：

![左边 AdminDropController 调用中间的 Spring 代理，代理开事务以后再调右边 AdminDropService 的 createDraft，返回时提交或回滚；AdminDropService 里面一根红色的箭头从 publish 直接指向同一个类里的另一个方法，绕开了代理。](../figures/07-tx-proxy.png)

*别的类注入的是 Spring 生成的代理，调用先经过代理开事务，方法正常返回就提交、抛出运行时异常就回滚；同一个类里用 this 调另一个方法，不经过代理，那个方法上的 @Transactional 不起作用。*

明白了代理，下面三种 `@Transactional` 不起作用的情况就好理解：

1. **同一个类里调用。** `publish` 里直接调同一个类里另一个带 `@Transactional` 的方法，这次调用是 `this.另一个方法()`，走的是你写的对象本身，不经过代理，所以没有事务。2.10 节写发布时就会碰到这个问题。
2. **抛的是检查型异常。** `@Transactional` 默认只在运行时异常时回滚。`IOException` 这种继承 `Exception`、不继承 `RuntimeException` 的异常叫检查型异常，方法签名上要写 `throws`。方法抛出检查型异常时，Spring 照样提交事务，已经插进去的行留在库里。要让它也回滚，写成 `@Transactional(rollbackFor = Exception.class)`。项目里的 `BizException` 继承的是 `RuntimeException`，不用操这个心。
3. **异常在方法里被吞掉了。** `insertSkus` 的注释写的就是这件事：`catch` 住 `DuplicateKeyException` 以后，要是只打一行日志不往外抛，`createDraft` 就是正常返回，Spring 提交事务，库里留下一场只有一个款式的草稿。这里抓住异常是为了换成 400，换完照样抛出去。

「门店管理」里 `StoreService` 没有加事务，因为它的每个写操作只有一条 SQL，一条 SQL 本身就是原子的。这一章的新建草稿有好几条 INSERT，才需要事务把它们包在一起。

### 2.9 修改草稿：条件更新

修改草稿时，发售的基本信息整体覆盖，款式整组替换：先把这场发售的款式全删了，再按请求重新插。草稿还没有人登记，没有别的数据引用款式的 id，删了重插没关系，只是款式的 id 会变。

只有草稿能改。最直接的写法是先 `selectById` 查出状态，在 Java 里判断是不是草稿，是的话再 UPDATE。可是两个请求同时来的时候，判断和修改之间有一段空隙：管理员 A 正在改草稿，管理员 B 刚好点了发布，两边可能都先读到 `DRAFT`，再各自往下走。参考项目把判断写进 UPDATE 的 WHERE 里，在 `DropMapper` 里加第一条 UPDATE（类上的注释留到 2.10 节两个人同时发布时再看）：

```java
@Mapper
public interface DropMapper extends BaseMapper<Drop> {

    /** 改草稿的基本信息。不是草稿（已经发布或取消）就改不到。 */
    @Update("""
            UPDATE fd_drop
            SET title = #{title}, opens_at = #{opensAt}, closes_at = #{closesAt}, draw_at = #{drawAt},
                payment_window_minutes = #{paymentWindowMinutes}
            WHERE id = #{id} AND status = 'DRAFT'
            """)
    int updateDraft(Drop drop);

    // ...
}
```

- `@Update` 把一条 UPDATE 语句直接写在方法上，MyBatis 调这个方法时执行它；
- `"""` 开头、`"""` 结尾的是文本块（Java 15 起可以用），里面可以直接换行，长 SQL 写起来清楚；
- `#{title}` 是占位符，MyBatis 从参数 `drop` 上调 `getTitle()` 取值，按 `?` 传给 MySQL，值里有引号也不会改掉 SQL 的意思；
- 方法返回 `int`，是这条 UPDATE 改到了几行。

`WHERE id = #{id} AND status = 'DRAFT'` 就是**条件更新**：只有这一行现在还是草稿，UPDATE 才改得到它，返回 1；已经发布或取消了，或者根本没有这个 id，返回 0。判断和修改在同一条语句里，InnoDB 执行 UPDATE 时会给这一行加锁，另一个要改同一行的语句得等这个事务结束，再按改完以后的状态重新判断 WHERE，中间没有空隙可钻。

面试里常说的**乐观锁**也是这个思路：表里加一个版本号列，读的时候记下版本号，UPDATE 时带上 `WHERE version = 读到的版本号`，同时把版本号加 1，影响 0 行就说明别人先改过了。这里没有单独的版本号列，状态本身起了版本号的作用。

Service 里的修改方法：

```java
    /**
     * 修改草稿：基本信息整体覆盖，款式整组替换（先删后插）。草稿还没有人登记，没有记录引用款式 id，换掉没关系。
     *
     * <p>第一条 SQL 就是带 status = 'DRAFT' 的条件更新，它锁住这一行发售直到事务提交。
     * 同时来的发布要等这把锁：要么这边先提交，发布读到的是改完的草稿；要么发布先提交，这边的条件更新改不到行，回 409。
     */
    @Transactional
    public DropView updateDraft(long dropId, DropForm form) {
        Drop drop = new Drop();
        drop.setId(dropId);
        copyForm(form, drop);
        if (dropMapper.updateDraft(drop) == 0) {
            throw notDraft(dropId, "修改");
        }
        skuMapper.deleteByDropId(dropId);
        insertSkus(dropId, form.skus());
        return detail(dropId);
    }
```

三条 SQL（改发售、删款式、插款式）在一个事务里，新款式名重复时，前面的修改和删除一起回滚，原来的草稿和款式原样留着。影响行数为 0 时，调 `notDraft` 拼一个 409：

```java
    /** 条件更新没改到行：要么没有这场发售，要么它已经不是草稿。再查一次，只是为了给出准确的错误。 */
    private BizException notDraft(long dropId, String action) {
        Drop drop = requireExists(dropId);
        return BizException.conflict("DROP_NOT_DRAFT", "只有草稿能" + action + "，这场发售现在是 " + drop.getStatus());
    }
```

返回 0 有两种可能，所以用 2.7 节的 `requireExists` 再查一次：查不到就是 404，查到了就把现在的状态写进提示里。这次查询只用来拼错误信息，改没改成已经由 UPDATE 的返回值决定了。

Controller 里加修改的接口：

```java
    /** 修改草稿，整体覆盖。已发布的不能改。 */
    @PutMapping("/{dropId}")
    public DropView updateDraft(@PathVariable long dropId, @Valid @RequestBody DropForm form) {
        return adminDropService.updateDraft(dropId, form);
    }
```

`@PutMapping` 对应 HTTP 的 PUT 方法，习惯上用来把一样东西整个换掉，正好是这里「整体覆盖」的意思。请求体和新建用的是同一个 `DropForm`，校验规则也一样。下一节写完发布以后，再去改一场已经发布的发售，回的是：

```text
{"type":"about:blank","title":"Conflict","status":409,"detail":"只有草稿能修改，这场发售现在是 PUBLISHED","instance":"/api/admin/drops/5","code":"DROP_NOT_DRAFT"}
```

### 2.10 发布和发布前检查

发布把草稿改成已发布。发布之前要检查这场发售能不能发布：

```java
    /**
     * 发布前的检查，查的是库里的数据，不是哪次请求带来的：草稿可能是很久以前存的，
     * 「截止时间还没过」只有发布这一刻才知道。时间先后和名额在存草稿时已经校验过、表上也有 CHECK 约束，
     * 这里再查一遍，发布的规则写全在一个地方。
     *
     * <p>不满足时回 409：请求本身没有问题，是这场发售现在的样子不能发布。
     */
    static void checkPublishable(Drop drop, List<DropSku> skus, LocalDateTime now) {
        if (!drop.getOpensAt().isBefore(drop.getClosesAt()) || drop.getDrawAt().isBefore(drop.getClosesAt())) {
            throw BizException.conflict("DROP_TIME_INVALID", "时间要满足：开放登记 < 登记截止 ≤ 抽签");
        }
        if (!now.isBefore(drop.getClosesAt())) {
            throw BizException.conflict("DROP_ALREADY_CLOSED", "登记截止时间已经过了，发布出去也没人能登记");
        }
        if (skus.isEmpty()) {
            throw BizException.conflict("DROP_SKUS_EMPTY", "至少要有一个款式才能发布");
        }
        for (DropSku sku : skus) {
            if (sku.getTotalQuota() == null || sku.getTotalQuota() <= 0) {
                throw BizException.conflict("DROP_SKU_QUOTA_INVALID", "款式「" + sku.getName() + "」的名额要大于 0");
            }
        }
    }
```

四条检查依次是：时间先后、截止时间还没过、至少一个款式、每个款式名额大于 0。不满足时回 409，原因写在注释最后一句。方法是 `static` 的，不用 Spring 也能直接调，参考项目的 `PublishRulesTest` 就是直接传几组数据进去测的。

`DropMapper` 里加发布用的条件更新：

```java
    /** 草稿 → 已发布。 */
    @Update("UPDATE fd_drop SET status = 'PUBLISHED' WHERE id = #{id} AND status = 'DRAFT'")
    int publishDraft(@Param("id") long id);
```

参数只是一个 `long`，没有对象可以调 getter。`@Param("id")` 给这个参数起个明确的名字，SQL 里的 `#{id}` 按这个名字取值。只有一个参数时不写也对得上，参数有两个以上时就要靠它区分。

发布的方法（方法上的注释先省掉，它讲的就是下面这个问题的答案和用 `TransactionTemplate` 的理由）：

```java
    public DropView publish(long dropId) {
        Drop published = tx.execute(status -> {
            if (dropMapper.publishDraft(dropId) == 0) {
                throw notDraft(dropId, "发布");
            }
            Drop drop = dropMapper.selectById(dropId);
            checkPublishable(drop, skuMapper.selectByDropId(dropId), now());
            return drop;
        });
        // ...
        return detail(dropId);
    }
```

顺序是先用条件更新把状态改成 `PUBLISHED`，再从库里查出发售和款式做检查，检查不过就抛异常，整个事务回滚，状态退回草稿。

<callout kind="question" title="为什么先改状态再检查？反过来先检查、再改状态会出什么事">
先检查后改的话，检查完、改状态之前有一段空隙。这时另一个管理员正好提交了一次修改，把这场草稿的款式清空了，发布这边已经检查过了，照样把状态改成 PUBLISHED，发布出去的就是一场没有款式的发售。

先做条件更新，这一行就被锁住了，直到发布的事务结束。同时来的修改要等这把锁：要么修改先提交，发布的 UPDATE 等它提交完再执行，后面检查读到的是改完的款式；要么发布先拿到锁，修改的条件更新等发布提交以后再判断 WHERE，看到的已经是 PUBLISHED，改不到行，回 409。不管哪种，检查看到的就是最终发布出去的数据。
</callout>

`tx.execute(...)` 是另一种开事务的写法。`TransactionTemplate` 是 Spring 提供的类，`execute` 收一段代码，开事务、执行这段代码，正常执行完就提交，抛出运行时异常就回滚，最后把这段代码的返回值交回来，这里是查出来的 `drop`。`status -> { ... }` 是一个 lambda，Spring 执行时把这个事务的状态对象作为 `status` 传进来，这里没有用到它。

为什么不在 `publish` 上写 `@Transactional`？因为参考项目在 `// ...` 那一行还有一件事要做：提交以后，用 `published` 把这场发售的登记时间窗口写进 Redis（叫预热）。Redis 不归 MySQL 的事务管，写进去以后事务回滚了也撤不回来，所以这一步必须在事务提交之后做。整个方法加 `@Transactional` 的话，方法结束才提交，预热就落在了事务里面；把事务部分拆成同一个类里另一个带 `@Transactional` 的方法也不行，那就是 2.8 节说的类内部调用，注解不起作用。`TransactionTemplate` 可以把事务的边界写在方法中间。你的工程里现在还没有预热这一步，在 `publish` 上写 `@Transactional` 结果一样；照参考项目这样写，到「登记洪峰与截止对账」一章只要在 `// ...` 的位置补一行。

Controller 里加发布的接口：

```java
    @PostMapping("/{dropId}/publish")
    public DropView publish(@PathVariable long dropId) {
        return adminDropService.publish(dropId);
    }
```

发布用的是单独的 `POST /{dropId}/publish`，没有让前端用 PUT 传一个带 `status` 字段的请求体：状态只能按规定的方向走，每个动作一个接口，每个接口只做一件事，前端没法把状态随便改成任意一个值。下一节的取消也是这样。

发布一场还没有款式的草稿（就是上面建的 5 号），回 409，再查这场发售，状态还是草稿：

```bash
curl -s -X POST localhost:8080/api/admin/drops/5/publish
curl -s localhost:8080/api/admin/drops/5
```

```text
{"type":"about:blank","title":"Conflict","status":409,"detail":"至少要有一个款式才能发布","instance":"/api/admin/drops/5/publish","code":"DROP_SKUS_EMPTY"}
{"id":5,"title":"【07】云朵熊「海盐」补货（示例）","skin":"trendy-toy","status":"DRAFT","phase":"UNAVAILABLE",...,"skus":[]}
```

打开 DEBUG 日志能看到，`UPDATE fd_drop SET status = 'PUBLISHED' ...` 返回了 `Updates: 1`，状态在事务里确实改过，查出款式是 0 个以后事务回滚，改动作废。[组件里看发布检查不过时状态怎么退回草稿](#widget:07-drop-lifecycle?path=empty&step=end)。

条件更新还要经得住两个人同时点发布。

<callout kind="predict" title="10 个发布请求同时打到同一场草稿，有几个回 200">
- [x] 1 个
- [ ] 10 个，每个请求进来时读到的都是草稿
- [ ] 不一定，看线程怎么调度，有时 1 个有时 2 个

只有 1 个回 200，另外 9 个回 409，code 都是 DROP_NOT_DRAFT。10 条 UPDATE 都带着 status = 'DRAFT' 的条件，第一条拿到行锁把状态改掉，后面的等锁、拿到锁以后再判断 WHERE，看到的已经是 PUBLISHED，影响 0 行。同样的命令跑了两次，两次都是 1 个 200、9 个 409，参考项目的 AdminDropIntegrationTest 里也有这个测试。
</callout>

新建一场有款式的草稿（假设拿到的是 6 号），同时发 10 个发布请求，统计每种状态码有几个：

```bash
seq 1 10 | xargs -P 10 -I{} curl -s -o /dev/null -w '%{http_code}\n' -X POST localhost:8080/api/admin/drops/6/publish | sort | uniq -c
```

```text
   1 200
   9 409
```

`seq 1 10` 输出 1 到 10 十行，`xargs -P 10` 对每一行执行一次后面的 `curl`，最多 10 个同时跑；`-w '%{http_code}\n'` 让 curl 只打印状态码；`sort | uniq -c` 数一数每种状态码各出现几次。[组件里看两个发布请求怎么排队](#widget:07-drop-lifecycle?path=race&step=3)：请求 B 的 UPDATE 卡在行锁上，等 A 提交以后才执行。

现在回头看 2.9 节省掉的 `DropMapper` 类上的注释，说的就是这件事：

```java
/**
 * 发售表的 SQL。
 *
 * <p>改状态、改草稿的三条 UPDATE 都把「当前状态」写进 WHERE（条件更新），返回影响的行数：
 * 1 表示这一次改成了，0 表示行不存在或者状态已经不对了。判断和修改在同一条语句里，
 * 两个请求同时来，InnoDB 的行锁让它们排队，后一个看到的是前一个改完的状态，只会有一个返回 1。
 * 先 SELECT 出状态、在 Java 里判断、再 UPDATE 就做不到：两个请求可能都在对方 UPDATE 之前读到 DRAFT。
 */
```

### 2.11 取消

草稿和已发布的发售都能取消，`DropMapper` 里加第三条条件更新：

```java
    /** 草稿或已发布 → 已取消。已抽签、已取消的不能再取消。 */
    @Update("UPDATE fd_drop SET status = 'CANCELLED' WHERE id = #{id} AND status IN ('DRAFT', 'PUBLISHED')")
    int cancel(@Param("id") long id);
```

Service 里（方法上的注释省掉了，它的第二段讲取消以后 Redis 里的登记窗口怎么办，「登记洪峰与截止对账」一章再说）：

```java
    public DropView cancel(long dropId) {
        if (dropMapper.cancel(dropId) == 0) {
            Drop drop = requireExists(dropId);
            throw BizException.conflict("DROP_NOT_CANCELLABLE",
                    "只有草稿和已发布的发售能取消，这场发售现在是 " + drop.getStatus());
        }
        return detail(dropId);
    }
```

取消只有一条 UPDATE，一条语句本身是原子的，不需要事务。和修改、发布一样，影响 0 行时再查一次，给出 404 或者带着当前状态的 409。取消以后，用户端的列表里就没有这场发售了。[组件里看同一场发售取消两次](#widget:07-drop-lifecycle?path=cancel&step=end)：第一次回 200，第二次回 409。

Controller 里加取消的接口：

```java
    @PostMapping("/{dropId}/cancel")
    public DropView cancel(@PathVariable long dropId) {
        return adminDropService.cancel(dropId);
    }
```

### 2.12 分页列表

2.7 节的详情是先按 id 查发售，再查它的款式。列表页一页 20 场发售，每场都要带上款式。照详情的写法，先查出这一页的 20 场，再对每一场调一次 `selectByDropId`，一共是 1 条查发售的 SQL 加 20 条查款式的 SQL。一页有 N 场发售就要 N + 1 条 SQL，这叫 **N+1 查询**：每条 SQL 都要和 MySQL 来回一趟，页越大、来回越多。参考项目改成一次查出这一页全部发售的款式，再在 Java 里按发售分组。看图里左右两边的合计：

![左右两半。左边每场发售查一次款式：一条查发售的 SQL 下面挂着 20 条按 drop_id 查款式的 SQL，合计 21 条；右边一条查发售的 SQL 加一条 drop_id IN 的 SQL，再在 Java 里分组，合计 2 条，右边的合计是强调色。](../figures/07-n-plus-one.png)

*每场发售各查一次款式，一页 20 场就是 21 条 SQL；用 IN 一次查出这一页全部的款式，再在 Java 里按 dropId 分组，只要 2 条。*

图里没算查总数的那条 COUNT，两种写法都要它。Service 里的分页方法：

```java
    /** 管理端列表：所有外壳、所有状态，可以按状态过滤。 */
    public PageResult<DropView> page(DropStatus status, int page, int size) {
        long total = dropMapper.countByStatus(status);
        List<Drop> drops = dropMapper.selectPage(status, PageResult.offsetOf(page, size), size);
        List<DropSku> skus = skuMapper.selectByDropIds(drops.stream().map(Drop::getId).toList());
        return new PageResult<>(DropView.listOf(drops, skus, now()), total, page, size);
    }
```

`PageResult` 和 `offsetOf` 是「门店管理」里写的，发售的分页也用它。`drops.stream().map(Drop::getId).toList()` 把这一页的发售变成它们的 id 列表，`Drop::getId` 是 `d -> d.getId()` 的简写，叫方法引用。`selectByDropIds` 拿这些 id 拼出 `WHERE drop_id IN (...)`，一条 SQL 查出这一页全部的款式。id 列表是空的时候它直接返回空列表，不查库，因为 `IN ()` 括号里什么都没有，MySQL 报语法错误。

最后是 2.5 节省掉的 `DropView.listOf`，把一堆款式分给各自的发售：

```java
    /** 一批发售和它们的全部款式（一次查出来的）拼成列表，顺序跟 drops 一样。 */
    static List<DropView> listOf(List<Drop> drops, List<DropSku> skus, LocalDateTime now) {
        Map<Long, List<DropSku>> skusByDrop = skus.stream().collect(Collectors.groupingBy(DropSku::getDropId));
        return drops.stream()
                .map(d -> of(d, skusByDrop.getOrDefault(d.getId(), List.of()), now))
                .toList();
    }
```

`Collectors.groupingBy(DropSku::getDropId)` 按 `dropId` 把款式分组，得到一个 `Map`：键是发售的 id，值是这场发售的款式列表。然后按 `drops` 原来的顺序，每场发售从 `Map` 里取出自己的款式。还没有款式的草稿在 `Map` 里没有这个键，`getOrDefault` 拿不到就用后面给的空列表 `List.of()`。

Controller 里加列表的接口，放在 2.7 节类里第一个 `// ...` 的位置：

```java
    /** 分页列表：所有外壳、所有状态，新建的在前；status 按状态过滤。 */
    @GetMapping
    public PageResult<DropView> list(
            @RequestParam(required = false) DropStatus status,
            @RequestParam(defaultValue = "1") @Min(value = 1, message = "页码从 1 开始") int page,
            @RequestParam(defaultValue = "20") @Min(value = 1, message = "每页 1 到 100 条")
            @Max(value = 100, message = "每页 1 到 100 条") int size) {
        return adminDropService.page(status, page, size);
    }
```

`page` 和 `size` 的写法和门店的列表一样，新的只有 `status` 这个参数：`required = false` 表示可以不传，不传时是 `null`，查全部；传了的话，Spring 按枚举的名字把字符串 `DRAFT` 转成 `DropStatus.DRAFT`，名字要一个字母不差（见 4.2）。

打开 DEBUG 日志查一页，能看到正好三条 SQL（省掉了每行开头的时间和线程名，只留关键的几行）：

```bash
curl -s 'localhost:8080/api/admin/drops?page=1&size=20'
```

```text
c.fairdrop.drop.DropMapper.selectCount   : ==>  Preparing: SELECT COUNT( * ) AS total FROM fd_drop
c.fairdrop.drop.DropMapper.selectList    : ==>  Preparing: SELECT id,title,skin,opens_at,closes_at,draw_at,payment_window_minutes,status,created_at,updated_at FROM fd_drop ORDER BY id DESC LIMIT 20 OFFSET 0
c.fairdrop.drop.DropMapper.selectList    : <==      Total: 8
c.f.drop.DropSkuMapper.selectList        : ==>  Preparing: SELECT id,drop_id,name,total_quota,created_at,updated_at FROM fd_drop_sku WHERE (drop_id IN (?,?,?,?,?,?,?,?)) ORDER BY id ASC
c.f.drop.DropSkuMapper.selectList        : ==> Parameters: 9(Long), 8(Long), 7(Long), 6(Long), 5(Long), 3(Long), 2(Long), 1(Long)
c.f.drop.DropSkuMapper.selectList        : <==      Total: 10
```

这一页有 8 场发售，查款式只用了一条 SQL，`IN` 里正好 8 个问号。

### 2.13 用户端的发售列表

用户端只看当前外壳下已发布和已抽签的发售。新建 `DropQueryService.java`：

```java
@Service
public class DropQueryService {

    private static final int LIST_LIMIT = 100;

    private final DropMapper dropMapper;
    private final DropSkuMapper skuMapper;
    private final SkinRegistry skins;
    private final Clock clock;

    public DropQueryService(DropMapper dropMapper, DropSkuMapper skuMapper, SkinRegistry skins, Clock clock) {
        this.dropMapper = dropMapper;
        this.skuMapper = skuMapper;
        this.skins = skins;
        this.clock = clock;
    }

    /** 用户可见的发售：当前外壳下、已发布或已抽签的。 */
    public List<DropView> listVisible() {
        List<Drop> drops = dropMapper.selectList(new LambdaQueryWrapper<Drop>()
                .eq(Drop::getSkin, skins.activeSkin())
                .in(Drop::getStatus, DropStatus.PUBLISHED, DropStatus.DRAWN)
                .orderByDesc(Drop::getOpensAt)
                .last("LIMIT " + LIST_LIMIT));
        return toViews(drops);
    }

    // ...

    public LocalDateTime now() {
        return LocalDateTime.now(clock);
    }

    private List<DropView> toViews(List<Drop> drops) {
        List<DropSku> skus = skuMapper.selectByDropIds(drops.stream().map(Drop::getId).toList());
        return DropView.listOf(drops, skus, now());
    }
}
```

用户端不分页，按开放时间从晚到早排，最多 100 场，款式同样一次查出来。只列当前外壳的发售，是因为一个部署只跑一个外壳，别的外壳的发售它不认得规则。`// ...` 省掉的 `requireVisible` 是登记和资格检查时用的，「实名和资格」一章讲。

用户端的 Controller `DropController.java`：

```java
@RestController
@RequestMapping("/api/drops")
public class DropController {

    // ...

    /** 发售列表，公开。带上服务端时间，前端倒计时以它为准，不信本机时钟。 */
    // ...
    @GetMapping
    public DropListView list() {
        return new DropListView(dropQueryService.now(), dropQueryService.listVisible());
    }

    // ...

    public record DropListView(LocalDateTime serverTime, List<DropView> drops) {
    }

    // ...
}
```

参考项目里这个类的字段和构造方法多注入了两个东西，`list()` 上还有一个 `@PublicApi` 注解，另外还有一个资格检查的接口，都是后面的章加的：`@PublicApi` 在「短信验证码登录」，资格检查在「实名和资格」。你现在只要注入 `DropQueryService`。

返回值除了发售列表，还带一个 `serverTime`，是服务端现在的时间。前端显示「距开放登记还有 3 分钟」这样的倒计时，要拿它算，不能拿手机自己的时钟算：用户的手机时间可能被改过，也可能本来就不准。

## 三、跑起来验证

下面把 7 个接口从头走一遍，成功的和失败的都有。命令里的 id 是在库里已经有两场发售时跑出来的，你那里拿到的 id 可能不同，后面的命令按你拿到的 id 改。请求体里写的是固定的日期，你跑的时候这些时间要是已经过去了，把开放、截止、抽签三个时间一起往后挪，不然发布会回 409（见 4.4）。先带着 DEBUG 日志启动应用：

```bash
mvn spring-boot:run -Dspring-boot.run.arguments="--logging.level.com.fairdrop.drop=DEBUG --logging.level.org.springframework.jdbc.support.JdbcTransactionManager=DEBUG"
```

1. 新建一场两个款式的草稿，回 201，`status` 是 `DRAFT`，`phase` 是 `UNAVAILABLE`。命令和输出就是第一节的那一组，这场发售是 3 号。

2. 两个款式同名，回 400，`code` 是 `DROP_SKU_NAME_DUPLICATE`，控制台里有 `Initiating transaction rollback`；查 4 号回 404；再建一场没有款式的草稿，拿到的是 5 号。命令和输出见 2.7 节。

3. 发布没有款式的 5 号，回 409 `DROP_SKUS_EMPTY`，再查 5 号，`status` 还是 `DRAFT`。命令和输出见 2.10 节。

4. 给 5 号补上一个款式，回 200，款式有了 id；再发布，回 200，`status` 变成 `PUBLISHED`，开放时间还没到，`phase` 是 `UPCOMING`：

   ```bash
   curl -s -X PUT -H 'Content-Type: application/json' \
     -d '{"title":"【07】云朵熊「海盐」补货（示例）","opensAt":"2026-12-27T20:00:00","closesAt":"2026-12-27T22:00:00","drawAt":"2026-12-28T12:00:00","paymentWindowMinutes":30,"skus":[{"name":"海盐·常规款","totalQuota":100}]}' \
     localhost:8080/api/admin/drops/5
   curl -s -X POST localhost:8080/api/admin/drops/5/publish
   ```

   ```text
   {"id":5,...,"status":"DRAFT","phase":"UNAVAILABLE",...,"skus":[{"id":9,"name":"海盐·常规款","totalQuota":100}]}
   {"id":5,...,"status":"PUBLISHED","phase":"UPCOMING",...,"skus":[{"id":9,"name":"海盐·常规款","totalQuota":100}]}
   ```

5. 5 号再发布一次、再改一次，都回 409 `DROP_NOT_DRAFT`，提示分别是「只有草稿能发布，这场发售现在是 PUBLISHED」和「只有草稿能修改，这场发售现在是 PUBLISHED」。

6. 取消已发布的 5 号，回 200，`status` 变成 `CANCELLED`；再取消一次，回 409：

   ```bash
   curl -s -X POST localhost:8080/api/admin/drops/5/cancel
   curl -s -X POST localhost:8080/api/admin/drops/5/cancel
   ```

   ```text
   {"id":5,...,"status":"CANCELLED","phase":"UNAVAILABLE",...}
   {"type":"about:blank","title":"Conflict","status":409,"detail":"只有草稿和已发布的发售能取消，这场发售现在是 CANCELLED","instance":"/api/admin/drops/5/cancel","code":"DROP_NOT_CANCELLABLE"}
   ```

7. 新建一场有款式的草稿（6 号），同时发 10 个发布请求，1 个 200、9 个 409。命令和输出见 2.10 节。

8. 用户端列表里能看到已发布的 6 号，草稿和已取消的 5 号不在里面。`serverTime` 是服务端当时的时间，每次不同：

   ```bash
   curl -s localhost:8080/api/drops
   ```

   ```text
   {"serverTime":"2026-11-29T12:55:15.657399","drops":[{"id":6,"title":"【07】云朵熊「海盐」并发发布（示例）","skin":"trendy-toy","status":"PUBLISHED","phase":"UPCOMING",...},...]}
   ```

9. 截止时间已经过了的草稿能存，发布时回 409：

   ```bash
   curl -s -X POST -H 'Content-Type: application/json' \
     -d '{"title":"【07】过期演示（示例）","opensAt":"2026-11-01T20:00:00","closesAt":"2026-11-01T22:00:00","drawAt":"2026-11-02T12:00:00","paymentWindowMinutes":30,"skus":[{"name":"海盐·常规款","totalQuota":10}]}' \
     localhost:8080/api/admin/drops
   curl -s -X POST localhost:8080/api/admin/drops/8/publish
   ```

   ```text
   {"id":8,...,"status":"DRAFT",...}
   {"type":"about:blank","title":"Conflict","status":409,"detail":"登记截止时间已经过了，发布出去也没人能登记","instance":"/api/admin/drops/8/publish","code":"DROP_ALREADY_CLOSED"}
   ```

10. 请求体有问题，回 400 `INVALID_REQUEST`。不带 `skus`：

    ```text
    {...,"status":400,"detail":"请求参数不合法","instance":"/api/admin/drops","code":"INVALID_REQUEST","errors":[{"message":"款式列表不能省略，还没有款式时传 []","field":"skus"}]}
    ```

    开放时间晚于截止时间，字段名是 `opensAtBeforeClosesAt`：

    ```text
    {...,"code":"INVALID_REQUEST","errors":[{"message":"开放登记时间要早于登记截止时间","field":"opensAtBeforeClosesAt"}]}
    ```

    标题只有空格、`skus` 写成 `[null,{"name":"海盐·常规款","totalQuota":0}]`，三处错误一起报出来，先后不固定：

    ```text
    {...,"code":"INVALID_REQUEST","errors":[{"message":"标题不能为空","field":"title"},{"message":"名额要大于 0","field":"skus[1].totalQuota"},{"message":"款式不能为空","field":"skus[0]"}]}
    ```

11. 管理端按状态过滤，每页 2 条。现在的草稿只剩 8 号和 3 号，新建的在前，`total` 是 2：

    ```bash
    curl -s 'localhost:8080/api/admin/drops?status=DRAFT&size=2'
    ```

    ```text
    {"items":[{"id":8,...,"status":"DRAFT",...},{"id":3,...,"status":"DRAFT",...}],"total":2,"page":1,"size":2}
    ```

12. 到库里看一眼 3 号和 4 号。`--default-character-set=utf8mb4` 让 `mysql` 按 UTF-8 显示，不加的话中文会变成问号：

    ```bash
    docker exec fairdrop-mysql-1 mysql -ufairdrop -pfairdrop --default-character-set=utf8mb4 fairdrop -e "SELECT id, title, status FROM fd_drop WHERE id IN (3, 4); SELECT id, drop_id, name, total_quota FROM fd_drop_sku WHERE drop_id IN (3, 4) ORDER BY id"
    ```

    ```text
    id	title	status
    3	【07】云朵熊「海盐」系列（示例）	DRAFT
    id	drop_id	name	total_quota
    5	3	海盐·常规款	200
    6	3	海盐·隐藏款	12
    ```

    没有 4 号发售，也没有 `drop_id` 是 4 的款式，回滚以后两张表里都没留下 4 号的东西。`mysql` 会先打一行密码写在命令行里的提醒，「门店管理」里说过，可以不管。

想拿参考项目对照，和「门店管理」一样，参考项目的 `/api/admin` 要求管理员登录：先按「环境准备」一章拿到管理员的 token 存进变量 `ADMIN`，每条管理端的命令加上 `-H "Authorization: Bearer $ADMIN"`。参考项目的 `src/test/java/com/fairdrop/drop/` 下有三个测试：`AdminDropIntegrationTest` 把上面这些情况都写成了测试，`PublishRulesTest` 测发布前检查，`DropPhaseTest` 测阶段的边界，自己的代码和它对不上时可以对照着看。

## 四、常见错误

### 4.1 时间带时区回 400 或者存进去差 8 小时

前端用 JavaScript 的 `new Date().toISOString()` 生成时间，得到的是 `"2026-12-20T12:00:00Z"` 这种带 `Z` 的 UTC 时间。传给这个接口，回 201，可是存进去的是 12 点，比想要的北京时间晚上 8 点早了 8 小时：

```text
{"id":9,"title":"【07】带Z（示例）",...,"opensAt":"2026-12-20T12:00:00",...}
```

字段是 `LocalDateTime`，没有时区。Jackson 看到末尾的 `Z`，按 UTC 读出 12 点，存进 `LocalDateTime` 时没有换算成北京时间，所以差了 8 小时，接口也不报错。换成带偏移量的 `"2026-12-20T20:00:00+08:00"`，Jackson 又解析不了，回 400，而且没有 `code`，因为这是 Spring MVC 自己处理的错误：

```text
{"type":"about:blank","title":"Bad Request","status":400,"detail":"Failed to read request","instance":"/api/admin/drops"}
```

这个接口约定时间按业务时区 Asia/Shanghai 的本地时间传，不带时区。前端要按北京时间拼出 `2026-12-20T20:00:00` 这样的字符串再发。

### 4.2 按状态过滤回 400 Failed to convert

```bash
curl -s 'localhost:8080/api/admin/drops?status=draft'
```

```text
{"type":"about:blank","title":"Bad Request","status":400,"detail":"Failed to convert 'status' with value: 'draft'","instance":"/api/admin/drops"}
```

Spring 把字符串转成枚举时按名字一个字母一个字母地对，`draft` 和 `DRAFT` 对不上。传大写的 `DRAFT`。

### 4.3 款式插入失败了发售那一行还在库里

建草稿时款式名重复，接口回了错误，库里却多出一场草稿，款式只插进去一部分。对照 2.8 节的三种情况检查：

- `createDraft` 上漏了 `@Transactional`，每条 INSERT 各自提交；
- `insertSkus` 里 `catch` 住 `DuplicateKeyException` 以后没有再抛异常，方法正常返回，事务提交了；
- 把 `insertSkus` 单独标了 `@Transactional`，`createDraft` 上没标，指望在 `createDraft` 里调它时开事务，可是这是同一个类里的调用，不经过代理。

按 2.7 节打开 `JdbcTransactionManager` 的 DEBUG 日志，看有没有 `Creating new transaction` 和 `Initiating transaction rollback` 这两行，就知道事务开没开、回没回滚。

### 4.4 发布回 409 DROP_ALREADY_CLOSED

```text
{"type":"about:blank","title":"Conflict","status":409,"detail":"登记截止时间已经过了，发布出去也没人能登记","instance":"/api/admin/drops/8/publish","code":"DROP_ALREADY_CLOSED"}
```

存草稿时不检查截止时间过没过，草稿可以先存着；发布时拿服务端现在的时间比，截止时间已经过去的发布不了。照着别处抄来的请求体里时间是过去的，就会碰到这个。用 PUT 把三个时间改到以后，再发布。

### 4.5 列表页没有数据时回 500

库里还没有发售、或者按状态过滤以后一场都没有时，列表接口回 500，日志里是 MySQL 的 1064 语法错误。`selectByDropIds` 里少了开头那个判断：id 列表是空的，拼出来的是 `WHERE drop_id IN ()`，括号里什么都没有，MySQL 不认。把这几行补上：

```java
        if (dropIds.isEmpty()) {
            // IN () 是非法的 SQL
            return List.of();
        }
```

## 五、面试会怎么问

**问：两个管理员同时点发布，怎么保证只发布一次？**

用条件更新：`UPDATE fd_drop SET status = 'PUBLISHED' WHERE id = ? AND status = 'DRAFT'`，看影响的行数，1 是这次发布成了，0 是已经被别人发布或取消了，回 409。判断和修改在同一条语句里，InnoDB 执行 UPDATE 时锁住这一行，第二条 UPDATE 要等第一个事务提交，拿到锁以后再判断 WHERE，看到的已经是 PUBLISHED，改不到行。我用 10 个并发请求打同一场草稿，跑了两次，都是 1 个 200、9 个 409。先 SELECT 出状态、在 Java 里判断、再 UPDATE 不行，两个请求可能都在对方 UPDATE 之前读到 DRAFT。

这和乐观锁是一个思路：乐观锁一般用一个版本号列，这里状态本身起了版本号的作用，改的时候带上「还是草稿」这个条件，改不到就说明别人先改过了。

**问：@Transactional 什么时候会不起作用？**

要先知道它是怎么起作用的：Spring 给带 `@Transactional` 的类生成一个代理，别的类注入的是代理，调用先进代理，代理开事务、调你写的那个方法、再提交或回滚。所以不起作用的常见情况有三种：一是同一个类里方法互相调用，走的是 `this`，不经过代理；二是抛出的是检查型异常，默认只对运行时异常回滚，要回滚得写 `rollbackFor`；三是异常在方法里被 `catch` 住没有再抛，方法正常返回，Spring 就提交了。项目里发布要在事务提交以后预热 Redis，事务边界得在方法中间，拆成同类的另一个 `@Transactional` 方法又会碰到第一种情况，所以发布用的是 `TransactionTemplate`。

**问：列表页每场发售都要带上款式，你怎么查的？**

不在循环里一场一场查，那样一页 20 场就是 1 条查发售加 20 条查款式，叫 N+1 查询，每条 SQL 都要和数据库来回一趟。我先查出这一页的发售，再用 `WHERE drop_id IN (...)` 一条 SQL 查出这些发售的全部款式，在 Java 里用 `groupingBy` 按 `dropId` 分组，再挂回各自的发售。加上查总数的 COUNT，一页一共 3 条 SQL，打开 MyBatis 的 SQL 日志能看到。要注意 id 列表为空时不能拼 `IN ()`，MySQL 会报语法错误，所以空列表直接返回。

**问：「未开始」「登记中」「已截止」为什么不存进库里？**

这三个只取决于现在的时间和开放、截止时间，存进库里就得有一段程序准点去改，晚跑一分钟，这一分钟里库里写的就是错的。项目里库里只存管理员推动的状态（草稿、已发布、已抽签、已取消），阶段每次查询时拿服务端的时钟现算，`Drop.phaseAt(now)` 里一个 `switch` 就算完了；截止时间不含，`now` 等于 `closesAt` 时已经截止。`now` 从外面传进来，测试时可以传固定的时间，把边界上的情况都测到。

下一章：[短信验证码登录](08-login.md)
