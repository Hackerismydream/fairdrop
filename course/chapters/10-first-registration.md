# 第一版登记

<callout kind="info" title="前置知识">
[实名和资格](09-real-name.md)，手上的工程能登录、能绑定实名、能问资格；[发售和款式的管理](07-drop-admin.md)，知道 `Drop.phaseAt(now)` 怎么算阶段、`Clock` 从哪来。
</callout>

<callout kind="abstract" title="这一章做什么">
写登记和「我的登记」两个接口。一次登记在处理请求的线程里从头做到尾：确认发售和款式，按外壳的规则判资格，按应用的 `Clock` 判登记期，然后 INSERT 一行，这一行提交了才回答「登记成功」。一人一签靠 `(drop_id, user_id)` 唯一索引，INSERT 撞上它，就回头查库里那一行，回答「已登记」，或者告诉用户款式不能换。最后看这一版的两个现象：每次登记都同步写一次库；截止按各个实例自己的时钟判。

读完你应该能：从登录、实名一直走到登记成功；说清楚为什么不先查「登记过没有」再插；说清楚受理时间为什么截到毫秒、正好到截止那一刻为什么已经不收；用固定的时钟测截止的边界；说出这一版的两个现象是怎么回事。
</callout>

## 一、这一章要做出什么

到上一章，用户能登录、能实名、能问自己能不能登记。这一章写登记本身，两个接口：

| 方法 | 路径 | 做什么 | 要登录吗 |
|---|---|---|---|
| POST | `/api/drops/{dropId}/registrations` | 登记一场发售，请求体里带选的款式 | 要 |
| GET | `/api/drops/{dropId}/registrations/me` | 我在这场发售里的登记 | 要 |

写完以后，一个新用户从登录走到登记成功是这样的。先按「短信验证码登录」登录一个新手机号，token 存进变量 `TOKEN`，然后：

```bash
curl -s -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"skuId":1}' localhost:8080/api/drops/1/registrations
curl -s -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"realName":"周九","idNumber":"110105200010100056"}' localhost:8080/api/users/me/real-name
curl -s -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"skuId":1}' localhost:8080/api/drops/1/registrations
curl -s -H "Authorization: Bearer $TOKEN" localhost:8080/api/drops/1/registrations/me
curl -s -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"skuId":1}' localhost:8080/api/drops/1/registrations
```

```text
{"type":"about:blank","title":"Forbidden","status":403,"detail":"潮玩发售需要先完成实名认证","instance":"/api/drops/1/registrations","code":"REAL_NAME_REQUIRED"}
{"id":90,"nickname":"用户_skmgtx","role":"USER","phone":"139****0201","realNameVerified":true}
{"status":"REGISTERED","message":"登记成功","dropId":1,"skuId":1,"acceptedAt":"2026-11-29T15:09:11.544"}
{"dropId":1,"status":"REGISTERED","skuId":1,"acceptedAt":"2026-11-29T15:09:11.544","message":"已登记","verifying":false}
{"status":"ALREADY_REGISTERED","message":"你已经登记过这场发售","dropId":1,"skuId":1,"acceptedAt":"2026-11-29T15:09:11.544"}
```

没实名时登记回 403；实名以后登记成功，`acceptedAt` 是受理时间；马上查「我的登记」就是已登记；再登记一次，回的是「已经登记过」，受理时间还是第一次的。1 号发售是「环境准备」里参考项目建的那场登记中的潮玩发售，1 号款式是它的「晴空·常规款」。

出错的情况：

| 情况 | 状态码和 `code` |
|---|---|
| 没选款式，或者款式 id 不是正数 | 400 `INVALID_REQUEST` |
| 款式不属于这场发售 | 400 `SKU_NOT_IN_DROP` |
| 没登录 | 401 `UNAUTHENTICATED` |
| 不满足当前外壳的资格规则（潮玩：没实名） | 403 `REAL_NAME_REQUIRED` |
| 发售不存在、是草稿、已取消，或者不是当前外壳的 | 404 `DROP_NOT_FOUND` |
| 登记还没开始 | 409 `REGISTRATION_NOT_OPEN` |
| 登记已经截止，或者这场已经抽过签 | 409 `REGISTRATION_CLOSED` |
| 登记过了，这次换了一个款式 | 409 `REGISTRATION_SKU_LOCKED` |

参考项目里，登记有三种「确认模式」，用配置 `fairdrop.registration.ack-mode` 选。这一章写的是同步写库，配置值是 `SYNC_DB`；另外两种先在 Redis 里收下登记、再经消息队列写库，第 12 章讲。参考项目默认用的是另外一种，想拿它对照这一章，按 2.8 节切到 `SYNC_DB`。

## 二、一步步写

这一章的代码块都省掉了文件开头的 `package` 和 `import`，IDE 会提示你导入。新建的类都放在 `com.fairdrop.registration` 包和它下面的 `syncdb` 包里，和参考项目一样。

### 2.1 登记表和实体类

登记表 `fd_registration` 在「库表设计」里已经建好了，再看一遍：

```sql
CREATE TABLE IF NOT EXISTS fd_registration (
    id          BIGINT          NOT NULL AUTO_INCREMENT,
    drop_id     BIGINT          NOT NULL,
    user_id     BIGINT          NOT NULL,
    sku_id      BIGINT          NOT NULL,
    accepted_at DATETIME(3)     NOT NULL COMMENT '受理时间（服务端时钟）',
    created_at  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '落库时间',
    PRIMARY KEY (id),
    -- 一场发售一人只能登记一次；Redis 去重丢了位，这里是最终兜底
    UNIQUE KEY uk_registration_drop_user (drop_id, user_id),
    KEY idx_registration_drop_sku (drop_id, sku_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '登记';
```

这一章用到其中三样：

- `uk_registration_drop_user (drop_id, user_id)`：同一场发售、同一个用户只能有一行，一人一签就靠它。注释里说的 Redis 是第 12 章的事，这一章没有 Redis 去重，唯一索引是唯一的一道；
- `accepted_at`：受理时间，由应用写，取的是判断「还没截止」的那一刻；
- `created_at`：这一行写进库的时间，INSERT 时不给值，MySQL 用自己的时钟填。

实体类 `Registration` 和这张表一一对应，在 `com.fairdrop.registration` 包里新建：

```java
/**
 * 一条登记，对应 fd_registration。(drop_id, user_id) 唯一。
 *
 * <p>acceptedAt 是受理时间：BROKER_CONFIRM、REDIS_STREAM 下是 Redis 受理时的时间（Lua 里 redis.call('TIME') 的结果），
 * SYNC_DB 下是应用的 Clock 判登记阶段时的那个时刻。createdAt 是落库时间（数据库默认值）。
 * 前两种模式下两者之间隔着消息队列；判断「是不是截止前登记的」只看 acceptedAt。
 */
@TableName("fd_registration")
public class Registration {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long dropId;
    private Long userId;
    private Long skuId;
    private LocalDateTime acceptedAt;
    private LocalDateTime createdAt;

    public static Registration of(long dropId, long userId, long skuId, LocalDateTime acceptedAt) {
        Registration r = new Registration();
        r.setDropId(dropId);
        r.setUserId(userId);
        r.setSkuId(skuId);
        r.setAcceptedAt(acceptedAt);
        return r;
    }

    // ...
}
```

`// ...` 省掉的是每个字段的 getter 和 setter。

- `@TableName("fd_registration")` 告诉 MyBatis-Plus 这个类对应哪张表，字段名 `dropId` 自动对应列名 `drop_id`，和门店、发售一样；
- `@TableId(type = IdType.AUTO)`：主键用 MySQL 的自增，INSERT 以后 MyBatis-Plus 把生成的 id 填回这个对象；
- `of` 是一个静态工厂方法，建一条新登记只要四样：哪场发售、哪个用户、哪个款式、受理时间。`id` 和 `createdAt` 不用填，前者由自增生成，后者由 MySQL 的默认值填；
- 类上的注释提到了 `BROKER_CONFIRM`、`REDIS_STREAM` 两种模式，就是第一节说的另外两种确认模式，照原样留着。这一章只用 `SYNC_DB` 那一句：受理时间是应用的 `Clock` 判登记阶段时的那个时刻。

### 2.2 Mapper 和登记状态

`RegistrationMapper` 只要一个按发售和用户查一行的方法：

```java
@Mapper
public interface RegistrationMapper extends BaseMapper<Registration> {

    // ...

    default Registration findOne(long dropId, long userId) {
        return selectOne(new LambdaQueryWrapper<Registration>()
                .eq(Registration::getDropId, dropId)
                .eq(Registration::getUserId, userId));
    }

    // ...
}
```

两处 `// ...` 省掉的是参考项目里第 12 章才用到的几个方法：按批写入、数一场的登记人数、查一场有没有登记、取一场的全部登记，这一章都不用写。

- `extends BaseMapper<Registration>` 带来了 `insert`、`selectOne` 这些现成的方法，2.5 节的 INSERT 用的就是 `insert`；
- `findOne` 是接口里的 `default` 方法，用 `LambdaQueryWrapper` 拼出 `WHERE (drop_id = ? AND user_id = ?)`。`selectOne` 查到多于一行会抛异常，这里不会：唯一索引保证最多一行。

登记状态是一个枚举 `RegistrationStatus`：

```java
/** 登记接口和「查自己的登记」返回的状态。 */
public enum RegistrationStatus {
    /** 登记成功：BROKER_CONFIRM 下是 broker 已确认落盘；REDIS_STREAM 下是 Redis 已受理；SYNC_DB 下是这一行已经写进库。 */
    REGISTERED,
    /** 已经登记过（数据库里已有记录；REDIS_STREAM 下是去重位已存在）。 */
    ALREADY_REGISTERED,
    /** 已受理但还不能说成功：确认失败、确认超时，或者还在队列里没落库。 */
    PROCESSING,
    /** 没有登记。 */
    NOT_REGISTERED
}
```

同步写库只用到其中三个：`REGISTERED`、`ALREADY_REGISTERED`、`NOT_REGISTERED`。`PROCESSING` 是另外两种模式的，登记先收下、还没写进库的时候用。「环境准备」2.6 节在参考项目上登记完，马上查「我的登记」看到的就是它。这一章的登记写完库才返回，用不上这个状态，枚举照原样抄，四个值都留着。

### 2.3 登记的处理顺序

登记要用到 403。「实名和资格」的资格检查接口是把结果放在响应体里回的，`BizException` 还没有 403 的工厂方法，在 `unauthorized` 后面加一个：

```java
    public static BizException forbidden(String code, String message) {
        return new BizException(HttpStatus.FORBIDDEN, code, message);
    }
```

然后在 `com.fairdrop.registration.syncdb` 包里新建 `SyncDbRegistrationService`：

```java
/**
 * 同步写库的登记（ack-mode=SYNC_DB）：一次登记在请求线程里从头做到尾，INSERT 提交了才回答成功。
 *
 * <pre>
 * 1. 发售对当前外壳可见？                     否 → 404 DROP_NOT_FOUND
 * 2. 款式属于这场发售？                       否 → 400 SKU_NOT_IN_DROP
 * 3. 用户存在？                               否 → 401
 * 4. 外壳的资格规则（潮玩：完成实名）         否 → 403 REAL_NAME_REQUIRED
 * 5. 按应用的 Clock 取「现在」，判登记阶段    还没开始 → 409 REGISTRATION_NOT_OPEN，已截止 → 409 REGISTRATION_CLOSED
 * 6. INSERT 一行，受理时间就是第 5 步的「现在」 → 200 REGISTERED
 *    撞上 (drop_id, user_id) 唯一索引：这个人已经登记过，查出库里那一行
 *      款式一样   → 200 ALREADY_REGISTERED，款式和受理时间都是库里的
 *      款式不一样 → 409 REGISTRATION_SKU_LOCKED，第一次选的款式不能换
 * </pre>
 *
 * 一人一签只靠唯一索引：不先查「登记过没有」再插。先查再插的话，同一个人同时提交两次，两边都查到「没有」，
 * 两边都会去插；唯一索引让第二条 INSERT 直接失败，失败的那一边再回头查库，回答「已登记」。
 */
@Service
public class SyncDbRegistrationService {

    private final DropQueryService dropQueryService;
    private final DropSkuMapper skuMapper;
    private final UserService userService;
    private final SkinRegistry skins;
    private final RegistrationMapper registrationMapper;
    private final Clock clock;

    public SyncDbRegistrationService(DropQueryService dropQueryService, DropSkuMapper skuMapper,
                                     UserService userService, SkinRegistry skins,
                                     RegistrationMapper registrationMapper, Clock clock) {
        this.dropQueryService = dropQueryService;
        this.skuMapper = skuMapper;
        this.userService = userService;
        this.skins = skins;
        this.registrationMapper = registrationMapper;
        this.clock = clock;
    }

    /**
     * 登记的结果。
     *
     * @param status REGISTERED：这次新写进库的；ALREADY_REGISTERED：库里本来就有
     * @param row    库里的那一行（款式、受理时间都以它为准）
     */
    public record Result(RegistrationStatus status, Registration row) {
    }

    /**
     * 我在这场发售里的登记，GET /me 的响应体。字段和另外两种确认模式的一样，前端按同一套字段显示。
     *
     * @param verifying 总是 false。前端用它显示「系统正在核对」，同步写库没有这种状态
     */
    public record MyRegistration(long dropId, RegistrationStatus status, Long skuId, LocalDateTime acceptedAt,
                                 String message, boolean verifying) {
    }

    /** 登记一场发售。不满足条件时抛 {@link BizException}，由全局异常处理转成 4xx。 */
    public Result register(long userId, long dropId, long skuId) {
        Drop drop = dropQueryService.requireVisible(dropId);
        requireSkuOf(drop, skuId);
        User user = userService.require(userId);
        EligibilityResult eligibility = skins.eligibility()
                .check(new Registrant(user.getId(), user.realNameVerified()), drop);
        if (!eligibility.eligible()) {
            throw BizException.forbidden(eligibility.reasonCode(), eligibility.message());
        }

        // 截止就按这台应用实例的时钟判：「现在」早于截止时间才收，正好到截止那一毫秒已经不收。
        // 受理时间也用这同一个「现在」，判阶段用的时刻和写进库的时刻是同一个。
        // 截到毫秒，因为 accepted_at 是 DATETIME(3)：多出来的微秒 MySQL 会四舍五入，
        // 截止前不到 1 毫秒受理的登记，存进库可能正好等于截止时间，看上去像截止后才登记的
        LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MILLIS);
        DropPhase phase = drop.phaseAt(now);
        if (phase == DropPhase.UPCOMING) {
            throw BizException.conflict("REGISTRATION_NOT_OPEN", "登记还没开始");
        }
        if (phase != DropPhase.OPEN) {
            // requireVisible 已经挡掉了草稿和已取消的，剩下的不是登记中就是已截止（已抽签的也算已截止）
            throw BizException.conflict("REGISTRATION_CLOSED", "登记已截止");
        }

        Registration row = Registration.of(dropId, userId, skuId, now);
        try {
            // 连接是自动提交的：一条 INSERT 就是一个事务，insert 返回时这一行已经提交，这时才能说「登记成功」
            registrationMapper.insert(row);
            return new Result(RegistrationStatus.REGISTERED, row);
        } catch (DuplicateKeyException e) {
            return alreadyRegistered(dropId, userId, skuId);
        }
    }

    // ...

    private void requireSkuOf(Drop drop, long skuId) {
        boolean belongs = skuMapper.exists(new LambdaQueryWrapper<DropSku>()
                .eq(DropSku::getId, skuId)
                .eq(DropSku::getDropId, drop.getId()));
        if (!belongs) {
            throw BizException.badRequest("SKU_NOT_IN_DROP", "款式不属于这场发售");
        }
    }

    // ...
}
```

两处 `// ...` 是 2.6 节的 `alreadyRegistered` 和 2.7 节的 `findMine`，写完那两个方法再编译。

类上的注释把整个处理顺序列成了六步。构造方法注入的六样东西，前几章都有了：

- `DropQueryService` 和 `DropSkuMapper` 是「发售和款式的管理」写的，`requireVisible` 是「实名和资格」补上的；
- `UserService` 是「短信验证码登录」写的，`require(userId)` 按 id 取用户，取不到回 401；
- `SkinRegistry` 是「实名和资格」的，`skins.eligibility()` 拿到当前外壳的资格规则；
- `Clock` 是「发售和款式的管理」里 `ClockConfig` 提供的应用时钟。

两个 `record` 是返回值：`Result` 给登记接口用，带着状态和库里的那一行；`MyRegistration` 是「我的登记」的响应体，2.7 节用。

`register` 前四步和资格检查接口几乎一样：

1. `requireVisible` 找发售，用户看不到的一律 404；
2. `requireSkuOf` 确认款式属于这场发售。`skuMapper.exists(...)` 是 MyBatis-Plus 的方法，拼出 `SELECT COUNT( * ) AS total FROM fd_drop_sku WHERE (id = ? AND drop_id = ?)`，数出来大于 0 就是 true。别的发售的款式 id 也是存在的，只查 `id` 挡不住，所以条件里带上 `drop_id`；
3. `userService.require` 取用户；
4. 资格规则不通过，抛 `BizException.forbidden`，`code` 和提示都是规则给的，潮玩外壳是 `REAL_NAME_REQUIRED`。

第 5 步才取「现在」、判登记期，第 6 步 INSERT，下面两节分开讲。

<callout kind="predict" title="一个没实名的用户，去登记一场已经截止的发售，回什么">
- [x] 403 REAL_NAME_REQUIRED
- [ ] 409 REGISTRATION_CLOSED
- [ ] 先回 409，实名以后再登记才回 403

回 403。代码先判资格，资格不通过就抛异常，走不到判登记期那一步。2 号发售是「环境准备」里那场已经截止的发售，我用一个没实名的账号去登记，回的是 403 `REAL_NAME_REQUIRED`。参考项目的测试 `eligibility_isCheckedBeforeThePhase` 测的就是这个顺序。
</callout>

和时间无关的检查都放在前面，取「现在」、判登记期放在最后，紧挨着 INSERT。

### 2.4 判登记期：用应用的 Clock

上面 `register` 里判登记期的是这一段，单独拿出来看：

```java
        // 截止就按这台应用实例的时钟判：「现在」早于截止时间才收，正好到截止那一毫秒已经不收。
        // 受理时间也用这同一个「现在」，判阶段用的时刻和写进库的时刻是同一个。
        // 截到毫秒，因为 accepted_at 是 DATETIME(3)：多出来的微秒 MySQL 会四舍五入，
        // 截止前不到 1 毫秒受理的登记，存进库可能正好等于截止时间，看上去像截止后才登记的
        LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MILLIS);
        DropPhase phase = drop.phaseAt(now);
        if (phase == DropPhase.UPCOMING) {
            throw BizException.conflict("REGISTRATION_NOT_OPEN", "登记还没开始");
        }
        if (phase != DropPhase.OPEN) {
            // requireVisible 已经挡掉了草稿和已取消的，剩下的不是登记中就是已截止（已抽签的也算已截止）
            throw BizException.conflict("REGISTRATION_CLOSED", "登记已截止");
        }
```

**「现在」从应用的 `Clock` 取。** `LocalDateTime.now(clock)` 读的是这台应用所在机器的系统时间，时区是 `ClockConfig` 里配的 Asia/Shanghai。代码里不写 `LocalDateTime.now()`，测试时才能把时钟换成固定的，2.9 节就这么测。

**阶段用 `phaseAt` 算。** `phaseAt` 是「发售和款式的管理」写的。已发布的发售，`now` 早于开放时间是 `UPCOMING`，回 409 `REGISTRATION_NOT_OPEN`；`now.isBefore(closesAt)` 成立是 `OPEN`，可以登记；否则是 `CLOSED`。`isBefore` 是严格早于，`now` 正好等于截止时间时已经是 `CLOSED`，截止那一刻不收。已抽签（`DRAWN`）的发售不管时间，`phaseAt` 一律算 `CLOSED`。草稿和已取消的，`phaseAt` 算出来是 `UNAVAILABLE`，可是它们在第 1 步就 404 了，走不到这里，所以只剩 `OPEN` 和 `CLOSED` 两种，第二个 `if` 写成「不是 `OPEN`」。

**受理时间也是这个 `now`。** 判阶段用的是哪一刻，写进 `accepted_at` 的就是哪一刻。2.5 节的 `Registration.of(dropId, userId, skuId, now)` 用的就是它，不会出现「判的时候还没截止、写进去的时间已经过了截止」。

**为什么截到毫秒。** `LocalDateTime.now(clock)` 带着微秒，比如「实名和资格」日志里的 `2026-11-29T14:15:52.975242`。`accepted_at` 是 `DATETIME(3)`，只存 3 位小数，MySQL 收到更多位的小数时会四舍五入，不会直接截掉。在 MySQL 里试一下：

```bash
docker exec fairdrop-mysql-1 mysql -ufairdrop -pfairdrop -e "SELECT CAST('2026-12-01 11:59:59.9996' AS DATETIME(3)) AS rounded, CAST('2026-12-01 11:59:59.9994' AS DATETIME(3)) AS kept"
```

```text
rounded	kept
2026-12-01 12:00:00.000	2026-12-01 11:59:59.999
```

假设截止时间是 12:00:00，一个登记在 11:59:59.9996 被受理，判阶段时它早于截止，收下了；存进库却变成了 12:00:00.000，正好等于截止时间，以后谁来核对，都会以为它是截止以后才登记的。`truncatedTo(ChronoUnit.MILLIS)` 把毫秒以下的部分直接去掉，变成 11:59:59.999，判阶段和存进库用的是同一个值，存进去不会再变。

![顶上一行写着截止时间 12:00:00.000。左边一个框是 Clock 读到的「现在」11:59:59.9996，早于截止。它分出两根箭头：红色的箭头①不截，直接存进 DATETIME(3)，四舍五入成 12:00:00.000，旁边红字写着等于截止时间；箭头②先截到毫秒再存，存成 11:59:59.999，这个框是蓝色的，旁边写着早于截止时间。](../figures/10-truncate-millis.png)

*截止前不到 1 毫秒受理的登记，不截到毫秒就存，会四舍五入成正好截止那一刻；先截到毫秒，判阶段和存进库的是同一个值。*

MySQL 四舍五入还是截掉，由 `sql_mode` 里有没有 `TIME_TRUNCATE_FRACTIONAL` 决定，默认没有，就是四舍五入。代码里先截好，不依赖这个设置。

登记一场已经截止的发售（2 号），和一场还没开始的发售（这里是我用管理接口建的 11 号，换成你库里一场还没开始的发售的 id）：

```bash
curl -s -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"skuId":3}' localhost:8080/api/drops/2/registrations
curl -s -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"skuId":14}' localhost:8080/api/drops/11/registrations
```

```text
{"type":"about:blank","title":"Conflict","status":409,"detail":"登记已截止","instance":"/api/drops/2/registrations","code":"REGISTRATION_CLOSED"}
{"type":"about:blank","title":"Conflict","status":409,"detail":"登记还没开始","instance":"/api/drops/11/registrations","code":"REGISTRATION_NOT_OPEN"}
```

两个请求带的都是那场发售自己的款式，所以能走到判登记期。

### 2.5 INSERT 一行

判完登记期，`register` 最后是这一段：

```java
        Registration row = Registration.of(dropId, userId, skuId, now);
        try {
            // 连接是自动提交的：一条 INSERT 就是一个事务，insert 返回时这一行已经提交，这时才能说「登记成功」
            registrationMapper.insert(row);
            return new Result(RegistrationStatus.REGISTERED, row);
        } catch (DuplicateKeyException e) {
            return alreadyRegistered(dropId, userId, skuId);
        }
```

`Registration.of` 建出要写的这一行，受理时间是上一节的 `now`。`registrationMapper.insert(row)` 发出一条 INSERT：

```sql
INSERT INTO fd_registration ( drop_id, user_id, sku_id, accepted_at ) VALUES ( ?, ?, ?, ? )
```

`created_at` 不在里面，由 MySQL 的默认值填。

这个方法上没有 `@Transactional`。Spring Boot 默认的连接池让每个连接都是**自动提交**的：没有开事务时，每条语句执行完，MySQL 马上提交。一条 INSERT 本身就是一个事务，要么整行写进去，要么没写，所以不用再包一层事务。`insert` 正常返回，这一行就已经提交了，别的请求马上能查到它，这时候回答「登记成功」才算数。`insert` 也会把自增生成的 id 填回 `row`。

INSERT 撞上唯一索引时，MySQL 拒绝这一行，Spring 把错误翻译成 `DuplicateKeyException`，「实名和资格」里绑定实名时见过。这里接住它，交给 2.6 节的 `alreadyRegistered`。

登记成功以后，库里是这样一行：

```bash
docker exec fairdrop-mysql-1 mysql -ufairdrop -pfairdrop fairdrop -e "SELECT id, drop_id, user_id, sku_id, accepted_at, created_at FROM fd_registration WHERE drop_id = 1 AND user_id = 90"
```

```text
id	drop_id	user_id	sku_id	accepted_at	created_at
46	1	90	1	2026-11-29 15:09:11.544	2026-11-29 15:09:11.629
```

`accepted_at` 就是响应里的 `acceptedAt`。`created_at` 比它晚了几十毫秒，这个差是从哪来的，2.10 节再说。

### 2.6 一人一签

INSERT 撞上唯一索引，说明这个人在这场发售已经登记过。`alreadyRegistered` 写在 `register` 后面：

```java
    /** INSERT 撞上了 (drop_id, user_id) 唯一索引：按库里那一行回答。 */
    private Result alreadyRegistered(long dropId, long userId, long skuId) {
        Registration existing = registrationMapper.findOne(dropId, userId);
        if (existing == null) {
            // 撞唯一索引说明库里有这一行，登记又不会被删，查不到只能是哪里出了错
            throw new IllegalStateException("登记撞了唯一索引，却查不到已有的一行：dropId=" + dropId + " userId=" + userId);
        }
        if (existing.getSkuId() != skuId) {
            throw BizException.conflict("REGISTRATION_SKU_LOCKED", "你在这场发售已经选了款式 " + existing.getSkuId()
                    + "，登记后不能更换；登记状态请查看「我的登记」");
        }
        return new Result(RegistrationStatus.ALREADY_REGISTERED, existing);
    }
```

一步步看：

1. `findOne` 查出库里已有的那一行；
2. 查不到就抛 `IllegalStateException`。撞了唯一索引，库里一定有这一行，这一版又没有删登记的地方，查不到说明出了别的问题，不能随便回答一个状态。这个异常由全局异常处理转成 500；
3. 库里那一行的款式和这次不一样，回 409 `REGISTRATION_SKU_LOCKED`，提示里写着第一次选的是哪个款式。登记以后款式不能换；
4. 款式一样，回 `ALREADY_REGISTERED`，带着库里那一行。响应里的款式和受理时间都是第一次登记的，这一次的 `now` 没有用上。

`existing.getSkuId() != skuId` 左边是 `Long`，右边是 `long`，Java 先把 `Long` 拆箱成 `long` 再比，比的是数值。两边都是 `Long` 的话，`!=` 比的是是不是同一个对象，同样的数值也可能不相等，所以这里参数用 `long`。

打开 DEBUG 日志，看一次重复登记发了哪些 SQL。Spring Boot 的启动参数可以一次给几个，用空格分开：

```bash
mvn spring-boot:run "-Dspring-boot.run.arguments=--logging.level.com.fairdrop.registration=debug --logging.level.com.fairdrop.drop=debug --logging.level.com.fairdrop.user=debug"
```

已经登记过的账号再登记一次，日志里是这些（每行前面的时间、线程名、类名省掉了）：

```text
==>  Preparing: SELECT id,title,skin,opens_at,closes_at,draw_at,payment_window_minutes,status,created_at,updated_at FROM fd_drop WHERE id=?
==> Parameters: 1(Long)
<==      Total: 1
==>  Preparing: SELECT COUNT( * ) AS total FROM fd_drop_sku WHERE (id = ? AND drop_id = ?)
==> Parameters: 1(Long), 1(Long)
<==      Total: 1
==>  Preparing: SELECT id,phone,nickname,role,real_name_hash,real_name_verified_at,created_at,updated_at FROM fd_user WHERE id=?
==> Parameters: 90(Long)
<==      Total: 1
==>  Preparing: INSERT INTO fd_registration ( drop_id, user_id, sku_id, accepted_at ) VALUES ( ?, ?, ?, ? )
==> Parameters: 1(Long), 90(Long), 1(Long), 2026-11-29T15:27:47.632(LocalDateTime)
==>  Preparing: SELECT id,drop_id,user_id,sku_id,accepted_at,created_at FROM fd_registration WHERE (drop_id = ? AND user_id = ?)
==> Parameters: 1(Long), 90(Long)
<==      Total: 1
```

前三条是 2.3 节的发售、款式、用户。INSERT 后面没有 `<==    Updates: 1`，这条语句撞上唯一索引失败了；接着是 `findOne` 的 SELECT，查到 1 行，回答「已经登记过」。

同一个账号换一个款式再登记：

```bash
curl -s -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"skuId":2}' localhost:8080/api/drops/1/registrations
```

```text
{"type":"about:blank","title":"Conflict","status":409,"detail":"你在这场发售已经选了款式 1，登记后不能更换；登记状态请查看「我的登记」","instance":"/api/drops/1/registrations","code":"REGISTRATION_SKU_LOCKED"}
```

<callout kind="question" title="INSERT 撞上唯一索引，已经知道这个人登记过了，为什么还要再查一次库？">
撞唯一索引只说明「这场发售、这个用户已经有一行」，那一行选的是哪个款式、什么时候受理的，INSERT 的报错里没有。回答要用到这两样：款式一样才能回「已经登记过」，不一样要回 `REGISTRATION_SKU_LOCKED`；回「已经登记过」时，响应里的款式和受理时间也要是库里那一行的，用户看到的始终是第一次登记的结果。

所以多查的这一次只发生在重复登记的时候。第一次登记直接 INSERT 成功，不用查。
</callout>

为什么不在 INSERT 之前先查一下「登记过没有」？[库表设计](04-schema.md)的组件演示过：同一个人的两个请求同时到，两边都查到「没有」，然后都去插，没有唯一索引的话表里就有了两行。所以这一版不先查，直接 INSERT，靠唯一索引判断。

<callout kind="predict" title="同一个账号，同时发 10 个一样的登记请求，结果是什么">
- [x] 1 个 REGISTERED，9 个 ALREADY_REGISTERED，库里 1 行
- [ ] 10 个 REGISTERED，库里 10 行
- [ ] 1 个 REGISTERED，其余回 500

10 条 INSERT 都到了 MySQL，唯一索引只让一条写进去，另外 9 条撞上唯一索引，走 `alreadyRegistered`，款式一样，回「已经登记过」。我用一个刚实名的账号跑了一次，9 个 `ALREADY_REGISTERED`、1 个 `REGISTERED`，库里 1 行，命令在下面。
</callout>

用一个刚实名、还没登记过的账号试：

```bash
seq 1 10 | xargs -P 10 -I{} curl -s -X POST -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"skuId":2}' localhost:8080/api/drops/1/registrations | grep -o '"status":"[A-Z_]*"' | sort | uniq -c
```

```text
   9 "status":"ALREADY_REGISTERED"
   1 "status":"REGISTERED"
```

`seq 1 10 | xargs -P 10` 和「短信验证码登录」里一样，同时发 10 个请求。`grep -o` 从每个响应里取出 `status` 那一段，`sort | uniq -c` 数每种有几个。库里这个账号在 1 号发售只有一行：

```text
id	user_id	sku_id	accepted_at
105	92	2	2026-11-29 15:24:34.452
```

### 2.7 我的登记

`findMine` 写在 `SyncDbRegistrationService` 的最后：

```java
    /** 我在这场发售里的登记，只看库里有没有这一行。 */
    public MyRegistration findMine(long userId, long dropId) {
        dropQueryService.requireVisible(dropId);
        Registration row = registrationMapper.findOne(dropId, userId);
        if (row == null) {
            return new MyRegistration(dropId, RegistrationStatus.NOT_REGISTERED, null, null, "还没有登记", false);
        }
        return new MyRegistration(dropId, RegistrationStatus.REGISTERED, row.getSkuId(), row.getAcceptedAt(),
                "已登记", false);
    }
```

- 先 `requireVisible`，看不到的发售回 404，和登记一样；
- 库里没有这一行，是 `NOT_REGISTERED`，款式和受理时间是 `null`，「短信验证码登录」里加的 `default-property-inclusion: non_null` 让它们不出现在 JSON 里；
- 有这一行，是 `REGISTERED`，款式和受理时间从库里取；
- 最后一个参数 `verifying` 总是 false。`MyRegistration` 的字段和另外两种确认模式的一样，前端按同一套字段显示，同步写库用不上这个字段，也照样带着。

登记前、登记后各查一次，再查一场草稿：

```text
{"dropId":1,"status":"NOT_REGISTERED","message":"还没有登记","verifying":false}
{"dropId":1,"status":"REGISTERED","skuId":1,"acceptedAt":"2026-11-29T15:09:11.544","message":"已登记","verifying":false}
{"type":"about:blank","title":"Not Found","status":404,"detail":"发售不存在","instance":"/api/drops/3/registrations/me","code":"DROP_NOT_FOUND"}
```

### 2.8 Controller 和确认模式

在 `syncdb` 包里新建 `SyncDbRegistrationController`：

```java
@RestController
@RequestMapping("/api/drops/{dropId}/registrations")
public class SyncDbRegistrationController {

    private final SyncDbRegistrationService registrationService;

    public SyncDbRegistrationController(SyncDbRegistrationService registrationService) {
        this.registrationService = registrationService;
    }

    /** 登记一场发售。 */
    @PostMapping
    public RegistrationResponse register(@PathVariable long dropId, @Valid @RequestBody RegisterRequest request) {
        long userId = UserContext.require().id();
        SyncDbRegistrationService.Result result = registrationService.register(userId, dropId, request.skuId());
        String message = result.status() == RegistrationStatus.REGISTERED ? "登记成功" : "你已经登记过这场发售";
        Registration row = result.row();
        return new RegistrationResponse(result.status(), message, dropId, row.getSkuId(), row.getAcceptedAt());
    }

    /** 我在这场发售里的登记状态，以数据库为准。 */
    @GetMapping("/me")
    public SyncDbRegistrationService.MyRegistration me(@PathVariable long dropId) {
        return registrationService.findMine(UserContext.require().id(), dropId);
    }

    public record RegisterRequest(@NotNull(message = "请选择款式") @Positive(message = "款式不合法") Long skuId) {
    }

    /** 登记接口的响应体，字段和另外两种确认模式的一样。 */
    public record RegistrationResponse(RegistrationStatus status, String message, long dropId, long skuId,
                                       LocalDateTime acceptedAt) {
    }
}
```

- 类上的 `@RequestMapping` 里带着路径变量 `{dropId}`，两个方法各自用 `@PathVariable` 取出来；
- 两个接口都没有 `@PublicApi`，要登录，`UserContext.require().id()` 拿当前用户的 id，和「实名和资格」一样；
- `RegisterRequest` 只有一个字段 `skuId`。`@NotNull` 管没传，`@Positive` 管 0 和负数，不满足时回 400 `INVALID_REQUEST`，`errors` 里是括号里的提示。字段用 `Long` 不用 `long`：`long` 没传时是 0，分不出「没选」和「选了 0」；
- 登记接口按状态选一句提示，`REGISTERED` 是「登记成功」，`ALREADY_REGISTERED` 是「你已经登记过这场发售」。响应里的款式和受理时间都从 `row` 取，重复登记时 `row` 是库里那一行；
- 成功和已登记都是 200。这个接口返回时，库里已经有这一行了。

不传款式、款式传 0：

```text
{"type":"about:blank","title":"Bad Request","status":400,"detail":"请求参数不合法","instance":"/api/drops/1/registrations","code":"INVALID_REQUEST","errors":[{"message":"请选择款式","field":"skuId"}]}
{"type":"about:blank","title":"Bad Request","status":400,"detail":"请求参数不合法","instance":"/api/drops/1/registrations","code":"INVALID_REQUEST","errors":[{"message":"款式不合法","field":"skuId"}]}
```

款式传成 `"abc"` 这种转不成数字的值，回的是 400 `Failed to read request`，没有 `code`，「门店管理」4.4 节讲过这种情况。

**参考项目里的这个类多一行。** 参考项目的 `SyncDbRegistrationController` 类上还有一行 `@Conditional(AckModeConditions.SyncDb.class)`，类的注释也多一段，说的是同一件事：参考项目有三种确认模式，同步写库是其中一种，另外两种用的是另一个 Controller，两个 Controller 的路径一样，启动时按配置只注册其中一个。你的工程只有这一个 Controller，这一行和对应的 `import` 不用写。

参考项目的 `application.yml` 里是这样配的：

```yaml
fairdrop:
  # ...
  registration:
    # 确认模式三选一。SYNC_DB：同步写库，请求线程里 INSERT 提交了才算成功，不用 Redis 去重、不走 MQ、不回 202，截止按应用的 Clock 判
    # BROKER_CONFIRM（默认，broker 确认落盘才算成功）/ REDIS_STREAM（对照组，Redis 受理即成功）
    ack-mode: BROKER_CONFIRM
    # ...
```

默认是 `BROKER_CONFIRM`。想让参考项目按这一章的方式登记，启动时把这个配置改成 `SYNC_DB`，不用改文件：

```bash
mvn spring-boot:run -Dspring-boot.run.arguments=--fairdrop.registration.ack-mode=SYNC_DB
```

`-Dspring-boot.run.arguments=` 后面的部分会原样交给应用，`--配置名=值` 是 Spring Boot 在命令行上覆盖一项配置的写法。另外两种模式第 12 章讲。

起来以后，用「环境准备」里管理员的 token（变量 `ADMIN`）查一下当前的模式。这个管理接口是第 12 章的，这里只用它返回的 `ackMode`：

```bash
curl -s -H "Authorization: Bearer $ADMIN" localhost:8080/api/admin/drops/1/draw-readiness | grep -o '"ackMode":"[A-Z_]*"'
```

```text
"ackMode":"SYNC_DB"
```

到这里两个接口都写完了。下面这个组件把这一章的 7 个请求一步步走一遍：每个请求经过拦截器、Controller、`SyncDbRegistrationService`、发售和款式、用户和资格规则、`Clock`，最后到 MySQL；右边是 `fd_registration` 里相关的行，和代码这一步手上拿着的东西。用上面的下拉框切换请求：

:::widget widgets/10-registration-flow.html height=1400

[组件里看第一次登记怎么写进一行](#widget:10-registration-flow?path=ok&step=end)，[看同一个人再登记一次怎么撞上唯一索引、回头查库](#widget:10-registration-flow?path=again&step=end)，[看同一个人的两个请求同时到时，唯一索引怎么只放一条进去](#widget:10-registration-flow?path=race&step=end)，[看截止以后的登记停在哪一步](#widget:10-registration-flow?path=closed&step=end)。

### 2.9 用固定的时钟测截止

截止的边界只差一毫秒，手动发请求很难正好打在那一刻。参考项目的 `src/test/java/com/fairdrop/registration/syncdb/SyncDbRegistrationServiceTest.java` 把时钟固定住来测，把整个文件复制到你的工程里同样的位置。下面摘它的几段：

```java
/**
 * 同步写库的登记：判阶段、判资格、INSERT、重复键。数据库是假的（Mapper 用 Mockito），时钟是固定的，
 * 每个用例把「现在」放在截止前后不同的位置。
 */
class SyncDbRegistrationServiceTest {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final LocalDateTime OPENS = LocalDateTime.of(2026, 12, 1, 10, 0);
    private static final LocalDateTime CLOSES = LocalDateTime.of(2026, 12, 1, 12, 0);
    private static final long DROP_ID = 7;
    private static final long SKU_A = 70;
    private static final long SKU_B = 71;
    private static final long USER_ID = 42;

    private final DropQueryService dropQueryService = mock(DropQueryService.class);
    private final DropSkuMapper skuMapper = mock(DropSkuMapper.class);
    private final UserService userService = mock(UserService.class);
    private final RegistrationMapper registrationMapper = mock(RegistrationMapper.class);
    private static final SkinRegistry SKINS = new SkinRegistry("trendy-toy", List.of(new TrendyToyEligibilityPolicy()),
            List.of(new TrendyToyQuotaBucketing()), List.of(new TrendyToyFulfillmentMethod()));

    private Drop drop;

    @BeforeEach
    void setUp() {
        drop = new Drop();
        drop.setId(DROP_ID);
        drop.setSkin("trendy-toy");
        drop.setOpensAt(OPENS);
        drop.setClosesAt(CLOSES);
        drop.setStatus(DropStatus.PUBLISHED);
        when(dropQueryService.requireVisible(DROP_ID)).thenReturn(drop);
        when(skuMapper.exists(any())).thenReturn(true);
        when(userService.require(USER_ID)).thenReturn(user(true));
    }

    // ...

    @Test
    void oneMillisecondBeforeClosing_isAccepted_andThatInstantIsTheAcceptedTime() {
        LocalDateTime now = CLOSES.minusNanos(1_000_000);

        SyncDbRegistrationService.Result result = at(now).register(USER_ID, DROP_ID, SKU_A);

        assertThat(result.status()).isEqualTo(RegistrationStatus.REGISTERED);
        Registration inserted = insertedRow();
        assertThat(inserted.getDropId()).isEqualTo(DROP_ID);
        assertThat(inserted.getUserId()).isEqualTo(USER_ID);
        assertThat(inserted.getSkuId()).isEqualTo(SKU_A);
        assertThat(inserted.getAcceptedAt()).isEqualTo(now);
        // 回答用的就是写进去的这一行
        assertThat(result.row()).isSameAs(inserted);
    }

    @Test
    void closingInstantAndLater_are409Closed_andNothingIsWritten() {
        // 截止时间不含：正好到截止那一刻已经不收
        assertConflict(() -> at(CLOSES).register(USER_ID, DROP_ID, SKU_A), "REGISTRATION_CLOSED");
        assertConflict(() -> at(CLOSES.plusSeconds(30)).register(USER_ID, DROP_ID, SKU_A), "REGISTRATION_CLOSED");
        verify(registrationMapper, never()).insert(any(Registration.class));
    }

    // ...

    @Test
    void acceptedTime_isCutToMilliseconds_soItCannotRoundUpOntoTheDeadline() {
        // 截止前 1 纳秒：不截的话，存进 DATETIME(3) 会四舍五入成正好截止那一刻
        SyncDbRegistrationService.Result result = at(CLOSES.minusNanos(1)).register(USER_ID, DROP_ID, SKU_A);

        assertThat(result.status()).isEqualTo(RegistrationStatus.REGISTERED);
        assertThat(insertedRow().getAcceptedAt()).isEqualTo(CLOSES.minusNanos(1_000_000));
    }

    // ...

    /** 时钟停在 now 的服务。 */
    private SyncDbRegistrationService at(LocalDateTime now) {
        Clock clock = Clock.fixed(now.atZone(ZONE).toInstant(), ZONE);
        return new SyncDbRegistrationService(dropQueryService, skuMapper, userService, SKINS, registrationMapper,
                clock);
    }

    // ...
}
```

`// ...` 省掉的是另外 9 个用例和几个小工具方法：`insertedRow()` 取出传给 `insert` 的那一行，`assertConflict` 检查抛的是 409 和给定的 `code`，`user(true)` 建一个已实名的用户。

这个测试不起 Spring，也不连数据库：

- `mock(DropQueryService.class)` 是 Mockito 造的假对象，方法默认什么都不做、返回 `null` 或 0。`when(...).thenReturn(...)` 规定它被这样调用时返回什么，比如 `requireVisible(7)` 返回 `setUp` 里建的那场发售，开放 10:00、截止 12:00；
- `at(now)` 用 `Clock.fixed` 建一个停在 `now` 的时钟，再用它 new 一个服务。`Clock.fixed` 不会走，每次读都是同一个时刻，所以 `at(CLOSES)` 读到的「现在」就是正好 12:00:00；
- `verify(registrationMapper, never()).insert(...)` 检查 `insert` 一次都没被调用过：409 的时候不能往库里写。

三个用例测的是截止的边界：截止前 1 毫秒收下，受理时间就是那一刻；正好截止和截止后 30 秒都回 409，没有写库；截止前 1 纳秒，受理时间截成截止前 1 毫秒。另外 9 个测开放前、正好开放、已抽签、没实名、资格先于登记期、别的发售的款式、重复登记的两种结果、「我的登记」。

只跑这一个测试类：

```bash
mvn test -Dtest=SyncDbRegistrationServiceTest
```

最后几行：

```text
[INFO] Tests run: 12, Failures: 0, Errors: 0, Skipped: 0
[INFO] 
[INFO] ------------------------------------------------------------------------
[INFO] BUILD SUCCESS
[INFO] ------------------------------------------------------------------------
```

### 2.10 这一版的两个现象

功能到这里都对了。下面看这一版的两个现象，只看它们是什么样子。

**每次登记都同步写一次库。** 用 2.6 节的命令打开 DEBUG 日志，一次成功的登记是这些 SQL：

```text
==>  Preparing: SELECT id,title,skin,opens_at,closes_at,draw_at,payment_window_minutes,status,created_at,updated_at FROM fd_drop WHERE id=?
==> Parameters: 16(Long)
<==      Total: 1
==>  Preparing: SELECT COUNT( * ) AS total FROM fd_drop_sku WHERE (id = ? AND drop_id = ?)
==> Parameters: 19(Long), 16(Long)
<==      Total: 1
==>  Preparing: SELECT id,phone,nickname,role,real_name_hash,real_name_verified_at,created_at,updated_at FROM fd_user WHERE id=?
==> Parameters: 62(Long)
<==      Total: 1
==>  Preparing: INSERT INTO fd_registration ( drop_id, user_id, sku_id, accepted_at ) VALUES ( ?, ?, ?, ? )
==> Parameters: 16(Long), 62(Long), 19(Long), 2026-11-29T15:10:59.980(LocalDateTime)
<==    Updates: 1
```

每行前面省掉的线程名，这 12 行都是同一个，是 Tomcat 处理这个请求的线程（名字形如 `http-nio-8080-exec-8`）。三条 SELECT、一条 INSERT 一条接一条地发，每一条都要等 MySQL 回了结果才发下一条；等到 `Updates: 1`，这一行提交了，这个线程才去写响应。这段时间里，这个线程和它借的数据库连接都在等 MySQL。

一个用户登记，就是一条 INSERT 落到 MySQL 上。发售开始时很多人同时登记，就是这么多条 INSERT 同时落到同一个 MySQL 上，每一条都占着一个请求线程等它提交。

![左边一列三个框是同时到的登记请求，中间一列三个框是各自的请求线程，每个线程框里写着三次 SELECT、一次 INSERT、等提交；每个请求一根箭头指向自己的线程，三个线程各一根箭头都指向右边同一个 MySQL 框，MySQL 框是蓝色的，三根箭头汇合处写着每个登记一条 INSERT。](../figures/10-sync-write.png)

*这一版里，每个登记都在自己的请求线程里写一次库，所有的 INSERT 都落在同一个 MySQL 上。*

它能撑多少，要用压测量，那是下一章的事。

**截止看的是各实例本机的时钟。** 2.4 节说过，「现在」是从应用的 `Clock` 取的，读的是应用所在那台机器的系统时间。我在截止前后试了一次：用管理接口建一场 15:11:00 截止的发售（16 号），截止前用一批已实名的账号一个接一个地登记，一直发到截止以后。截止以后到的都回了 409，收下的最后三条是：

```bash
docker exec fairdrop-mysql-1 mysql -ufairdrop -pfairdrop fairdrop -e "SELECT user_id, accepted_at, created_at FROM fd_registration WHERE drop_id = 16 ORDER BY accepted_at DESC LIMIT 3"
```

```text
user_id	accepted_at	created_at
62	2026-11-29 15:10:59.980	2026-11-29 15:11:00.078
61	2026-11-29 15:10:59.942	2026-11-29 15:11:00.039
60	2026-11-29 15:10:59.908	2026-11-29 15:11:00.007
```

按 `accepted_at`，三条都在截止前；按 `created_at`，三条都在截止后。上面那段日志就是 62 号这一条：取完「现在」紧接着就发了 INSERT，中间只建了一个对象，可两列差了将近 100 毫秒。

两列来自两个时钟。`accepted_at` 是应用读自己机器的时间，`created_at` 是 MySQL 读它那台机器的时间。我的机器是一台 Apple M1 Pro 的笔记本，应用直接跑在 macOS 上，MySQL 跑在 Colima 的虚拟机里，两边各有各的时钟。日志每行开头有应用记下的时间，MySQL 填 `created_at` 的那一刻，一定在发出这条 INSERT 和收到 `Updates: 1` 之间；拿 `created_at` 分别减去这两行的时间，就得到「MySQL 的时钟比应用快多少」的上下限。这一场收下的 13 条都算一遍、取交集，MySQL 的时钟比应用快 91 到 96 毫秒。两列差的将近 100 毫秒，大部分是这两个时钟的差。

![两条平行的横向时间轴，上面一条是应用的时钟，下面一条是 MySQL 的时钟，一条竖着的虚线穿过两条轴，标着截止 15:11:00.000。同一条登记在上面的轴上是 accepted_at 15:10:59.980，在虚线左边，蓝色，写着截止前，收下；在下面的轴上是 created_at 15:11:00.078，在虚线右边，红色，写着截止后才写进库。两个点之间一根灰色虚线连着，标着同一条登记。左下角一行灰字写着两个时钟差 91 到 96 毫秒。](../figures/10-clock-gap.png)

*62 号的登记：应用的时钟说它在截止前受理，MySQL 的时钟说它在截止后写进库。两个时钟差 91 到 96 毫秒。*

截止只按应用的时钟判，MySQL 的时钟不参与，所以这三条都收下了。换个角度看：同一个系统里，两台机器的时钟就差了快 0.1 秒，判截止用的是哪一台的，结果就跟着哪一台走。线上通常不止一台应用实例，每台都按自己的时钟判，「架构设计」2.3 节那张图画的就是这种情况。

两台实例的时钟差一点时会怎样，2.9 节的测试已经演示了：`at(CLOSES.minusNanos(1_000_000))` 和 `at(CLOSES)` 是两个时钟，把它们当成两台实例，同一个登记请求在同一个真实时刻到达，一台读到 11:59:59.999，收下了，写进一行；另一台读到 12:00:00.000，回 409。两台的时钟只差 1 毫秒，判的结果就不一样。

你自己的库里，看看你的登记这两列差多少：

```bash
docker exec fairdrop-mysql-1 mysql -ufairdrop -pfairdrop fairdrop -e "SELECT user_id, accepted_at, created_at FROM fd_registration ORDER BY id DESC LIMIT 5"
```

差多少和你的机器有关。Linux 上的 Docker 容器直接用宿主机的时钟，两个时钟之间基本没有差。macOS 上的 Docker Desktop、Colima 这类工具都把容器跑在虚拟机里，虚拟机的时钟会和宿主机慢慢偏开，差多少每台都不一样。

这两个现象，下一章先用压测量第一个；两个都在第 12 章改。

## 三、跑起来验证

从头走一遍。命令里的手机号是 `1391010` 开头的示例号，证件号是按 GB 11643 算出校验位的示例号码；你那里的用户 id、受理时间都会不同。

1. 登录一个新手机号，token 存进 `TOKEN`，见「短信验证码登录」。

2. 没实名时登记 1 号发售，回 403 `REAL_NAME_REQUIRED`，见第一节。

3. 绑定实名，再登记 1 号发售的 1 号款式，回 200 `REGISTERED`，带着 `acceptedAt`，见第一节。

4. 查「我的登记」，马上就是 `REGISTERED`，受理时间和登记时回的一样；库里有这一行，见 2.5 节和 2.7 节。

5. 同样的款式再登记一次，回 200 `ALREADY_REGISTERED`，受理时间还是第一次的；换成 2 号款式，回 409 `REGISTRATION_SKU_LOCKED`，见 2.6 节。

6. 用 2 号发售的款式登记 1 号发售，回 400 `SKU_NOT_IN_DROP`：

   ```bash
   curl -s -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
     -d '{"skuId":3}' localhost:8080/api/drops/1/registrations
   ```

   ```text
   {"type":"about:blank","title":"Bad Request","status":400,"detail":"款式不属于这场发售","instance":"/api/drops/1/registrations","code":"SKU_NOT_IN_DROP"}
   ```

7. 登记已经截止的 2 号发售，回 409 `REGISTRATION_CLOSED`；登记一场还没开始的发售，回 409 `REGISTRATION_NOT_OPEN`；登记草稿和不存在的发售，回 404 `DROP_NOT_FOUND`，见 2.4 节。

8. 另一个刚实名的账号同时发 10 个一样的登记，1 个 `REGISTERED`、9 个 `ALREADY_REGISTERED`，库里 1 行，见 2.6 节。

9. 不带 token 登记和查「我的登记」，都回 401：

   ```text
   {"type":"about:blank","title":"Unauthorized","status":401,"detail":"请先登录","code":"UNAUTHENTICATED"}
   ```

10. `mvn test -Dtest=SyncDbRegistrationServiceTest`，12 个用例都通过，见 2.9 节。

想拿参考项目对照：按 2.8 节用 `SYNC_DB` 启动参考项目，上面的请求结果应该一样。参考项目的 `src/test/java/com/fairdrop/registration/SyncDbAckModeIntegrationTest` 连真的 MySQL 走 HTTP，测同一个人并发登记只有一行、很多人同时登记都写进库、换款式回 409、开放前和截止后回 409。

## 四、常见错误

### 4.1 同一个人同时登记时有的请求回 500

先用 `findOne` 查「登记过没有」，查不到再 `insert`，并且没有接 `DuplicateKeyException`，就会这样。我照这个写法改了一份，同一个账号同时发 10 个一样的登记，跑了六次，回 500 的分别有 8、0、2、9、2、1 个，库里每次都只有 1 行。回 500 的响应是：

```text
{"type":"about:blank","title":"Internal Server Error","status":500,"detail":"服务器内部错误","instance":"/api/drops/1/registrations","code":"INTERNAL_ERROR"}
```

应用的日志里是：

```text
org.springframework.dao.DuplicateKeyException: 
### Error updating database.  Cause: java.sql.SQLIntegrityConstraintViolationException: Duplicate entry '1-88' for key 'fd_registration.uk_registration_drop_user'
```

`'1-88'` 是撞上的那个唯一索引的值：1 号发售、88 号用户。

几个请求同时查到「没有」，都去 INSERT，唯一索引只放一条进去，剩下的撞上它抛 `DuplicateKeyException`，没人接，变成 500。每次有几个 500，看那一次有几个请求赶在第一条提交之前查完。唯一索引保证了库里只有一行，可是用户看到了「服务器内部错误」。去掉先查的那一步，直接 INSERT，照 2.5 节接住 `DuplicateKeyException`，再照 2.6 节查一次库里那一行，用它回答用户。

### 4.2 参考项目上「我的登记」还是 PROCESSING

参考项目没有切到 `SYNC_DB`。容易写错的是这样：

```bash
mvn spring-boot:run -Dfairdrop.registration.ack-mode=SYNC_DB
```

`-D` 直接跟配置名，设的是 Maven 自己这个进程的系统属性。`spring-boot:run` 默认另起一个 Java 进程跑应用，这个属性带不过去，应用还是默认的 `BROKER_CONFIRM`。我这样启动以后登记，回的是「登记成功」，马上查「我的登记」是：

```text
{"dropId":1,"status":"PROCESSING","skuId":1,"acceptedAt":"2026-11-29T15:12:27.773","message":"已受理，正在写入名单，请稍后再查；登记截止前一直没有变成已登记的话，请按原来的款式重新提交登记","verifying":false}
```

照 2.8 节写成 `-Dspring-boot.run.arguments=--fairdrop.registration.ack-mode=SYNC_DB`，再用 `draw-readiness` 确认 `ackMode`。

### 4.3 还没到截止时间就回 409 REGISTRATION_CLOSED

这场发售多半已经抽过签了。已抽签的发售，`phaseAt` 不看时间，一律算已截止。用管理端的接口看它的 `status` 和 `phase`，我试的那一场截止时间还在第二天：

```bash
curl -s -H "Authorization: Bearer $ADMIN" localhost:8080/api/admin/drops/17 | grep -o '"status":"[A-Z]*","phase":"[A-Z]*"'
```

```text
"status":"DRAWN","phase":"CLOSED"
```

17 号是我建来试这种情况的，换成你那场发售的 id。

### 4.4 测试 acceptedTime_isCutToMilliseconds 没通过

```text
expected: 2026-12-01T11:59:59.999 (java.time.LocalDateTime)
 but was: 2026-12-01T11:59:59.999999999 (java.time.LocalDateTime)
```

取「现在」那一行漏了 `.truncatedTo(ChronoUnit.MILLIS)`。这个用例让时钟停在截止前 1 纳秒，不截的话受理时间带着 9 位小数，存进 `DATETIME(3)` 会四舍五入成正好截止那一刻，见 2.4 节。

## 五、面试会怎么问

**问：一人一签怎么保证？为什么不先查登记过没有再插？**

在 `fd_registration` 上建 `(drop_id, user_id)` 唯一索引，登记时直接 INSERT，撞上唯一索引就说明登记过。先查再插挡不住同一个人同时提交的两个请求：两边都查到「没有」，都去插。我把代码改成先查再插、不接重复键的异常试过，同一个账号同时发 10 个请求，跑六次里有五次出现 500；按唯一索引写的版本，每次都是 1 个登记成功、9 个已登记，库里 1 行。

**问：重复登记怎么回答？**

INSERT 撞上唯一索引时 Spring 抛 `DuplicateKeyException`，接住以后按发售和用户把库里那一行查出来。款式一样，回 200「已经登记过」，响应里的款式和受理时间都是第一次的；款式不一样，回 409，告诉用户第一次选的是哪个款式，登记后不能换。只在重复的时候多查这一次。

**问：截止怎么判？正好在截止那一刻到的登记收不收？**

用应用的 `Clock` 取「现在」，发售的阶段按它算，`now` 早于截止时间才收，正好等于截止时间已经不收。受理时间就是这个 `now`，判的时刻和存进库的时刻是同一个。`now` 先截到毫秒，因为 `accepted_at` 是 `DATETIME(3)`，MySQL 会把多出来的小数四舍五入，截止前 0.0004 秒受理的登记，不截就会存成正好截止。

**问：截止的边界怎么测？**

时钟不在代码里写死，注入一个 `Clock`，测试时用 `Clock.fixed` 让它停在截止前 1 毫秒、正好截止、截止前 1 纳秒这些时刻，分别检查收不收、写进去的受理时间是什么、409 时有没有写库。数据库用 Mockito 造的假 Mapper，不用起 Spring，12 个用例一次跑完。

**问：这一版登记有什么问题？**

两个现象。一是每次登记都同步写一次库：请求线程里三条 SELECT 加一条 INSERT，等 INSERT 提交了才返回，所有的登记都压在同一个 MySQL 上，能撑多少要靠压测量。二是截止按每台应用实例自己的时钟判，机器之间的时钟总有差。我本机上应用和 Docker 里的 MySQL 时钟差了 91 到 96 毫秒，截止前收下的最后三条登记，按应用的时钟是截止前受理的，按 MySQL 的时钟是截止后才写进库的；换成两台应用实例，同一时刻到的请求，一台收下、一台拒绝。

到这里，一个用户能从登录、实名一直走到登记成功。下一章「压测」量一量这一版能撑多少。
