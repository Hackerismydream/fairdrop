# 门店管理

要先学过：「环境准备」，手上有一个连得上 compose 里那套 MySQL、能启动的工程；「库表设计」，`fd_store` 表已经建好；「架构设计」，知道代码按业务分包，每个包里再分 Controller、Service、Mapper。

## 一、这一章要做出什么

用户中签、付完款以后，要选一家门店去提货，所以平台先得有一份门店名单，由管理员在后台维护。这一章写的就是维护这份名单的接口：管理员能新建门店、修改、按 id 查看、按名字分页查找，还能停用和重新启用门店；用户端能拿到所有启用的门店。写完一共 7 个接口：

| 方法 | 路径 | 做什么 | 成功时的状态码 |
|---|---|---|---|
| POST | `/api/admin/stores` | 新建门店 | 201 |
| GET | `/api/admin/stores/{storeId}` | 按 id 查一家门店 | 200 |
| PUT | `/api/admin/stores/{storeId}` | 修改门店，所有字段整体覆盖 | 200 |
| GET | `/api/admin/stores` | 分页列表，可以按名字模糊查，停用的也列出来 | 200 |
| POST | `/api/admin/stores/{storeId}/disable` | 停用 | 200 |
| POST | `/api/admin/stores/{storeId}/enable` | 重新启用 | 200 |
| GET | `/api/stores` | 用户端的门店列表，只列启用的 | 200 |

门店只能停用，不能删除，所以没有 DELETE 接口。新建一家门店的请求和响应是这样的：

```bash
curl -s -X POST -H 'Content-Type: application/json' \
  -d '{"name":"FairDrop 五角场店（示例）","x":121.5140,"y":31.2990,"address":"上海市杨浦区（示例地址）","openTime":"10:00","closeTime":"22:00"}' \
  localhost:8080/api/admin/stores
```

```json
{"id":1,"name":"FairDrop 五角场店（示例）","x":121.514,"y":31.299,"address":"上海市杨浦区（示例地址）","openTime":"10:00:00","closeTime":"22:00:00","enabled":true}
```

请求有问题时，接口按统一的格式回错误，项目里所有接口出错时都按这个格式回：

| 情况 | 状态码 |
|---|---|
| 缺字段，或者经纬度超出范围 | 400，并列出是哪几个字段 |
| 名字和已有的门店重复 | 409 |
| 按 id 找不到门店 | 404 |

现在还没有做登录，`/api/admin` 下的接口谁都能调。「短信验证码登录」一章加上拦截器以后，这些接口才只让管理员调。

## 二、门店表和代码分层

### 2.1 门店表

门店存在 `fd_store` 表里。实体类有哪些字段、请求要校验哪些规则，都是照着这张表定的，所以动手之前先把表再看一遍，注意每一列的类型和括号里的限制：

```mermaid
erDiagram
    fd_store {
        bigint id PK "自增"
        varchar name UK "最多 64 个字"
        double x "经度，-180 到 180"
        double y "纬度，-85.05112878 到 85.05112878"
        varchar address "最多 255 个字"
        time open_time "每天营业开始"
        time close_time "每天营业结束，要晚于开始"
        boolean enabled "默认 TRUE"
        datetime created_at "插入时 MySQL 填"
        datetime updated_at "更新时 MySQL 刷新"
    }
```

*`name` 有唯一索引，经纬度和营业时间有范围限制，最后两列的时间由 MySQL 自己填。*

这些限制写在 `src/main/resources/db/schema.sql` 里 `fd_store` 的最后几行：

```sql
    PRIMARY KEY (id),
    UNIQUE KEY uk_store_name (name),
    -- ...
    CONSTRAINT chk_store_x CHECK (x BETWEEN -180 AND 180),
    CONSTRAINT chk_store_y CHECK (y BETWEEN -85.05112878 AND 85.05112878),
    CONSTRAINT chk_store_hours CHECK (open_time < close_time)
```

`uk_store_name` 是 `name` 上的唯一索引，表里有了一家「FairDrop 五角场店（示例）」以后，再插一行同名的，MySQL 会拒绝。三个 `CHECK` 约束是写在表上的条件，INSERT 或 UPDATE 的值不满足时，MySQL 同样拒绝写入：

- `chk_store_x`：经度要在 -180 到 180 之间；
- `chk_store_y`：纬度的上下限是 Redis GEO 能接受的范围，以后用 Redis 按距离找附近门店时不会被拒；
- `chk_store_hours`：营业开始要早于结束，所以开到凌晨两点的店存不进来，这个项目不支持跨零点营业。

`created_at` 的默认值是 `CURRENT_TIMESTAMP(3)`，`updated_at` 还多一句 `ON UPDATE CURRENT_TIMESTAMP(3)`。插入一行时 MySQL 填上当前时间，以后每次 UPDATE 这一行，MySQL 再刷新 `updated_at`，所以 Java 代码不用管这两列。`enabled` 默认是 `TRUE`，表示启用。

### 2.2 一个请求经过哪几层

管理员在后台点「保存」，浏览器发出一个 HTTP 请求，应用收到以后，最后变成一条 INSERT 写进 MySQL。中间的代码分三层，每层是一个类，从上往下看：

```mermaid
flowchart TB
    client["curl 或者后台页面"]
    subgraph app["应用"]
        ctrl["AdminStoreController<br/>路径、参数、状态码"]
        svc["StoreService<br/>名字不能重复、找不到要报错"]
        mapper["StoreMapper<br/>SQL"]
    end
    db[("MySQL 的 fd_store 表")]
    client -->|"HTTP 请求，JSON 请求体"| ctrl
    ctrl -->|"StoreForm"| svc
    svc -->|"Store"| mapper
    mapper -->|"INSERT、SELECT、UPDATE"| db
```

*请求一层一层往下交，每一层的返回值再原路交回去，最后由 Controller 变成 HTTP 响应。*

- **Controller**（`AdminStoreController`）只管 HTTP：哪个路径、哪个请求方法对应哪个 Java 方法，请求体怎么变成 Java 对象，回什么状态码。
- **Service**（`StoreService`）放业务规则：名字不能重复，找不到门店要报错，修改门店时不碰启用状态。
- **Mapper**（`StoreMapper`）只放 SQL。

把这些都写进 Controller 的一个方法里，接口也能跑，可是门店这几个接口就能看出分开的好处。用户端的 `StoreController` 和管理端的 `AdminStoreController` 是两个 Controller，查门店的 SQL 却只在 `StoreMapper` 里写一份。参考项目在 dev 环境启动时会插几家示例门店，这段代码不经过 HTTP，直接调 `StoreMapper.insert`；INSERT 要是写在 Controller 里，它就得自己再写一遍。改代码时也知道去哪里找：想知道接口路径去看 Controller，想知道为什么重名回 409 去看 Service，想知道 SQL 怎么写的去看 Mapper。

上一层要调用下一层的类，下一层没写好，上一层就编译不过，所以代码从最底下的实体类写起。

## 三、一步步写

### 3.1 建实体类

实体类和表一一对应：表里的一行是一个 `Store` 对象，表里的一列是对象的一个字段。这一章的代码块都省掉了文件开头的 `package` 和 `import`，IDE 会提示你导入。新建 `src/main/java/com/fairdrop/store/Store.java`：

```java
@TableName("fd_store")
public class Store {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String name;
    private Double x;
    private Double y;
    private String address;
    private LocalTime openTime;
    private LocalTime closeTime;
    /** 停用的门店不出现在用户端列表。插入时不设就用表上的默认值 TRUE。 */
    private Boolean enabled;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    // ...

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    // ...
}
```

上面省掉了两处。一处是静态方法 `of(...)`，参考项目在 dev 环境造示例门店时用它，这一章用不到；另一处是其余 9 个字段的 getter 和 setter，写法和 `id` 的一样。

`@TableName` 和 `@TableId` 是 MyBatis-Plus 的注解，从 `com.baomidou.mybatisplus.annotation` 包导入。MyBatis-Plus 是这个项目访问数据库用的框架，它能照着实体类替你拼出常用的 SQL，前提是你在类上告诉它两件事。`@TableName("fd_store")` 说这个类对应 `fd_store` 表；不写的话，它按类名猜表名，猜出来是 `store`。`@TableId(type = IdType.AUTO)` 说 `id` 是主键，值由数据库自增生成，插入时不用给 `id`，插入以后 MyBatis-Plus 会把数据库生成的 id 填回这个字段。

别的字段不用注解，靠名字和列对上。MyBatis-Plus 默认把驼峰的字段名转成下划线的列名，`openTime` 对应 `open_time`，`createdAt` 对应 `created_at`。类型是这样对应的：

| 列 | 列类型 | 字段类型 |
|---|---|---|
| `id` | `BIGINT` | `Long` |
| `name`、`address` | `VARCHAR` | `String` |
| `x`、`y` | `DOUBLE` | `Double` |
| `open_time`、`close_time` | `TIME` | `LocalTime`，只有时分秒，没有日期 |
| `enabled` | `BOOLEAN` | `Boolean` |
| `created_at`、`updated_at` | `DATETIME(3)` | `LocalDateTime`，日期加时间 |

字段都用包装类型（`Long`、`Double`、`Boolean`），不用 `long`、`double`、`boolean`，因为包装类型可以是 `null`，这里的 `null` 表示「这个字段没设」。MyBatis-Plus 插入和按 id 更新时，默认跳过值为 `null` 的字段：新建时没设 `createdAt`，INSERT 里就没有这一列，MySQL 用默认值填上；修改时没设 `enabled`，UPDATE 里就没有这一列，启用状态保持原样。要是写成 `boolean enabled`，它的默认值是 `false`，没设也会被当成「改成 false」写进库里。

getter 和 setter 是给 MyBatis-Plus 读写字段用的，IDE 能自动生成：在 IntelliJ IDEA 里，光标放在类里按 Cmd+N（Windows 上是 Alt+Insert），选 Getter and Setter。不少项目用 Lombok 的 `@Data` 注解省掉它们，这个项目没有引入 Lombok，都是生成出来的。

写完在项目根目录执行：

```bash
mvn -q compile
```

`-q` 让 Maven 只打印错误，什么都没打印就是编译通过了。

### 3.2 写 Mapper

Mapper 是放 SQL 的地方。按主键插入、查询、更新这几条 SQL，每张表的写法都差不多，MyBatis-Plus 已经替你写好了，所以 `StoreMapper` 一开始只要两行。新建 `src/main/java/com/fairdrop/store/StoreMapper.java`：

```java
@Mapper
public interface StoreMapper extends BaseMapper<Store> {

    // ...
}
```

参考项目的 `StoreMapper` 里还有几个方法，是分页查询和停用门店用的，写到那两部分时再加。

`StoreMapper` 是一个接口，没有实现类。`@Mapper` 告诉 MyBatis-Plus 在应用启动时给这个接口生成一个实现对象，交给 Spring 管理。由 Spring 创建、管理的对象叫 **bean**，别的类要用它，由 Spring 传过去，不用自己 new。

`extends BaseMapper<Store>` 让 `StoreMapper` 继承一组现成的方法，尖括号里的 `Store` 说明操作的是哪个实体。MyBatis-Plus 启动时读 `Store` 上的注解和字段，知道了表名、主键和每一列，就为这些方法拼好 SQL。这一章用到的几个方法，拼出来的 SQL 相当于：

| 方法 | 相当于的 SQL |
|---|---|
| `insert(store)` | `INSERT INTO fd_store (name, x, y, address, open_time, close_time, enabled) VALUES (?, ?, ?, ?, ?, ?, ?)` |
| `selectById(1)` | `SELECT id, name, x, y, address, open_time, close_time, enabled, created_at, updated_at FROM fd_store WHERE id = ?` |
| `updateById(store)` | `UPDATE fd_store SET name = ?, x = ?, ... WHERE id = ?` |
| `selectList(条件)` | `SELECT ... FROM fd_store WHERE ...` |
| `selectCount(条件)` | `SELECT COUNT(*) FROM fd_store WHERE ...` |

`insert` 那一行只有新建门店时设了值的 7 个字段，`id`、`created_at`、`updated_at` 是 `null`，不在里面。`updateById` 也一样，只 SET 不为 `null` 的字段。

SQL 里的 `?` 是占位符。MyBatis-Plus 执行 SQL 时，把 `Store` 各个字段的值按顺序交给 JDBC 驱动，由驱动按类型填进每个 `?`、处理好引号和转义，这叫**参数绑定**。值是驱动按类型填进去的，所以门店名里就算有单引号，也只是名字里的一个字符，改变不了 SQL 的意思。

反过来，查出来的每一行，MyBatis-Plus 也按同样的对应关系放回一个 `Store` 对象，`open_time` 那一列放进 `openTime`。合起来，它替你做了这几件事：

- 照着实体类拼出常用的 SQL；
- 把对象的字段值绑定到 `?` 上；
- 把查出来的行变成 `Store` 对象；
- `insert` 以后把自增的 id 填回对象。

它不做的事也要心里有数：它不检查表里是不是真有这些列，字段名和列名对不上，要等 SQL 执行时 MySQL 才报错；业务规则也不归它管。

Mapper 写得对不对，现在还看不出来，要等 Service 用上它、应用启动时才知道。现在先用 `mvn -q compile` 确认能编译。

### 3.3 请求对象和返回对象

新建门店时，调用方要传的是名字、经度、纬度、地址、营业开始和结束时间，一共 6 个字段。`Store` 有 10 个字段，多出来的 `id`、`enabled`、`createdAt`、`updatedAt` 都不该由调用方决定：id 由数据库生成，新门店一定是启用的，两个时间由 MySQL 填。要是直接用 `Store` 接收请求体，调用方在 JSON 里多写一个 `"id":3` 或者 `"enabled":false`，这个值就进了代码，一不小心就会写进库里。所以请求体单独用一个类 `StoreForm`，只放允许调用方传的 6 个字段。

返回值也单独用一个类 `StoreView`。直接把 `Store` 返回出去的话，表里每加一列，接口就跟着多返回一个字段，哪怕这一列只给内部用；列改了名，前端拿到的字段名也跟着变。`StoreView` 里只放接口答应返回的字段，表结构再怎么改，接口长什么样由它决定。三个类之间是这样转换的，看每个框里的字段有什么不同：

```mermaid
flowchart LR
    json1["请求体 JSON"] -->|"Jackson"| form["StoreForm<br/>name、x、y、address、<br/>openTime、closeTime"]
    form -->|"copyForm"| entity["Store<br/>多了 id、enabled、<br/>createdAt、updatedAt"]
    entity -->|"StoreView.of"| view["StoreView<br/>去掉 createdAt、updatedAt"]
    view -->|"Jackson"| json2["响应体 JSON"]
```

*请求体只能带 6 个字段；进了服务端，`Store` 多出 4 个由服务端决定的字段；返回时去掉两个时间，剩 8 个。*

`StoreView` 在 `src/main/java/com/fairdrop/store/StoreView.java`：

```java
/** 门店的返回值，用户端和管理端共用。 */
public record StoreView(Long id, String name, Double x, Double y, String address,
                        LocalTime openTime, LocalTime closeTime, Boolean enabled) {

    static StoreView of(Store s) {
        return new StoreView(s.getId(), s.getName(), s.getX(), s.getY(), s.getAddress(),
                s.getOpenTime(), s.getCloseTime(), s.getEnabled());
    }
}
```

`record` 是 Java 16 加入的写法，项目按 Java 17 写，可以直接用。括号里列出字段，编译器自动生成构造方法、取值方法（`id()`、`name()`，名字前面没有 get）、`equals`、`hashCode` 和 `toString`，对象创建以后字段不能再改。只装数据、不需要修改的类用 record 写，比手写 getter 省事。

Spring Boot 默认用 **Jackson** 在 JSON 和 Java 对象之间转换。Jackson 认得 record，Controller 返回一个 `StoreView`，响应里就是一个 JSON 对象，键名就是字段名，`LocalTime` 写成 `"10:00:00"` 这样的字符串。

`of` 是把 `Store` 转成 `StoreView` 的静态方法。它前面没有写 `public`，只有 `com.fairdrop.store` 包里的类能调用，转换只在这个包里发生。

`StoreForm` 在 `src/main/java/com/fairdrop/store/StoreForm.java`，新建和修改共用它。修改是整体覆盖，调用方要把 6 个字段都传上来，所以每个字段都是必填的：

```java
public record StoreForm(
        @NotBlank(message = "门店名称不能为空")
        @Size(max = 64, message = "门店名称最多 64 个字")
        String name,

        // 范围和 Redis GEO 一致，后续章节把门店写进 GEO 时不会被拒
        @NotNull(message = "经度不能为空")
        @DecimalMin(value = "-180", message = "经度要在 -180 到 180 之间")
        @DecimalMax(value = "180", message = "经度要在 -180 到 180 之间")
        Double x,

        @NotNull(message = "纬度不能为空")
        @DecimalMin(value = "-85.05112878", message = "纬度要在 -85.05112878 到 85.05112878 之间")
        @DecimalMax(value = "85.05112878", message = "纬度要在 -85.05112878 到 85.05112878 之间")
        Double y,

        @NotBlank(message = "地址不能为空")
        @Size(max = 255, message = "地址最多 255 个字")
        String address,

        @NotNull(message = "营业开始时间不能为空")
        LocalTime openTime,

        @NotNull(message = "营业结束时间不能为空")
        LocalTime closeTime) {

    // ...
}
```

字段上面的注解是校验规则，属于 **Bean Validation**。它是一套 Java 标准的校验注解，包名是 `jakarta.validation`，工程里的 `spring-boot-starter-validation` 依赖把它和它的实现 Hibernate Validator 一起带了进来。每条规则挂在一个字段上，`message` 是不满足时返回给调用方的提示。这几个注解的意思，以及它们对应表上的哪条限制：

| 注解 | 规则 | 对应表上的 |
|---|---|---|
| `@NotBlank` | 不能是 null、空字符串或者只有空格 | `name`、`address` 的 `NOT NULL` |
| `@Size(max = 64)` | 字符串最长 64 个字符 | `name VARCHAR(64)` |
| `@Size(max = 255)` | 字符串最长 255 个字符 | `address VARCHAR(255)` |
| `@NotNull` | 不能是 null | `x`、`y`、`open_time`、`close_time` 的 `NOT NULL` |
| `@DecimalMin`、`@DecimalMax` | 数值在范围内，两头都算 | `chk_store_x`、`chk_store_y` |

`@DecimalMin`、`@DecimalMax` 的边界用字符串写，是因为 `@Min`、`@Max` 只接受整数，写不了 `-85.05112878`。两头都算在范围里，和 SQL 的 `BETWEEN` 一样。

表上已经有这些限制了，请求上还要再写一遍，是因为表上的约束挡坏数据的方式是 MySQL 报错，这个错误传回 Java 是一个数据库异常，用户拿到的是 500「服务器内部错误」，不知道哪里填错了。在请求对象上先查一遍，就能在碰数据库之前回 400，告诉用户「纬度要在 -85.05112878 到 85.05112878 之间」。所以两边的范围要一样：请求上写宽了，漏过去的值到了数据库还是 500；写窄了，表上允许的值接口却不收。

营业开始要早于结束，这条规则涉及两个字段，挂在哪一个字段上都不对。`src/main/java/com/fairdrop/store/StoreForm.java` 里用一个方法来表达它，就是上面省掉的那部分：

```java
    /**
     * 两个字段之间的关系也是参数校验，写成 @AssertTrue，和单个字段的校验走同一个 400 响应，
     * errors 里的 field 是 openTimeBeforeCloseTime。有一个为空时交给上面的 @NotNull 报错，这里不重复报。
     */
    @AssertTrue(message = "营业开始时间要早于结束时间（这一批不支持跨零点营业）")
    public boolean isOpenTimeBeforeCloseTime() {
        return openTime == null || closeTime == null || openTime.isBefore(closeTime);
    }
```

Bean Validation 把 `isXxx()` 这种返回 boolean 的方法当成一个属性，名字是去掉 `is`、首字母改小写，这里就是 `openTimeBeforeCloseTime`。`@AssertTrue` 要求它的值是 true，失败时错误里的字段名也是它，对应表上的 `chk_store_hours`。两个时间有一个是 `null` 时，这个方法返回 true，不重复报错，交给 `@NotNull` 去报「不能为空」。`isBefore` 是严格的早于，开始和结束一样也不合格。

这些注解只是写在类上的规则，自己不会去检查。谁来检查、什么时候检查，要在 Controller 的参数上用 `@Valid` 指定。写完再用 `mvn -q compile` 编译一次。

### 3.4 写 Service

#### 业务异常

Service 遇到「门店不存在」「名字被占了」这类情况，要停止往下执行，并让调用方知道是哪种错误，Java 里做这件事用异常。这个项目里业务上的错误都抛同一种异常 `BizException`，它放在 `common` 包里，各个业务包共用。新建 `src/main/java/com/fairdrop/common/BizException.java`：

```java
public class BizException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final Long retryAfterSeconds;

    public BizException(HttpStatus status, String code, String message) {
        this(status, code, message, null);
    }

    private BizException(HttpStatus status, String code, String message, Long retryAfterSeconds) {
        super(message);
        this.status = status;
        this.code = code;
        this.retryAfterSeconds = retryAfterSeconds;
    }

    // ...
}
```

`extends RuntimeException` 让它成为**非受检异常**：方法里抛它，方法签名上不用写 `throws`，调用的地方也不用 try/catch。Service 抛出的 `BizException` 会一直往外抛，穿过 Controller，最后由一个统一的地方把它转成 HTTP 响应。

每个 `BizException` 带三样东西：

- `status`：HTTP 状态码，`HttpStatus.NOT_FOUND` 就是 404；
- `code`：给前端程序判断用的错误码，比如 `STORE_NOT_FOUND`。提示语以后可能改写，错误码不改，所以前端按错误码判断；
- `message`：给人看的中文提示，传给父类 `RuntimeException` 保存，用 `getMessage()` 取出来。

第四个字段 `retryAfterSeconds` 只在 429（请求太频繁）时有值，告诉客户端过几秒再试，「短信验证码登录」一章限制发验证码的频率时用到。门店用不到它，它一直是 `null`。

在同一个文件 `src/main/java/com/fairdrop/common/BizException.java` 里，再加上门店要用的两个工厂方法，以及三个取值方法：

```java
    public static BizException notFound(String code, String message) {
        return new BizException(HttpStatus.NOT_FOUND, code, message);
    }

    public static BizException conflict(String code, String message) {
        return new BizException(HttpStatus.CONFLICT, code, message);
    }

    // ...

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }

    /** 429 时告诉客户端多少秒后再试，其他情况为 null。 */
    public Long retryAfterSeconds() {
        return retryAfterSeconds;
    }
}
```

`BizException.notFound("STORE_NOT_FOUND", "门店不存在")` 比 `new BizException(HttpStatus.NOT_FOUND, "STORE_NOT_FOUND", "门店不存在")` 短，读的人一眼就知道是哪种错误。参考项目里还有 400、401、403、429、503 几个工厂方法，上面用 `// ...` 省掉了，用到它们的章再加。

#### 新建门店

新建 `src/main/java/com/fairdrop/store/StoreService.java`，先写新建门店：

```java
@Service
public class StoreService {

    private final StoreMapper storeMapper;

    public StoreService(StoreMapper storeMapper) {
        this.storeMapper = storeMapper;
    }

    // ...

    public StoreView create(StoreForm form) {
        Store store = new Store();
        copyForm(form, store);
        store.setEnabled(true);
        try {
            storeMapper.insert(store);
        } catch (DuplicateKeyException e) {
            throw nameTaken(form.name());
        }
        return StoreView.of(store);
    }
```

`@Service` 告诉 Spring 启动时创建一个 `StoreService` 对象，也就是一个 bean，整个应用共用这一个。

构造方法要一个 `StoreMapper`，可是没有哪里手写了 `new StoreService(...)`。Spring 创建 `StoreService` 时看到构造方法要 `StoreMapper`，就把启动时生成的那个 Mapper 对象传进来，这叫**依赖注入**。字段加了 `final`，构造完以后不会再变。

`create` 做了四步：

1. `copyForm` 把表单里的 6 个字段抄到一个新的 `Store` 上；
2. `setEnabled(true)` 把新门店设成启用。表上的默认值也是 TRUE，这里再设一次，是为了让返回值里的 `enabled` 是 true，不设的话 `store` 里这个字段是 null；
3. `storeMapper.insert(store)` 执行 INSERT，执行完 `store` 的 `id` 就有值了；
4. `StoreView.of(store)` 转成返回值，返回值要的字段 `store` 里都有，不用再查一次库。

`try` 和 `catch (DuplicateKeyException e)` 处理名字重复：INSERT 撞上唯一索引 `uk_store_name` 时，把数据库的错误换成一个 409 的 `BizException`。

用到的几个私有方法放在 `src/main/java/com/fairdrop/store/StoreService.java` 的最后：

```java
    private static void copyForm(StoreForm form, Store store) {
        store.setName(form.name().trim());
        store.setX(form.x());
        store.setY(form.y());
        store.setAddress(form.address().trim());
        store.setOpenTime(form.openTime());
        store.setCloseTime(form.closeTime());
    }

    /**
     * 名字重复靠唯一索引 uk_store_name 拦，不先查一遍「有没有同名的」：
     * 两个请求同时查，都查不到，接着都插入，先查后插挡不住。
     */
    private static BizException nameTaken(String name) {
        return BizException.conflict("STORE_NAME_TAKEN", "已经有叫「" + name.trim() + "」的门店了（含已停用的）");
    }

    private static BizException notFound() {
        return BizException.notFound("STORE_NOT_FOUND", "门店不存在");
    }
}
```

`copyForm` 抄字段时给名字和地址去掉了首尾空格。不去的话，「FairDrop 五角场店（示例）」和末尾多一个空格的同一个名字，在唯一索引看来是两个名字，管理员手滑多打一个空格，就能建出两家看起来同名的店。

`nameTaken` 和 `notFound` 造出这个类要抛的两种异常。`nameTaken` 的提示里写了「含已停用的」，因为停用的门店仍然占着名字，它在用户端看不到，管理员要是不知道这一点，会以为系统出了错。

#### 按 id 查

在 `create` 后面加上 `get`，同样在 `src/main/java/com/fairdrop/store/StoreService.java` 里：

```java
    public StoreView get(long storeId) {
        Store store = storeMapper.selectById(storeId);
        if (store == null) {
            throw notFound();
        }
        return StoreView.of(store);
    }
```

`selectById` 按主键查一行，查不到时返回 `null`，这时抛 `notFound()`，这个异常最后会变成 404 响应。

#### 为什么不先查有没有同名的

防止重名，最先想到的写法是先 SELECT 一下有没有叫这个名字的，没有再 INSERT。一个人点「保存」时它没有问题，问题出在两个请求几乎同时到达的时候，看两个请求的 SELECT 和 INSERT 是怎么交错的：

```mermaid
sequenceDiagram
    participant A as 请求 A
    participant B as 请求 B
    participant D as MySQL
    Note over A,D: 没有唯一索引，只靠先查后插
    A->>D: SELECT 有没有叫「五角场店」的
    B->>D: SELECT 有没有叫「五角场店」的
    D-->>A: 没有
    D-->>B: 没有
    A->>D: INSERT 五角场店
    B->>D: INSERT 五角场店
    Note over D: 表里有了两家五角场店
    Note over A,D: 有唯一索引 uk_store_name，直接 INSERT
    A->>D: INSERT 五角场店
    B->>D: INSERT 五角场店
    D-->>A: 成功
    D-->>B: 1062 号错误 Duplicate entry
    Note over B: StoreService 转成 409
```

*上半段两个请求都在对方 INSERT 之前做完了 SELECT，都以为名字没被占；下半段有唯一索引，第二条 INSERT 由 MySQL 直接拒绝。*

先查后插的判断和插入是两条 SQL，两条之间别的请求可以插进来。唯一索引的检查发生在 INSERT 这一条语句内部，不管两个请求挨得多近，后执行的那条 INSERT 都会失败。MySQL 报的是 1062 号错误 `Duplicate entry '...' for key 'fd_store.uk_store_name'`。Spring 会把各种数据库的错误翻译成自己的一组异常类，1062 翻译成 `DuplicateKeyException`，`create` 抓住它转成 409。表上已经有唯一索引，再先查一遍只是多了一次查询，`catch` 照样要写。

#### 为什么不加事务

参考项目的 `StoreService` 没有 `@Transactional`，类注释里写了原因。几条 SQL 要么一起生效、要么一起不算，这叫**事务**。门店的每个写操作都只有一条 SQL，一条 SQL 本身就是要么整条生效、要么整条不生效，用不着事务。修改和停用之后还会再查一次库，那次查询只是把最新的一行读出来返回，它失败了，前面的修改也不需要撤回。一次操作要写好几张表时才需要事务，「发售和款式的管理」一章建发售和款式时会用到。

#### 启动应用确认

接口还没有，但已经能确认 Spring 能不能把 `StoreService` 和 `StoreMapper` 创建出来。compose 起着的时候，在项目根目录执行：

```bash
mvn spring-boot:run
```

控制台最后出现这样一行就是启动成功了，秒数每次不同，启动类叫别的名字的话，这里是你的类名：

```text
Started FairdropApplication in ... seconds (process running for ...)
```

看到 `APPLICATION FAILED TO START`、说找不到 `StoreMapper` 的，见 5.1。确认完按 Ctrl+C 停掉应用。

### 3.5 写 Controller

Controller 是最上面一层，把 HTTP 请求接进来。新建 `src/main/java/com/fairdrop/store/AdminStoreController.java`，先写新建和按 id 查：

```java
@RestController
@RequestMapping("/api/admin/stores")
public class AdminStoreController {

    private final StoreService storeService;

    public AdminStoreController(StoreService storeService) {
        this.storeService = storeService;
    }

    // ...

    @GetMapping("/{storeId}")
    public StoreView get(@PathVariable long storeId) {
        return storeService.get(storeId);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public StoreView create(@Valid @RequestBody StoreForm form) {
        return storeService.create(form);
    }

    // ...
}
```

参考项目的这个类上面还有一段注释，说 `/api/admin` 下的接口由拦截器统一要求管理员权限，那是「短信验证码登录」一章的事，这里先不写。

`@RestController` 告诉 Spring：这个类处理 HTTP 请求，方法的返回值转成 JSON 写进响应体。`@RequestMapping("/api/admin/stores")` 是类里所有接口共同的路径前缀。构造方法和 `StoreService` 的一样，靠依赖注入拿到 `StoreService`。

`@GetMapping("/{storeId}")` 处理 `GET /api/admin/stores/{storeId}`。花括号里的 `storeId` 是路径里的一个变量，请求 `GET /api/admin/stores/1` 时它是 `1`。参数上的 `@PathVariable` 把它取出来、转成 `long`，靠参数名 `storeId` 和花括号里的名字对上。路径里写的不是数字，比如 `/api/admin/stores/abc`，转不成 `long`，Spring 直接回 400。

靠参数名对上，要求编译时把参数名留在 class 文件里，也就是 javac 的 `-parameters` 选项。Spring Boot 的父 pom 已经让 Maven 带上了它；在 IDE 里用 IDE 自己的编译器、又没开这个选项时，一调接口就报错，错误信息的最后一句是 `Ensure that the compiler uses the '-parameters' flag.`。

`@PostMapping` 没写路径，处理的就是 `POST /api/admin/stores`。`@ResponseStatus(HttpStatus.CREATED)` 让成功时的状态码是 201，意思是「新建成功，响应里是新建出来的东西」，不写的话是 200。

`create` 的参数上有两个注解。`@RequestBody` 说这个参数来自请求体：请求体是 JSON，由 Jackson 按字段名转成一个 `StoreForm`，JSON 里的 `"openTime":"10:00"` 转成 `LocalTime` 的 10 点整。`@Valid` 说转完之后、调用 `create` 之前，先按 `StoreForm` 上的注解检查一遍；有字段不合格，`create` 不会被调用，Spring 抛出 `MethodArgumentNotValidException`，回 400。

启动应用（`mvn spring-boot:run`），另开一个终端新建一家门店：

```bash
curl -s -i -X POST -H 'Content-Type: application/json' \
  -d '{"name":"FairDrop 五角场店（示例）","x":121.5140,"y":31.2990,"address":"上海市杨浦区（示例地址）","openTime":"10:00","closeTime":"22:00"}' \
  localhost:8080/api/admin/stores
```

`-i` 让 curl 把状态行和响应头也打出来。应该看到下面这样的输出，中间省掉了几行响应头：

```text
HTTP/1.1 201
Content-Type: application/json
...

{"id":1,"name":"FairDrop 五角场店（示例）","x":121.514,"y":31.299,"address":"上海市杨浦区（示例地址）","openTime":"10:00:00","closeTime":"22:00:00","enabled":true}
```

`id` 是数据库自增出来的，表里原来有数据的话，你拿到的 id 比 1 大，后面命令里的 1 换成你拿到的 id。`121.5140` 变成了 `121.514`，因为 `Double` 不保留末尾的 0；`"10:00"` 变成了 `"10:00:00"`，因为 Jackson 写 `LocalTime` 时带上秒。再按 id 查一次：

```bash
curl -s localhost:8080/api/admin/stores/1
```

返回的 JSON 和上面那行一样。刚才那条 POST 在应用里走过的路是这样的，注意 id 是在哪一步出现的：

```mermaid
sequenceDiagram
    participant U as curl
    participant M as Spring MVC
    participant C as AdminStoreController
    participant S as StoreService
    participant P as StoreMapper
    participant D as MySQL
    U->>M: POST /api/admin/stores，JSON 请求体
    M->>M: Jackson 转成 StoreForm，再按注解校验
    M->>C: create(form)
    C->>S: create(form)
    S->>S: copyForm，去掉名字和地址的首尾空格
    S->>P: insert(store)
    P->>D: INSERT INTO fd_store ...
    D-->>P: 插入 1 行，生成的 id 是 1
    P-->>S: 把 id 填回 store
    S-->>C: StoreView
    C-->>M: StoreView
    M-->>U: 201，Jackson 把 StoreView 转成 JSON
```

*Controller 和 Service 都没有碰 SQL，id 是 MySQL 生成、MyBatis-Plus 填回 `store` 的。*

想看 MyBatis-Plus 实际发给 MySQL 的 SQL，可以把 `com.fairdrop.store` 包的日志级别调到 debug 再启动：

```bash
mvn spring-boot:run -Dspring-boot.run.arguments=--logging.level.com.fairdrop.store=debug
```

再查一次 1 号门店，控制台里会多出 `==>  Preparing:` 开头的一行，后面就是那条 SELECT；下一行 `==> Parameters:` 是填进 `?` 的值。

最后查一个不存在的 id：

```bash
curl -s localhost:8080/api/admin/stores/99
```

```text
{"timestamp":"...","status":500,"error":"Internal Server Error","path":"/api/admin/stores/99"}
```

控制台里能看到 `com.fairdrop.common.BizException: 门店不存在` 和一长串调用栈。`StoreService` 确实抛了 `BizException`，可是还没有代码把它变成 404，它一直往外抛，抛出了 Spring MVC，Spring Boot 只好按「服务器出错」回 500。现在再建一次同名的门店，回的也是 500。

### 3.6 出错时返回什么

门店不存在和服务端真的出了 bug 都回 500，前端分不清，管理员也只能看到「出错了」。想要的是：找不到回 404，名字重复回 409，参数不合法回 400，只有服务端自己的问题才回 500；响应体里还要写明是哪种错误，让前端程序能判断，也让人能看懂。

错误响应的格式用 **Problem Details**。这是 RFC 9457 定的一种 JSON 错误格式，`Content-Type` 是 `application/problem+json`，固定的字段有 `type`、`title`、`status`、`detail`、`instance`，Spring 6 里有现成的类 `ProblemDetail`。这个项目在它上面多加一个 `code` 字段，参数校验失败时再加一个 `errors` 列出每个字段。

黑马点评（hm-dianping）的做法是所有响应都包一层 `Result`，两种做法比一下：

| 情况 | 黑马点评 | 这个项目 |
|---|---|---|
| 成功时 | HTTP 200，`Result` 的 `success` 是 true，数据在 `data` 里 | 直接返回数据，状态码 200 或 201 |
| 失败时 | 还是 HTTP 200，`success` 是 false，提示在 `errorMsg` 里 | 状态码 400、404、409、500，响应体是 Problem Details |

这个项目不包一层，因为 HTTP 状态码本身就有含义，网关、监控按它统计错误率，一律 200 的话，这些统计都得另外去解析响应体；「登记洪峰与截止对账」一章的登记接口还要靠 200 和 202 区分「登记成功」和「还在处理」。

先把跨模块共用的几个错误码放在一起，`src/main/java/com/fairdrop/common/ErrorCodes.java`：

```java
/** 跨模块共用的错误码。各模块自己的错误码就近写在抛出的地方。 */
public final class ErrorCodes {

    public static final String UNAUTHENTICATED = "UNAUTHENTICATED";
    public static final String FORBIDDEN = "FORBIDDEN";
    public static final String INVALID_REQUEST = "INVALID_REQUEST";
    public static final String INTERNAL_ERROR = "INTERNAL_ERROR";

    private ErrorCodes() {
    }
}
```

这一章用到后两个，前两个是「短信验证码登录」一章没登录、没权限时用的。`STORE_NOT_FOUND` 这类只属于门店的错误码不放这里，就写在 `StoreService` 里抛出的地方。构造方法是 `private` 的，这个类只放常量，不让人 new。

然后写把异常转成响应的类，`src/main/java/com/fairdrop/common/GlobalExceptionHandler.java`，先处理 `BizException`：

```java
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BizException.class)
    public ResponseEntity<ProblemDetail> handleBiz(BizException e) {
        ProblemDetail body = problem(e.status(), e.code(), e.getMessage());
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(e.status());
        if (e.retryAfterSeconds() != null) {
            builder.header(HttpHeaders.RETRY_AFTER, String.valueOf(e.retryAfterSeconds()));
        }
        return builder.body(body);
    }

    // ...

    public static ProblemDetail problem(HttpStatus status, String code, String detail) {
        ProblemDetail body = ProblemDetail.forStatusAndDetail(status, detail);
        body.setProperty("code", code);
        return body;
    }
}
```

`@RestControllerAdvice` 让这个类对所有 Controller 生效：任何一个接口在处理请求时抛出异常，Spring 都会到这里找有没有处理它的方法。`@ExceptionHandler(BizException.class)` 说 `handleBiz` 处理 `BizException`，Service 里抛出的 `BizException` 穿过 Controller 以后，就交给它。

`ResponseEntity` 是 Spring 里表示一整个 HTTP 响应的类，状态码、响应头、响应体都能设。`handleBiz` 用异常里的状态码做响应的状态码，用 `problem(...)` 拼出响应体；只有 429 时才会带上 `Retry-After` 响应头，门店不会走到那个分支。

`problem` 先用 `ProblemDetail.forStatusAndDetail` 造出一个带 `status` 和 `detail` 的 Problem Details，再用 `setProperty` 加上 `code` 字段。它是 `public static` 的，「短信验证码登录」一章的拦截器也用它拼 401 和 403。

这个类继承了 Spring 的 `ResponseEntityExceptionHandler`。Spring MVC 自己也会抛异常，比如请求体不是合法的 JSON、请求方法不对，父类已经把这些异常处理成了 Problem Details，继承它，这类错误也是同一种格式，只是没有 `code`。

重启应用，再查那个不存在的 id，这次加上 `-i`：

```bash
curl -s -i localhost:8080/api/admin/stores/99
```

```text
HTTP/1.1 404
Content-Type: application/problem+json
...

{"type":"about:blank","title":"Not Found","status":404,"detail":"门店不存在","instance":"/api/admin/stores/99","code":"STORE_NOT_FOUND"}
```

`type` 是 `about:blank`，表示这种错误没有单独的说明页；`title` 是状态码对应的英文短语；`detail` 是 `BizException` 里的中文提示；`instance` 是出错的请求路径，由 Spring 填上；`code` 是这个项目加的。再把五角场店新建一次，回的是 409：

```text
{"type":"about:blank","title":"Conflict","status":409,"detail":"已经有叫「FairDrop 五角场店（示例）」的门店了（含已停用的）","instance":"/api/admin/stores","code":"STORE_NAME_TAKEN"}
```

#### 参数校验失败

现在发一个名字只有空格、纬度是 86 的请求：

```bash
curl -s -X POST -H 'Content-Type: application/json' \
  -d '{"name":"  ","x":121.5140,"y":86,"address":"上海市杨浦区（示例地址）","openTime":"10:00","closeTime":"22:00"}' \
  localhost:8080/api/admin/stores
```

```text
{"type":"about:blank","title":"Bad Request","status":400,"detail":"Invalid request content.","instance":"/api/admin/stores"}
```

`@Valid` 挡住了它，`create` 没有执行。可是这个 400 是父类给的，只说请求内容不合法，不说是哪个字段，也没有 `code`。在 `src/main/java/com/fairdrop/common/GlobalExceptionHandler.java` 里覆盖父类处理校验失败的方法：

```java
    /**
     * 参数校验失败。只返回字段名和提示，不回显用户填的值：证件号这类字段不能出现在响应和日志里。
     */
    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(
            MethodArgumentNotValidException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        List<Map<String, String>> errors = ex.getBindingResult().getFieldErrors().stream()
                .map(fe -> fieldError(fe.getField(), fe.getDefaultMessage()))
                .toList();
        return invalidRequest(errors);
    }

    // ...

    private static Map<String, String> fieldError(String field, String message) {
        return Map.of("field", String.valueOf(field), "message", message == null ? "不合法" : message);
    }

    private static ResponseEntity<Object> invalidRequest(List<Map<String, String>> errors) {
        ProblemDetail body = problem(HttpStatus.BAD_REQUEST, ErrorCodes.INVALID_REQUEST, "请求参数不合法");
        body.setProperty("errors", errors);
        return ResponseEntity.badRequest().body(body);
    }
```

`@Valid` 检查不过时，Spring 抛的是 `MethodArgumentNotValidException`，父类里处理它的方法叫 `handleMethodArgumentNotValid`，这里用 `@Override` 换成自己的写法。`ex.getBindingResult().getFieldErrors()` 是所有不合格的字段，每一项有字段名 `getField()` 和注解上写的提示 `getDefaultMessage()`。

`.stream().map(...).toList()` 是 Java 8 起的写法：对列表里的每个元素做同一种转换，再收集成一个新列表。`fe -> fieldError(...)` 是一个 lambda，意思是「拿到一个 `fe`，返回 `fieldError(...)` 的结果」。合起来，就是把每个不合格的字段变成一个 `{"field": ..., "message": ...}`。

响应里只有字段名和提示，没有用户填的值。门店的字段无所谓，可是「实名和资格」一章会校验身份证号，证件号不能出现在响应和日志里，所以统一不回显。

重启以后再发同一个请求：

```text
{"type":"about:blank","title":"Bad Request","status":400,"detail":"请求参数不合法","instance":"/api/admin/stores","code":"INVALID_REQUEST","errors":[{"field":"name","message":"门店名称不能为空"},{"field":"y","message":"纬度要在 -85.05112878 到 85.05112878 之间"}]}
```

`errors` 里几项的先后每次可能不一样，前端不要按顺序取。这个请求从进来到返回经过的地方如下，留意 `AdminStoreController` 那一列：

```mermaid
sequenceDiagram
    participant U as curl
    participant M as Spring MVC
    participant C as AdminStoreController
    participant H as GlobalExceptionHandler
    U->>M: POST /api/admin/stores，name 是空格，y 是 86
    M->>M: Jackson 转成 StoreForm
    M->>M: @Valid，按 StoreForm 上的注解检查
    Note over M: name 和 y 不合格，抛 MethodArgumentNotValidException
    M->>H: handleMethodArgumentNotValid
    H-->>U: 400，code 是 INVALID_REQUEST，errors 里是 name 和 y
    Note over C: create 没有被调用，StoreService 和 MySQL 都没碰到
```

*校验在调用 Controller 方法之前就做完了，不合格的请求不会走到 Service 和数据库。*

#### 没想到的异常

除了这几种，还可能有意料之外的异常：代码里的空指针、SQL 写错、数据库连不上。`src/main/java/com/fairdrop/common/GlobalExceptionHandler.java` 里最后兜一个底：

```java
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ProblemDetail> handleUnexpected(Exception e) {
        log.error("未处理的异常", e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(problem(HttpStatus.INTERNAL_SERVER_ERROR, ErrorCodes.INTERNAL_ERROR, "服务器内部错误"));
    }
```

`Exception.class` 能接住所有没被更具体的方法接住的异常。它把完整的调用栈打进日志，给调用方只回一句「服务器内部错误」：SQL 和调用栈里有表名、代码路径，不该让外面的人看到，排查问题看日志。

一个异常最后变成什么样的响应，看它是哪一种：

```mermaid
flowchart TD
    start["处理请求时抛出异常"] --> which{"哪一种异常"}
    which -->|"BizException"| biz["handleBiz<br/>状态码和 code 来自异常本身<br/>比如 404 STORE_NOT_FOUND"]
    which -->|"校验失败"| inv["MethodArgumentNotValidException<br/>HandlerMethodValidationException<br/>400 INVALID_REQUEST，带 errors"]
    which -->|"Spring MVC 自己的异常"| parent["比如 JSON 解析失败、415<br/>父类 ResponseEntityExceptionHandler 处理<br/>Problem Details，没有 code"]
    which -->|"别的异常"| unexpected["比如空指针、SQL 出错<br/>handleUnexpected 打日志<br/>500 INTERNAL_ERROR"]
```

*Problem Details 的格式只有一种，`code` 告诉前端具体是哪种错误；没有 `code` 的，前端按 `status` 判断。*

图里的 `HandlerMethodValidationException` 是查询参数（URL 问号后面的那些参数）校验失败时抛的，分页接口的 `page`、`size` 不合格时就是它。几个状态码这样分：

| 状态码 | 什么意思 | 门店里的例子 |
|---|---|---|
| 400 | 请求本身不合法，换一个合法的请求就能成功 | 缺字段、纬度是 86、`page=0` |
| 404 | 要找的东西不存在 | 按 id 查不到门店 |
| 409 | 请求没问题，但和数据现在的状态冲突 | 名字被别的门店占了 |
| 500 | 服务端自己的问题，调用方改请求也没用 | 空指针、SQL 出错 |

### 3.7 修改门店

修改门店是整体覆盖：请求体还是 `StoreForm`，6 个字段都要传，传上来的值整个替换掉原来的。HTTP 里 PUT 的意思就是用请求体替换这个资源。只改一部分字段的接口一般用 PATCH，门店的字段少，这里没有做。在 `src/main/java/com/fairdrop/store/StoreService.java` 里加上 `update`：

```java
    /** 整体覆盖除启用状态以外的字段。启用、停用走单独的接口。 */
    public StoreView update(long storeId, StoreForm form) {
        Store store = new Store();
        store.setId(storeId);
        copyForm(form, store);
        int updated;
        try {
            // enabled 是 null，updateById 不会把它写进 SET，启用状态保持不变
            updated = storeMapper.updateById(store);
        } catch (DuplicateKeyException e) {
            throw nameTaken(form.name());
        }
        if (updated == 0) {
            throw notFound();
        }
        return get(storeId);
    }
```

常见的写法是先把门店查出来，改好字段再保存。`update` 省掉了查的那一步，新建一个只设了 id 和 6 个字段的 `Store`，直接交给 `updateById`。`updateById` 按 `id` 找到那一行，只 SET 不为 `null` 的字段，生成的 SQL 相当于 `UPDATE fd_store SET name = ?, x = ?, y = ?, address = ?, open_time = ?, close_time = ? WHERE id = ?`。`enabled` 是 `null`，不在 SET 里，停用的门店改完还是停用的。

`updateById` 返回这条 UPDATE 匹配上了几行。没有这个 id 的门店，`WHERE id = ?` 一行都匹配不上，返回 0，这时抛 `notFound()`。改名改成了别的门店已经在用的名字，同样撞上唯一索引，和新建一样转成 409。最后 `get(storeId)` 再查一次，把改完的整行返回去，因为 `store` 对象里没有 `enabled`，直接转成 `StoreView` 会少这一项。

Controller 里加上 PUT，`src/main/java/com/fairdrop/store/AdminStoreController.java`：

```java
    @PutMapping("/{storeId}")
    public StoreView update(@PathVariable long storeId, @Valid @RequestBody StoreForm form) {
        return storeService.update(storeId, form);
    }
```

路径里的 id 用 `@PathVariable` 取，请求体用 `@Valid @RequestBody` 转换和校验，写法和前面两个接口一样。重启后把五角场店的营业时间改成 9:30 到 21:30：

```bash
curl -s -X PUT -H 'Content-Type: application/json' \
  -d '{"name":"FairDrop 五角场店（示例）","x":121.5140,"y":31.2990,"address":"上海市杨浦区（示例地址）","openTime":"09:30","closeTime":"21:30"}' \
  localhost:8080/api/admin/stores/1
```

```text
{"id":1,"name":"FairDrop 五角场店（示例）","x":121.514,"y":31.299,"address":"上海市杨浦区（示例地址）","openTime":"09:30:00","closeTime":"21:30:00","enabled":true}
```

把最后的 `/1` 换成 `/99` 再发一次，回的是 404 `STORE_NOT_FOUND`。

### 3.8 分页查询

管理端要列出所有门店，门店多了以后一次全部返回，页面放不下，也没必要，所以按页返回：一页 20 家，前端显示「第 1 页，共 N 页」。要算出一共几页，前端还得知道满足条件的一共有多少家。所以一页数据要两条 SQL：一条 `SELECT COUNT(*)` 算总数，一条带 `LIMIT` 和 `OFFSET` 的查询取出这一页。`LIMIT 20 OFFSET 40` 的意思是跳过前 40 行，取 20 行，也就是第 3 页。

以「每页 2 家、查第 2 页、名字里带 FairDrop」为例，表里一共 3 家门店时，两条 SQL 是这样配合的，看 `total` 和 `items` 各是从哪条 SQL 来的：

```mermaid
sequenceDiagram
    participant U as curl
    participant C as AdminStoreController
    participant S as StoreService
    participant P as StoreMapper
    participant D as MySQL
    U->>C: GET /api/admin/stores，name=FairDrop，page=2，size=2
    C->>S: page，关键字 FairDrop，第 2 页，每页 2 家
    S->>P: countByName
    P->>D: SELECT COUNT(*) ... WHERE name LIKE ?
    D-->>S: 3
    S->>S: offsetOf 算出跳过 2 行
    S->>P: selectPageByName
    P->>D: SELECT ... ORDER BY id LIMIT 2 OFFSET 2
    D-->>S: 第 3 家
    S-->>U: items 里 1 家，total 3，page 2，size 2
```

*`total` 来自 COUNT，`items` 来自 LIMIT 和 OFFSET；前端用 `total` 和 `size` 算出一共 2 页。*

分页的返回值是 `src/main/java/com/fairdrop/common/PageResult.java`，发售的分页列表也用它：

```java
/**
 * 分页查询的返回值。page 从 1 开始；total 是满足条件的总行数，前端用它算一共几页。
 *
 * <p>没有用 MyBatis-Plus 的分页插件：插件要另加依赖，而且没配好时 selectPage 不报错，只是悄悄返回全部行、total 为 0。
 * 一页数据就是两条 SQL：一条 COUNT，一条 LIMIT / OFFSET，写在各自的 Mapper 里，读代码时看得见。
 */
public record PageResult<T>(List<T> items, long total, int page, int size) {

    /** 第 page 页从第几行开始。用 long：page 很大时 int 乘出来会溢出成负数。 */
    public static long offsetOf(int page, int size) {
        return (long) (page - 1) * size;
    }
}
```

`PageResult<T>` 里的 `T` 是类型参数，`PageResult<StoreView>` 的 `items` 就是 `List<StoreView>`，同一个类可以装门店，也可以装发售。

页码从 1 开始，所以第 `page` 页要跳过前面 `(page - 1) * size` 行。先把 `page - 1` 转成 `long` 再乘，是因为 `int` 最大是 2147483647：有人传 `page=30000000`、`size=100`，用 `int` 乘出来超过上限，会变成一个负数，SQL 里出现负的 OFFSET 就报错了；转成 `long` 以后，算出来是一个很大的正数，查出来是空的一页。

类注释里写了为什么不用 MyBatis-Plus 的分页插件：插件没配好时不报错，只是悄悄返回全部行、`total` 为 0，这种错误很难发现；自己写两条 SQL，读代码时看得见。

两条 SQL 写在 `src/main/java/com/fairdrop/store/StoreMapper.java` 里，在 `StoreMapper` 的花括号里加上：

```java
    /**
     * 管理端的一页门店，按名字模糊查；nameKeyword 为 null 时不加条件。按 id 排序：不指定顺序的话，
     * MySQL 不保证两次查询的行序一致，翻页时可能重复或漏掉。
     *
     * <p>limit、offset 是校验过的数字，拼进 SQL 没有注入风险；用户输入的名字走参数绑定。
     */
    default List<Store> selectPageByName(String nameKeyword, long offset, int limit) {
        return selectList(whereNameContains(nameKeyword)
                .orderByAsc(Store::getId)
                .last("LIMIT " + limit + " OFFSET " + offset));
    }

    default long countByName(String nameKeyword) {
        return selectCount(whereNameContains(nameKeyword));
    }

    // ...

    /**
     * name LIKE '%关键字%'。关键字里的 % 和 _ 在 LIKE 里是通配符，先转义成普通字符：
     * 不转义的话，搜「_」会匹配所有门店。
     */
    private static LambdaQueryWrapper<Store> whereNameContains(String nameKeyword) {
        String escaped = nameKeyword == null ? null
                : nameKeyword.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        return new LambdaQueryWrapper<Store>().like(escaped != null, Store::getName, escaped);
    }
```

接口里的方法本来没有方法体，前面加了 `default` 的可以有，这是 Java 8 加的写法。这两个方法带着条件去调 `BaseMapper` 现成的 `selectList` 和 `selectCount`，SQL 还是 MyBatis-Plus 拼的。

条件用 `LambdaQueryWrapper` 拼，它是 MyBatis-Plus 用 Java 代码拼 WHERE、ORDER BY 的工具。`like(条件, 列, 值)` 生成 `name LIKE ?`，值的前后自动加上 `%`；第一个参数是 boolean，为 false 时这个条件不加，所以关键字是 `null` 时整条 SQL 没有 WHERE，查的是全部门店。`Store::getName` 是方法引用，MyBatis-Plus 从它推出列名 `name`，比直接写字符串 `"name"` 好在字段改了名，这里编译不过，不会悄悄查错列。

`orderByAsc(Store::getId)` 生成 `ORDER BY id ASC`。注释里写了原因：不指定顺序，MySQL 不保证两次查询返回的行顺序一样，翻到第 2 页时，可能又看到第 1 页的门店，也可能漏掉一家。

`last(...)` 把一段字符串原样接在 SQL 最后，这里接的是 `LIMIT 2 OFFSET 2` 这样的文字。原样拼接的东西不经过参数绑定，所以只能放数字，用户输入的名字绝不能放进去。`limit` 和 `offset` 是 `int`、`long`，又在 Controller 里校验过范围，不会有问题。

`whereNameContains` 先转义关键字。在 `LIKE` 里，`%` 匹配任意多个字符，`_` 匹配任意一个字符，管理员搜「_」，不转义的话每一家门店都匹配上了。MySQL 的 `LIKE` 默认用反斜杠转义，所以先把反斜杠本身换成两个反斜杠，再把 `%`、`_` 前面加上反斜杠，它们就只是普通字符。Java 字符串里一个反斜杠要写成 `"\\"`，所以代码里看起来多了一倍。

`src/main/java/com/fairdrop/store/StoreService.java` 里加上 `page`：

```java
    /** 管理端列表，含停用的门店。name 为空时不按名字过滤。 */
    public PageResult<StoreView> page(String name, int page, int size) {
        String keyword = StringUtils.hasText(name) ? name.trim() : null;
        long total = storeMapper.countByName(keyword);
        List<StoreView> items = storeMapper.selectPageByName(keyword, PageResult.offsetOf(page, size), size)
                .stream().map(StoreView::of).toList();
        return new PageResult<>(items, total, page, size);
    }
```

`StringUtils.hasText` 是 Spring 的工具方法，字符串里有空白以外的字符时返回 true；`null`、空字符串、全是空格的，都返回 false。关键字去掉首尾空格；没传或者只传了空格的，当作不按名字过滤。先 COUNT，再取这一页，把每个 `Store` 转成 `StoreView`。`StoreView::of` 也是方法引用，等于 `s -> StoreView.of(s)`。

Controller 里加上列表接口，`src/main/java/com/fairdrop/store/AdminStoreController.java`：

```java
    /** 分页列表，含停用的门店；name 按名字模糊查。 */
    @GetMapping
    public PageResult<StoreView> list(
            @RequestParam(required = false) @Size(max = 64, message = "名字最多 64 个字") String name,
            @RequestParam(defaultValue = "1") @Min(value = 1, message = "页码从 1 开始") int page,
            @RequestParam(defaultValue = "20") @Min(value = 1, message = "每页 1 到 100 条")
            @Max(value = 100, message = "每页 1 到 100 条") int size) {
        return storeService.page(name, page, size);
    }
```

`@RequestParam` 从 URL 的查询参数里取值，`?name=FairDrop&page=2&size=2` 里的三个值分别给了三个参数，同样按参数名对上。`required = false` 表示可以不传，不传就是 `null`；`defaultValue = "1"` 表示不传时用 1。

参数上的 `@Size`、`@Min`、`@Max` 和 `StoreForm` 上的是同一套注解，直接写在方法参数上。Spring Framework 从 6.1 起会自己检查方法参数上的这些注解，项目用的 6.2 不用再加别的东西。`size` 最大 100，免得有人一次要一万条，把库和网络都拖慢。

查询参数校验失败时，Spring 抛的是 `HandlerMethodValidationException`，和请求体校验失败时的 `MethodArgumentNotValidException` 是两个类。父类同样会把它变成一个 400，`detail` 是 `Validation failure`，同样不说是哪个参数。在 `src/main/java/com/fairdrop/common/GlobalExceptionHandler.java` 里把它也改成和请求体校验失败一样的格式：

```java
    /**
     * 查询参数、路径参数上的校验失败（比如分页的 page=0、size=1000）。Spring 默认也回 400，但没有 code 和 errors，
     * 这里改成和请求体校验失败一样的格式，前端只用认一种。
     */
    @Override
    protected ResponseEntity<Object> handleHandlerMethodValidationException(
            HandlerMethodValidationException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        List<Map<String, String>> errors = ex.getParameterValidationResults().stream()
                .flatMap(result -> result.getResolvableErrors().stream()
                        .map(error -> fieldError(result.getMethodParameter().getParameterName(),
                                error.getDefaultMessage())))
                .toList();
        return invalidRequest(errors);
    }
```

`getParameterValidationResults()` 是每个不合格参数的结果，一个参数可能违反好几条规则，所以每个结果里又是一组错误。`flatMap` 把「一组结果，每个结果一组错误」摊平成一个列表，`field` 用的是参数名 `page`、`size`。最后同样交给 `invalidRequest`，响应和请求体校验失败一模一样。

重启以后查第 1 页、每页 1 家：

```bash
curl -s 'localhost:8080/api/admin/stores?size=1'
```

```text
{"items":[{"id":1,"name":"FairDrop 五角场店（示例）",...,"enabled":true}],"total":1,"page":1,"size":1}
```

`page=0` 回 400：

```bash
curl -s 'localhost:8080/api/admin/stores?page=0'
```

```text
{"type":"about:blank","title":"Bad Request","status":400,"detail":"请求参数不合法","instance":"/api/admin/stores","code":"INVALID_REQUEST","errors":[{"field":"page","message":"页码从 1 开始"}]}
```

这种分页写法有三个代价，门店数量少，现在都可以接受：

1. `total` 和这一页是两条语句分别查的，两条之间有人新建了门店，两者可能差一家；
2. OFFSET 翻得很深会慢，`OFFSET 100000` 要 MySQL 先数过前面十万行再扔掉；
3. `LIKE '%关键字%'` 前面带 `%`，用不上 `name` 上的索引，两条 SQL 都要把整张表扫一遍；门店只有几家到几百家，扫一遍很快。

### 3.9 停用和启用

门店只停用、不删除，是因为以后的提货预约、核销记录都会按 `store_id` 记下是哪家门店，表和表之间又没有外键（「库表设计」一章讲过，以后要分库分表），数据库不会阻止你删掉一家还被引用的门店，删掉以后这些记录就查不到门店名和地址了。停用的门店那一行还在，这些记录照样查得到它；停错了，再启用一次就恢复。代价是停用的门店仍然占着名字。

`StoreMapper` 里加两个方法，一个给用户端列表用，一个改启用状态，`src/main/java/com/fairdrop/store/StoreMapper.java`：

```java
    /** 用户端列表：只要启用的。 */
    default List<Store> selectEnabled() {
        return selectList(new LambdaQueryWrapper<Store>()
                .eq(Store::getEnabled, true)
                .orderByAsc(Store::getId));
    }

    // ...

    /** 启用或停用。不存在的门店返回 0；状态本来就是这个值时 MySQL 驱动默认也返回 1（匹配行数，不是改动行数）。 */
    @Update("UPDATE fd_store SET enabled = #{enabled} WHERE id = #{id}")
    int updateEnabled(@Param("id") long id, @Param("enabled") boolean enabled);
```

`selectEnabled` 用 `eq` 生成 `WHERE enabled = ?`，值是 true，按 id 排好。

`updateEnabled` 是这一章唯一一条手写的 SQL，写在 `@Update` 注解里。`#{enabled}`、`#{id}` 是 MyBatis 的占位符，执行时换成 `?`，再把参数绑定上去；`@Param("id")` 给参数起名字，SQL 里的 `#{id}` 就是它。用 `updateById` 也能改，但要先造一个只设了 id 和 enabled 的 `Store`，一条 UPDATE 直接写出来更清楚。

注释里那句「匹配行数，不是改动行数」要留意。一家已经停用的门店再停用一次，UPDATE 其实什么都没改，可 MySQL 的 Java 驱动默认返回的是 WHERE 匹配上的行数，还是 1。所以返回 0 只有一种可能：这个 id 不存在。

`StoreService` 里，停用和启用都调同一个私有方法，`src/main/java/com/fairdrop/store/StoreService.java`：

```java
    /** 停用。重复停用不报错，结果一样。 */
    public StoreView disable(long storeId) {
        return setEnabled(storeId, false);
    }

    public StoreView enable(long storeId) {
        return setEnabled(storeId, true);
    }

    private StoreView setEnabled(long storeId, boolean enabled) {
        if (storeMapper.updateEnabled(storeId, enabled) == 0) {
            throw notFound();
        }
        return get(storeId);
    }
```

重复停用不报错：管理员点了两次「停用」，结果都是这家门店停用了，没必要第二次回一个错误。

Controller 里加两个接口，`src/main/java/com/fairdrop/store/AdminStoreController.java`：

```java
    @PostMapping("/{storeId}/disable")
    public StoreView disable(@PathVariable long storeId) {
        return storeService.disable(storeId);
    }

    @PostMapping("/{storeId}/enable")
    public StoreView enable(@PathVariable long storeId) {
        return storeService.enable(storeId);
    }
```

停用和启用是两个单独的 POST 接口，没有放进修改门店的 PUT 里。编辑门店资料和让门店下线是两件事，分成两个接口以后，改地址时不会顺手把门店停掉，请求日志里也看得出是哪一次请求停用了哪家门店。

用户端的列表在 `StoreService` 里只有一行（`src/main/java/com/fairdrop/store/StoreService.java`）：

```java
    public List<StoreView> listEnabled() {
        return storeMapper.selectEnabled().stream().map(StoreView::of).toList();
    }
```

接口是一个新的 Controller，`src/main/java/com/fairdrop/store/StoreController.java`，路径用 `/api/stores`，和管理端的 `/api/admin/stores` 分开：

```java
@RestController
@RequestMapping("/api/stores")
public class StoreController {

    private final StoreService storeService;

    public StoreController(StoreService storeService) {
        this.storeService = storeService;
    }

    /** 启用的门店，公开。 */
    // ...
    @GetMapping
    public List<StoreView> list() {
        return storeService.listEnabled();
    }
}
```

参考项目里 `list()` 上面还有一个 `@PublicApi` 注解，表示这个接口不用登录，它是「短信验证码登录」一章加的，现在先不写。用户端只能看到启用的门店，返回的是一个数组，不分页：门店没有多少家，提货时要在里面挑，一次全给更方便。

重启后停用 1 号门店，再看用户端列表：

```bash
curl -s -X POST localhost:8080/api/admin/stores/1/disable
curl -s localhost:8080/api/stores
```

```text
{"id":1,"name":"FairDrop 五角场店（示例）",...,"enabled":false}
[]
```

第一行是停用接口的返回，`enabled` 变成了 false；第二行是用户端列表，表里只有这一家的话，停用以后列表就是空的。再 `POST /api/admin/stores/1/enable`，它又回到列表里。

## 四、跑起来验证

下面从头把 7 个接口都走一遍，成功的和失败的都有。输出是按一张空的门店表写的，第一家门店的 id 是 1。想和这里的输出对上，可以先清空门店表，清空以后自增 id 从 1 重新开始：

```bash
docker exec fairdrop-mysql-1 mysql -ufairdrop -pfairdrop fairdrop -e "TRUNCATE TABLE fd_store"
```

`mysql` 会先打一行 `[Warning] Using a password on the command line interface can be insecure.`，这是提醒你密码写在了命令行里，本地开发库可以不管。然后启动应用：

```bash
mvn spring-boot:run
```

1. 新建三家门店，每条都回 201，`id` 依次是 1、2、3：

   ```bash
   curl -s -X POST -H 'Content-Type: application/json' \
     -d '{"name":"FairDrop 五角场店（示例）","x":121.5140,"y":31.2990,"address":"上海市杨浦区（示例地址）","openTime":"10:00","closeTime":"22:00"}' \
     localhost:8080/api/admin/stores
   curl -s -X POST -H 'Content-Type: application/json' \
     -d '{"name":"FairDrop 大学路店（示例）","x":121.5085,"y":31.3045,"address":"上海市杨浦区（示例地址）","openTime":"10:00","closeTime":"22:00"}' \
     localhost:8080/api/admin/stores
   curl -s -X POST -H 'Content-Type: application/json' \
     -d '{"name":"FairDrop 江湾店（示例）","x":121.4950,"y":31.3180,"address":"上海市杨浦区（示例地址）","openTime":"11:00","closeTime":"21:00"}' \
     localhost:8080/api/admin/stores
   ```

   ```text
   {"id":1,"name":"FairDrop 五角场店（示例）","x":121.514,"y":31.299,...,"enabled":true}
   {"id":2,"name":"FairDrop 大学路店（示例）","x":121.5085,"y":31.3045,...,"enabled":true}
   {"id":3,"name":"FairDrop 江湾店（示例）","x":121.495,"y":31.318,...,"enabled":true}
   ```

2. 第一条命令再执行一次，回 409：

   ```text
   {"type":"about:blank","title":"Conflict","status":409,"detail":"已经有叫「FairDrop 五角场店（示例）」的门店了（含已停用的）","instance":"/api/admin/stores","code":"STORE_NAME_TAKEN"}
   ```

3. 不带地址、经度写成 180.5，回 400，`errors` 里是 `address` 和 `x`，先后不固定：

   ```bash
   curl -s -X POST -H 'Content-Type: application/json' \
     -d '{"name":"FairDrop 新江湾城店（示例）","x":180.5,"y":31.3300,"openTime":"10:00","closeTime":"22:00"}' \
     localhost:8080/api/admin/stores
   ```

   ```text
   {...,"status":400,"detail":"请求参数不合法",...,"code":"INVALID_REQUEST","errors":[{"field":"address","message":"地址不能为空"},{"field":"x","message":"经度要在 -180 到 180 之间"}]}
   ```

4. 按 id 查：`curl -s localhost:8080/api/admin/stores/2` 回大学路店；`curl -s localhost:8080/api/admin/stores/99` 回 404，`code` 是 `STORE_NOT_FOUND`。

5. 修改：把 3 号江湾店改名成「FairDrop 五角场店（示例）」，回 409，因为这个名字 1 号在用：

   ```bash
   curl -s -X PUT -H 'Content-Type: application/json' \
     -d '{"name":"FairDrop 五角场店（示例）","x":121.4950,"y":31.3180,"address":"上海市杨浦区（示例地址）","openTime":"11:00","closeTime":"21:00"}' \
     localhost:8080/api/admin/stores/3
   ```

   ```text
   {...,"status":409,...,"instance":"/api/admin/stores/3","code":"STORE_NAME_TAKEN"}
   ```

   把营业开始改成 21:00，和结束一样，回 400，`errors` 里的字段是 `openTimeBeforeCloseTime`。

6. 分页：名字里带 FairDrop 的，每页 2 家。第 1 页是 1、2 号，第 2 页是 3 号，两页的 `total` 都是 3：

   ```bash
   curl -s -G --data-urlencode 'name=FairDrop' -d size=2 localhost:8080/api/admin/stores
   curl -s -G --data-urlencode 'name=FairDrop' -d size=2 -d page=2 localhost:8080/api/admin/stores
   ```

   ```text
   {"items":[{"id":1,...},{"id":2,...}],"total":3,"page":1,"size":2}
   {"items":[{"id":3,...}],"total":3,"page":2,"size":2}
   ```

   `-G` 让 curl 把 `-d` 和 `--data-urlencode` 的内容拼到 URL 后面当查询参数，`--data-urlencode` 还会把中文这类字符编好码。再试两个：`name=_` 查出来 `total` 是 0，说明 `_` 被当成了普通字符；`size=101` 回 400，`errors` 里是 `{"field":"size","message":"每页 1 到 100 条"}`。

7. 停用 2 号，用户端列表里只剩 1 号和 3 号，管理端的列表里 2 号还在，`enabled` 是 false；再启用 2 号，用户端列表恢复成三家：

   ```bash
   curl -s -X POST localhost:8080/api/admin/stores/2/disable
   curl -s localhost:8080/api/stores
   curl -s localhost:8080/api/admin/stores
   curl -s -X POST localhost:8080/api/admin/stores/2/enable
   ```

8. 到库里看一眼：

   ```bash
   docker exec fairdrop-mysql-1 mysql -ufairdrop -pfairdrop fairdrop -e "SELECT id, name, open_time, enabled FROM fd_store"
   ```

   ```text
   id	name	open_time	enabled
   1	FairDrop 五角场店（示例）	10:00:00	1
   2	FairDrop 大学路店（示例）	10:00:00	1
   3	FairDrop 江湾店（示例）	11:00:00	1
   ```

   `BOOLEAN` 在 MySQL 里其实是 `TINYINT(1)`，true 显示成 1。

想拿参考项目对照，要注意参考项目的 `/api/admin` 已经要求管理员登录。先按「环境准备」一章用 dev 种子数据里的管理员手机号登录，拿到 token 存进变量 `ADMIN`，上面每条管理端的命令加上 `-H "Authorization: Bearer $ADMIN"`。参考项目的库里有 4 家示例门店，新建的门店 id 从 5 开始。两个项目都用 8080 端口，同一时间只能起一个。参考项目的 `src/test/java/com/fairdrop/store/AdminStoreIntegrationTest.java` 把上面这些情况都写成了测试，自己的代码和它对不上时可以对照着看。

## 五、常见错误

### 5.1 启动报找不到 StoreMapper

启动时看到：

```text
Parameter 0 of constructor in com.fairdrop.store.StoreService required a bean of type 'com.fairdrop.store.StoreMapper' that could not be found.
```

`StoreMapper` 上忘了写 `@Mapper`。MyBatis-Plus 只给带 `@Mapper` 的接口生成实现，Spring 里没有这个 bean，创建 `StoreService` 时就没有东西可以传给它的构造方法，在接口上补上 `@Mapper` 就好。有的教程在启动类上写 `@MapperScan("包名")`，一次扫描整个包，两种写法选一种，这个项目用的是 `@Mapper`。

### 5.2 报 Table 'fairdrop.store' doesn't exist

调接口回 500，控制台里有：

```text
java.sql.SQLSyntaxErrorException: Table 'fairdrop.store' doesn't exist
```

`Store` 上没写 `@TableName("fd_store")`，MyBatis-Plus 按类名猜出了表名 `store`，在类上补上这个注解就好。

### 5.3 报 Unknown column

调接口回 500，控制台里有：

```text
java.sql.SQLSyntaxErrorException: Unknown column 'enabled' in 'field list'
```

有两种原因。一种是字段名转出来的列名和表对不上，比如字段写成了 `opentime`，转出来还是 `opentime`，表里却是 `open_time`，按驼峰改成 `openTime`。另一种是你后来才在 `schema.sql` 里加了一列，比如 `enabled`，库里的表却没变：MySQL 容器只在数据卷是空的时候执行一次建表脚本，之后改了脚本也不会再执行。这时有两种改法，`docker compose down -v && docker compose up -d --wait` 会删掉数据卷重建，库里的数据全部清掉；想保留数据，就手动补上这一列：

```bash
docker exec fairdrop-mysql-1 mysql -ufairdrop -pfairdrop fairdrop -e "ALTER TABLE fd_store ADD COLUMN enabled BOOLEAN NOT NULL DEFAULT TRUE AFTER close_time"
```

### 5.4 回 415 或者 400 里没有 code

有两种现象。一种是 `"status":415`，`title` 是 `Unsupported Media Type`：curl 用 `-d` 发请求体、又没写 `-H 'Content-Type: application/json'` 时，按表单格式（`application/x-www-form-urlencoded`）发送，`@RequestBody` 只收 JSON，Spring 就回 415，补上这个请求头就行。

另一种是 400，`detail` 是 `Failed to read request`，没有 `code` 和 `errors`：请求体不是合法的 JSON，或者某个值转不成字段的类型。门店最容易碰上的是营业时间，`LocalTime` 要求小时是两位数，`"9:30"` 要写成 `"09:30"`；`"24:00"` 也不合法，一天最晚是 `"23:59:59"`。这两种错误发生在 Jackson 转换请求体的时候，还没到 `@Valid`，由 `GlobalExceptionHandler` 的父类处理，所以有 Problem Details 的格式，没有 `code`。

### 5.5 JSON 里有 name 却报门店名称不能为空

请求体里 6 个字段都写了，却回 400，`errors` 里每个字段都说不能为空，其中一项是：

```text
{"field":"name","message":"门店名称不能为空"}
```

`create` 的参数漏了 `@RequestBody`，写成了 `create(@Valid StoreForm form)`。不写它，Spring 会到 URL 的查询参数和表单参数里找同名的值来填 `StoreForm`，请求体里的 JSON 它不读，所以每个字段都是 `null`，`@Valid` 检查时全部不合格。改法是在参数上补回 `@RequestBody`。

### 5.6 名字只有空格的门店也建成功了

`"name":"  "` 回了 201，建出来一家名字是空字符串的门店；不传 `name` 回 500；`"y":86` 也回 500，控制台里有 `Check constraint 'chk_store_y' is violated.`。

`create` 的参数漏了 `@Valid`，`StoreForm` 上的注解没有人去检查。名字只有空格时，`copyForm` 去掉空格后是空字符串，`NOT NULL` 不拦空字符串，就插进去了；不传 `name` 时 `form.name()` 是 `null`，调 `trim()` 抛空指针；纬度 86 一路走到 MySQL，被 `chk_store_y` 拒绝，变成数据库异常，落进兜底的 500。改法是在参数上补回 `@Valid`。

### 5.7 加了 @Validated 以后 page=0 回 500

分页接口传 `page=0`，原来回 400，在 `AdminStoreController` 类上加了 `@Validated` 以后，回 500，`code` 是 `INTERNAL_ERROR`，控制台里是 `ConstraintViolationException`。

Spring Framework 6.1 以前，方法参数上的 `@Min`、`@Max` 要在类上加 `@Validated` 才生效，网上很多教程是这么写的。从 6.1 起，Spring MVC 自己检查这些注解，失败时抛 `HandlerMethodValidationException`，`GlobalExceptionHandler` 把它转成 400。类上加了 `@Validated`，Spring MVC 就不再自己检查，改由 Spring 套在这个类外面的一层代理来检查，失败时抛 `ConstraintViolationException`，`GlobalExceptionHandler` 没有专门处理它，落进了兜底的 500。改法是去掉类上的 `@Validated`。

### 5.8 第 1 页少了前几家或者 page=0 回 400

一种现象是第 1 页从第 21 家开始，前 20 家门店怎么也翻不到；另一种是前端传 `page=0` 拿到 400「页码从 1 开始」。

页码从 0 还是从 1 开始，不同的框架不一样：Spring Data 的分页从 0 开始，MyBatis-Plus 的分页插件从 1 开始。这个接口规定从 1 开始，`PageResult.offsetOf` 算的是 `(page - 1) * size`。自己写的时候把公式写成了 `page * size`，第 1 页就跳过了前 20 行；前端按从 0 开始传，就会被 `@Min(1)` 挡下。前后端约定好页码从 1 开始，公式用 `(page - 1) * size`。

### 5.9 按中文名字查回 400

```bash
curl -s 'localhost:8080/api/admin/stores?name=五角场'
```

回的是 400，响应体是 Tomcat 自己的一段 HTML 错误页，请求根本没到 Spring。URL 里只能有 ASCII 字符，中文要先编码成 `%E4%BA%94` 这样的形式，Tomcat 收到没编码的中文直接拒绝。浏览器会自动编码，curl 不会。用 `-G --data-urlencode 'name=五角场'`，让 curl 编好码再拼进 URL。

### 5.10 库里的 created_at 比现在早 8 小时

到 MySQL 里查门店表，`created_at` 比你电脑上的时间早 8 个小时。

`created_at` 是 MySQL 用 `CURRENT_TIMESTAMP(3)` 填的，取的是 MySQL 当前时区的时间。MySQL 的官方镜像不设时区时用 UTC，比北京时间早 8 小时。这个项目约定所有时间都按业务时区 Asia/Shanghai（+08:00）存：应用里的「现在」来自 `ClockConfig` 提供的 `Clock`，时区固定为 Asia/Shanghai；参考项目的 `docker-compose.yml` 给 MySQL 加了 `--default-time-zone=+08:00`，环境变量里还有 `TZ: Asia/Shanghai`。自己写 compose 文件或者用别的 MySQL 时漏了这一项，就是这个现象。用这条命令检查：

```bash
docker exec fairdrop-mysql-1 mysql -ufairdrop -pfairdrop -e "SELECT @@global.time_zone, @@session.time_zone, NOW()"
```

前两列应该是 `+08:00`，第三列和你电脑上的时间一样。显示的是 `SYSTEM` 或者 `+00:00`，就是没设时区。

把 `--default-time-zone=+08:00` 加进 compose 文件里 MySQL 的 `command`，再执行 `docker compose up -d --wait`，compose 发现配置变了，会重建 MySQL 容器，数据卷保留。已经写进去的行不会自己改过来，`DATETIME` 存的就是写入时的那串时间，要么删了重建，要么用 UPDATE 加 8 小时。门店表只有这两列用 MySQL 的时间，看起来影响不大；到了发售，开放、截止时间是应用按 +08:00 写进去的，`created_at` 却是 UTC 的，同一行里的时间差 8 小时，排查问题时就对不上了。

## 六、面试会怎么问

**问：你们的接口为什么不包一层 Result，统一返回 200？**

成功时直接返回数据，失败时用 HTTP 状态码加 Problem Details（RFC 9457 定的 JSON 错误格式），里面多带一个 `code` 字段给前端判断。原因是状态码本身有含义，网关、监控、日志都按状态码统计错误率，一律 200 的话这些统计就失效了；而且登记接口要靠 200 和 202 区分「登记成功」和「还在处理」，包一层 Result 就要另外约定一套。项目里是 `GlobalExceptionHandler` 统一转换：Service 抛 `BizException`，门店不存在变成 404 `STORE_NOT_FOUND`，重名变成 409 `STORE_NAME_TAKEN`，参数校验失败变成 400 `INVALID_REQUEST`，并在 `errors` 里列出字段。

代价是前端要同时看状态码和响应体；Spring MVC 自己处理的错误，比如 JSON 解析失败，没有 `code`，前端只能按状态码判断。

**问：门店名不能重复，为什么不先查一下有没有同名的再插入？**

先查后插在并发下挡不住：判断和插入是两条 SQL，两个请求可能都先查到「没有」，再各自插入，表里就有了两家同名的。项目里靠 `fd_store` 上的唯一索引 `uk_store_name`，检查发生在 INSERT 这条语句内部，后到的那条 INSERT 一定失败，MySQL 报 1062，Spring 翻译成 `DuplicateKeyException`，`StoreService` 抓住它转成 409。有了唯一索引，先查一遍只是多一次查询，`catch` 照样要写。另外，停用的门店也占着名字，所以 409 的提示里写了「含已停用的」。

**问：表上已经有 CHECK 约束了，为什么请求对象上还要写校验注解？**

两边管的事不一样：请求对象上的 Bean Validation 在调 Service 之前检查，不合格直接回 400，告诉调用方哪个字段错了，请求到不了数据库；表上的约束是最后一道，任何写进来的数据都要过它，包括不经过接口的种子数据、手写的 SQL，以及代码里的 bug。只有表上的约束的话，坏数据也进不去，但用户拿到的是 500，比如纬度填 86，日志里是 `Check constraint 'chk_store_y' is violated.`，用户只看到「服务器内部错误」。所以两边的范围要保持一致，`StoreForm` 上的 `@Size(max = 64)` 对应 `VARCHAR(64)`，经纬度的 `@DecimalMin`、`@DecimalMax` 对应两个 CHECK。

**问：分页是怎么做的？翻到很后面的页会有什么问题？**

一页数据两条 SQL：`SELECT COUNT(*)` 算总数，返回给前端算页数；`ORDER BY id LIMIT size OFFSET (page - 1) * size` 取这一页。页码从 1 开始，`page` 和 `size` 都校验了范围，`size` 最大 100；必须带 `ORDER BY id`，不然 MySQL 不保证两次查询的顺序一样，翻页会重复或漏掉。没有用 MyBatis-Plus 的分页插件，因为它没配好时不报错，只会返回全部行、`total` 为 0。

翻得很深时，`OFFSET` 要 MySQL 先数过前面所有的行再扔掉，越往后越慢。常见的改法是记住上一页最后一个 id，下一页查 `WHERE id > 上一页最后的 id ORDER BY id LIMIT 20`，这样能用上主键索引直接定位，代价是只能一页一页往后翻，不能直接跳到第 50 页。门店的管理列表数据很少，项目里没有做这一步。另外 `total` 和这一页是两条语句查的，中间有人新建门店的话，两者可能差一行。
