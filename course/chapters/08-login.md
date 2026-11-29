# 短信验证码登录

<callout kind="info" title="前置知识">
[发售和款式的管理](07-drop-admin.md)，手上的工程有门店和发售两组接口，`/api/admin` 下的接口现在谁都能调；「架构设计」，知道为什么要用 Redis。Redis 的命令这一章用到几个，用到时再讲。
</callout>

<callout kind="abstract" title="这一章做什么">
写手机号加短信验证码的登录：发验证码、登录、查看自己、登出 4 个接口。验证码和登录状态都存在 Redis 里，每台应用实例都去同一个 Redis 查。再写两个拦截器：第一个认出带 token 的请求是谁，第二个决定这个接口要不要登录、要不要管理员。

读完你应该能：用 `SET NX EX` 限制发码频率，用 Lua 脚本让校验和删除验证码一步完成；用 Redis 的 Hash 存 token 并在每次访问时续期；用 `ThreadLocal` 在一次请求里传当前用户，并在请求结束时清掉；让所有接口默认要登录，只放行标了 `@PublicApi` 的，管理接口按路由模板要求管理员。
</callout>

## 一、这一章要做出什么

用户在 App 里输入手机号，点「获取验证码」，收到一条 6 位数字的短信，填进去就登录了；这个手机号以前没登录过的话，同时注册一个新账号。登录以后，App 拿到一个 token，以后每个请求都带上它，服务端靠它认出是谁。

这一章写 4 个接口：

| 方法 | 路径 | 做什么 | 要登录吗 |
|---|---|---|---|
| POST | `/api/auth/code` | 给手机号发登录验证码 | 不要 |
| POST | `/api/auth/login` | 手机号加验证码登录，没注册过就自动注册，返回 token | 不要 |
| GET | `/api/users/me` | 查看当前登录的用户 | 要 |
| POST | `/api/auth/logout` | 登出，这个 token 马上作废 | 要 |

本地开发不接短信服务，dev 环境下验证码直接放在发码接口的响应里。发码、登录、查看自己，三个请求是这样的：

```bash
curl -s -X POST -H 'Content-Type: application/json' -d '{"phone":"13908080001"}' localhost:8080/api/auth/code
```

```json
{"cooldownSeconds":60,"expiresInSeconds":300,"devCode":"394341","devNotice":"仅限 dev 环境：验证码直接放在响应里方便本地调试，其他环境不会返回该字段"}
```

```bash
curl -s -X POST -H 'Content-Type: application/json' -d '{"phone":"13908080001","code":"394341"}' localhost:8080/api/auth/login
```

```json
{"token":"ovuHSIg9lQhaxceGtrpqCHL3MtZYlIn7rJmyItXwC3A","expiresInSeconds":1800,"user":{"id":9,"nickname":"用户_c4ii77","role":"USER","phone":"139****0001","realNameVerified":false}}
```

```bash
curl -s -H 'Authorization: Bearer ovuHSIg9lQhaxceGtrpqCHL3MtZYlIn7rJmyItXwC3A' localhost:8080/api/users/me
```

```json
{"id":9,"nickname":"用户_c4ii77","role":"USER","phone":"139****0001","realNameVerified":false}
```

这一章贴出来的 token 都已经登出作废了。`Authorization: Bearer <token>` 是 HTTP 里带 token 的通用写法，`Bearer` 的意思是「持有这个 token 的人」。

除了这 4 个接口，这一章还给整个应用加上两条规则：

- 所有接口默认都要登录，只有标了 `@PublicApi` 的不用。门店列表、发售列表这种谁都能看的接口，要补上这个注解；
- `/api/admin` 下的接口要求管理员，普通用户回 403。

出错时还是「门店管理」里那套格式：

| 情况 | 状态码和 `code` |
|---|---|
| 手机号不是 11 位、验证码不是 6 位数字 | 400 `INVALID_REQUEST` |
| 同一个手机号 60 秒内再发码 | 429 `CODE_SEND_TOO_FREQUENT`，响应头 `Retry-After` 写着还要等几秒 |
| 验证码不对 | 400 `CODE_MISMATCH` |
| 验证码过期了、已经用过了、没发过 | 400 `CODE_EXPIRED` |
| 同一个验证码试错满 5 次 | 400 `CODE_ATTEMPTS_EXCEEDED`，这个验证码作废 |
| 没带 token、token 不对或者过期了，访问要登录的接口 | 401 `UNAUTHENTICATED` |
| 普通用户访问 `/api/admin` 下的接口 | 403 `FORBIDDEN` |
| 不是 dev 环境，又没有接短信服务 | 503 `SMS_NOT_CONFIGURED` |

## 二、一步步写

### 2.1 登录状态存在哪

HTTP 每个请求都是独立的，服务端要记住「这个请求是 9 号用户发的」，得让客户端每次带一样东西来，服务端拿它查出是谁。传统做法是 Session：登录时服务端在自己的内存里存一条「编号 → 用户」，把编号放进 Cookie 发给浏览器，浏览器以后每次带着这个 Cookie。

只有一台应用实例时这样没问题。抢购的流量大，应用要部署好几台，前面放一个负载均衡把请求分给它们。登录请求落在实例 A，Session 存在 A 的内存里；下一个请求被分到实例 B，B 的内存里没有这条 Session，就当成没登录：

![左右两半。左边 Session 存在实例 A 的内存里，下一次请求被分到实例 B，B 的内存里没有，红色箭头标着找不到；右边两台实例都连着同一个 Redis，A 登录时把 token 写进去，B 收到带 token 的请求时去 Redis 查，查得到。](../figures/08-session-vs-token.png)

*登录状态存在实例自己的内存里，下一次请求分到另一台实例就找不到；存进 Redis，每台实例拿 token 去 Redis 查，分到哪台都一样。*

这个项目把登录状态放进 Redis：登录成功时生成一串随机字符做 token，在 Redis 里存一条「token → 用户」，把 token 返回给客户端；以后每个请求带着 token，不管落在哪台实例，都去同一个 Redis 查。验证码也存在 Redis 里，道理一样：发码请求和登录请求可能落在两台实例上。

Redis 是一个把数据放在内存里的键值数据库，每条数据有一个名字（key），可以给 key 设过期时间，到点自己消失。这一章用到它的两种数据类型：String 存一个字符串，Hash 存一组「字段 → 值」，像一个小的 `Map`。

### 2.2 准备：连上 Redis

「环境准备」里，`pom.xml` 已经带了 `spring-boot-starter-data-redis`，compose 里起着 Redis。dev 配置 `application-dev.yml` 里连 Redis 的是这几行（参考项目的原文，省掉了注释）：

```yaml
spring:
  data:
    redis:
      host: 127.0.0.1
      port: 26379
```

26379 是 compose 里 Toxiproxy 的端口，它把连接转给 Redis 主节点；后面讲故障演练时，靠它在应用和 Redis 之间制造延迟和断线。「环境准备」里写的 `application-dev.yml` 已经有这几行。在终端里确认 Redis 起着：

```bash
docker exec fairdrop-redis-master-1 redis-cli PING
```

```text
PONG
```

`docker exec` 在容器里执行一条命令，`redis-cli` 是 Redis 自带的命令行客户端。这一章后面也用它看 Redis 里存了什么。Java 里用 Spring 提供的 `StringRedisTemplate` 操作 Redis，key 和值都按字符串处理，Spring Boot 已经配好了一个，直接注入就能用。

### 2.3 用户表和 UserService

用户存在 `fd_user` 表里，「库表设计」里建好了：

```mermaid
erDiagram
    fd_user {
        bigint id PK "自增"
        char phone "手机号，唯一"
        varchar nickname "昵称"
        varchar role "USER 或 ADMIN，默认 USER"
        char real_name_hash "实名信息的 HMAC，没实名时是 NULL"
        datetime real_name_verified_at "完成实名的时间"
        datetime created_at "插入时 MySQL 填"
        datetime updated_at "更新时 MySQL 刷新"
    }
```

*`phone` 上有唯一索引 `uk_user_phone`，一个手机号只能注册一个账号；`real_name_hash` 和 `real_name_verified_at` 是「实名和资格」一章用的。*

在 `com.fairdrop.user` 包下新建实体类 `User.java`：

```java
/** 用户。实名信息只存 HMAC 哈希（realNameHash），姓名和证件号明文都不落库。 */
@TableName("fd_user")
public class User {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String phone;
    private String nickname;
    private UserRole role;
    private String realNameHash;
    private LocalDateTime realNameVerifiedAt;
    /** 由数据库默认值填充，插入时为 null 即不写这一列。 */
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public boolean realNameVerified() {
        return realNameHash != null;
    }

    // ...
}
```

`// ...` 省掉的是 8 个字段的 getter 和 setter。写法和「门店管理」的 `Store` 一样，只多了一个 `realNameVerified()`：`realNameHash` 不是 `null` 就算已经实名。角色是一个枚举 `UserRole.java`，Mapper 是 `UserMapper.java`，什么方法都不用加：

```java
/** 用户角色。数据库里按枚举名存（USER / ADMIN），表上有 CHECK 约束。 */
public enum UserRole {
    USER,
    ADMIN
}
```

```java
@Mapper
public interface UserMapper extends BaseMapper<User> {
}
```

登录时要按手机号找用户，找不到就注册一个。新建 `UserService.java`：

```java
@Service
public class UserService {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String NICKNAME_CHARS = "abcdefghijkmnpqrstuvwxyz23456789";

    private final UserMapper userMapper;
    private final RealNameHasher realNameHasher;
    private final Clock clock;

    public UserService(UserMapper userMapper, RealNameHasher realNameHasher, Clock clock) {
        this.userMapper = userMapper;
        this.realNameHasher = realNameHasher;
        this.clock = clock;
    }

    public User findByPhone(String phone) {
        return userMapper.selectOne(new LambdaQueryWrapper<User>().eq(User::getPhone, phone));
    }

    /**
     * 按手机号找用户，没有就注册一个普通用户。
     * 同一个新手机号并发登录时，两边都可能走到 insert，输的一方撞唯一索引，回头再查一次即可。
     */
    public User findOrCreateByPhone(String phone) {
        User existing = findByPhone(phone);
        if (existing != null) {
            return existing;
        }
        User user = new User();
        user.setPhone(phone);
        user.setNickname(randomNickname());
        user.setRole(UserRole.USER);
        try {
            userMapper.insert(user);
            return user;
        } catch (DuplicateKeyException e) {
            return findByPhone(phone);
        }
    }

    public User require(long userId) {
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw BizException.unauthorized("账号不存在，请重新登录");
        }
        return user;
    }

    // ...

    private static String randomNickname() {
        StringBuilder sb = new StringBuilder("用户_");
        for (int i = 0; i < 6; i++) {
            sb.append(NICKNAME_CHARS.charAt(RANDOM.nextInt(NICKNAME_CHARS.length())));
        }
        return sb.toString();
    }
}
```

构造方法里的 `RealNameHasher` 和 `// ...` 省掉的绑定实名方法是「实名和资格」一章的，你的工程里还没有 `RealNameHasher` 这个类，构造方法里先不加这个参数和字段。`Clock` 也是绑定实名时用的，留着不碍事。

- `findOrCreateByPhone`：先按手机号查，查到就返回。查不到就新建一个普通用户，昵称是「用户_」加 6 个随机字符。同一个新手机号的两个登录请求同时到，两边可能都没查到、都去插入，`phone` 上的唯一索引只让一条插进去，另一条抛 `DuplicateKeyException`，抓住以后再查一次，查到的就是对方刚插进去的那一行。和「门店管理」里门店重名的处理一样，唯一索引兜底；
- `randomNickname`：`NICKNAME_CHARS` 里去掉了 `l`、`o`、`0`、`1` 这几个容易看错的字符。`SecureRandom` 是 Java 自带的安全随机数，下一节讲为什么不用 `Random`；
- `require`：按 id 查用户，查不到回 401。token 还在、账号却被删了的时候会走到这里。

`BizException.unauthorized` 是「门店管理」里省掉的工厂方法，在 `BizException.java` 里加上：

```java
    public static BizException unauthorized(String message) {
        return new BizException(HttpStatus.UNAUTHORIZED, ErrorCodes.UNAUTHENTICATED, message);
    }
```

401 的错误码固定是 `ErrorCodes.UNAUTHENTICATED`，这个常量「门店管理」里已经写好了，所以这个方法只收一个提示语。

### 2.4 Redis 里的 key

在 `com.fairdrop.auth` 包下新建 `RedisKeys.java`，把登录用到的 key 都写在一处：

```java
/**
 * 登录相关的 Redis key。
 *
 * <p>验证码、试错计数、发送冷却三个 key 用 {手机号} 作 hash tag：Redis Cluster 只对花括号里的部分算 slot，
 * 所以同一手机号的三个 key 落在同一个 slot，Lua 脚本才能同时操作它们。
 */
final class RedisKeys {

    private RedisKeys() {
    }

    /** 验证码，String，TTL = fairdrop.auth.code-ttl。 */
    static String loginCode(String phone) {
        return "login:code:{" + phone + "}";
    }

    /** 当前验证码的试错次数，String 计数器。 */
    static String loginCodeAttempts(String phone) {
        return "login:code-attempts:{" + phone + "}";
    }

    /** 发送冷却标记，SET NX EX 60：存在期间不能再发。 */
    static String loginCodeCooldown(String phone) {
        return "login:code-cooldown:{" + phone + "}";
    }

    /** 登录 token，Hash（id / nickname / role），TTL = fairdrop.auth.token-ttl，每次访问续期。 */
    static String loginToken(String token) {
        return "login:token:" + token;
    }
}
```

key 用冒号分段，`login:code:{13908080001}` 一看就知道是登录验证码、哪个手机号的。类和方法都没写 `public`，只有 `auth` 包里的类能用。四个 key 各存什么、多久过期、什么时候删：

![四张横着的卡片从上往下排，每张写着 key、类型和值、过期时间、什么时候删。前三张是发码冷却、验证码、试错计数，左边一个蓝色的括号把它们括在一起，标着同一个手机号的 hash tag；最下面一张是 token，类型是 Hash，存 id、nickname、role。](../figures/08-redis-keys.png)

*登录用到四个 Redis key：发码冷却 60 秒、验证码 5 分钟、试错计数 5 分钟、token 30 分钟；前三个用同一个手机号做 hash tag。*

过期时间来自 `application.yml` 里 `fairdrop.auth` 那几行，「发售和款式的管理」一章已经照抄进来了：`token-ttl: 30m`、`code-ttl: 5m`、`code-resend-interval: 60s`、`code-max-attempts: 5`。`FairdropProperties` 把它们读成 `Duration` 和 `int`，代码里用 `properties.auth().codeTtl()` 这样取。

手机号外面的花括号叫 **hash tag**。数据多了以后 Redis 会部署成集群（Redis Cluster），key 按名字算出一个编号（slot），分到不同的节点上。一个 Lua 脚本里操作的几个 key 必须在同一个 slot，不然集群直接拒绝执行。有了花括号，Redis 只拿花括号里的部分算 slot，同一个手机号的三个 key 一定落在一起。现在的 compose 里 Redis 不是集群，有没有花括号都能跑，先写上，以后换成集群不用改 key。

### 2.5 token 和登录态

token 对应的用户信息，用一个 record 表示。新建 `LoginUser.java`：

```java
/**
 * 登录态里保存的用户信息，存在 Redis 的 token Hash 里，请求期间放在 {@link UserContext}。
 *
 * <p>角色在登录时写入，之后改角色要重新登录才生效（token 最长 30 分钟不活动就过期）。
 */
public record LoginUser(long id, String nickname, UserRole role) {

    static final String FIELD_ID = "id";
    static final String FIELD_NICKNAME = "nickname";
    static final String FIELD_ROLE = "role";

    public boolean isAdmin() {
        return role == UserRole.ADMIN;
    }

    Map<String, String> toHash() {
        return Map.of(FIELD_ID, Long.toString(id), FIELD_NICKNAME, nickname, FIELD_ROLE, role.name());
    }

    /** Hash 缺字段或内容不合法时返回 empty，当成无效 token 处理，而不是抛 500。 */
    static Optional<LoginUser> fromHash(Map<Object, Object> hash) {
        try {
            Object id = hash.get(FIELD_ID);
            Object nickname = hash.get(FIELD_NICKNAME);
            Object role = hash.get(FIELD_ROLE);
            if (id == null || nickname == null || role == null) {
                return Optional.empty();
            }
            return Optional.of(new LoginUser(Long.parseLong(id.toString()), nickname.toString(),
                    UserRole.valueOf(role.toString())));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
```

`record` 是 Java 16 起有的写法，括号里列出的三个字段自动生成构造方法和取值方法 `id()`、`nickname()`、`role()`，字段都是 `final` 的，创建以后不能改。注释里的 `UserContext` 是 2.9 节写的类。

- `toHash` 把三个字段转成字符串，存进 Redis 的 Hash；
- `fromHash` 反过来，从 Redis 读出的 Hash 拼回 `LoginUser`。字段缺了，或者 `id` 不是数字、`role` 不是 `USER` 和 `ADMIN` 之一，`Long.parseLong` 和 `UserRole.valueOf` 会抛 `IllegalArgumentException`，这里抓住它返回空的 `Optional`，当成这个 token 无效。`Optional` 是一个「可能有值、可能没有」的盒子，`Optional.empty()` 是空的，`Optional.of(x)` 装着 `x`。

注释第二段说的「改角色要重新登录才生效」，是因为角色在登录时就写进了 Redis，后面每次请求都从 Redis 读，不再查 `fd_user`。2.11 节会实际碰到。

签发 token 的类 `TokenStore.java`：

```java
/** 登录 token 的签发、查询续期和吊销。token 是不透明的随机串，服务端在 Redis 里查它对应谁。 */
@Component
public class TokenStore {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();

    private final StringRedisTemplate redis;
    private final Duration ttl;

    public TokenStore(StringRedisTemplate redis, FairdropProperties properties) {
        this.redis = redis;
        this.ttl = properties.auth().tokenTtl();
    }

    /** 签发新 token。HSET 和 EXPIRE 放在同一个 MULTI 里，不会留下没有过期时间的 token。 */
    public String issue(LoginUser user) {
        String token = newToken();
        String key = RedisKeys.loginToken(token);
        Map<String, String> fields = user.toHash();
        redis.execute(new SessionCallback<List<Object>>() {
            @Override
            @SuppressWarnings({"unchecked", "rawtypes"})
            public List<Object> execute(RedisOperations operations) throws DataAccessException {
                operations.multi();
                operations.opsForHash().putAll(key, fields);
                operations.expire(key, ttl);
                return operations.exec();
            }
        });
        return token;
    }

    /** 32 字节随机数，base64url 编码。压测的批量签发（{@link BenchTokenIssuer}）也用它，两边格式一致。 */
    static String newToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return ENCODER.encodeToString(bytes);
    }

    // ...

    public Duration ttl() {
        return ttl;
    }
}
```

`// ...` 省掉的是查 token 和吊销 token 两个方法，2.9 节和 2.11 节加。`newToken` 注释里的 `BenchTokenIssuer` 是参考项目压测时批量签 token 用的，这门课不写它，注释里提到一个不存在的类不影响编译。

先看 token 怎么生成。`newToken` 取 32 个字节的随机数，用 Base64 编成字符串。`getUrlEncoder()` 用的字符表是字母、数字、`-` 和 `_`，放进 URL 和请求头里都不用转义；`withoutPadding()` 去掉末尾的 `=`。32 字节编出来固定是 43 个字符。

随机数用 `SecureRandom`，不用 `java.util.Random`。`Random` 是按一个公式从种子算出下一个数，拿到它输出的几个数，就能推出后面的数，别人看过自己的 token 以后，有可能算出下一个人的 token。`SecureRandom` 用的是操作系统收集的随机来源，推不出来。2.3 节的昵称、下一节的验证码也都用它。

再看 `issue`。它往 Redis 写两条命令：`HSET` 把三个字段写进 Hash（`putAll` 发的就是 `HSET`），`EXPIRE` 给这个 key 设 30 分钟过期。两条命令分开发的话，第一条成功、应用在发第二条之前挂了，Redis 里就留下一个永远不过期的 token。`MULTI` 开始一个事务，后面的命令先排队，`EXEC` 时一起执行，中间不会插进别的客户端的命令，也不会只执行一半。

在 Spring 里，`MULTI` 和 `EXEC` 必须在同一个 Redis 连接上发。`redis.execute(new SessionCallback ...)` 就是为这个准备的：Spring 拿一个连接，在这个连接上执行 `execute` 方法里的全部命令。`new SessionCallback<List<Object>>() { ... }` 是一个**匿名内部类**：当场写一个实现了 `SessionCallback` 接口的类并 new 出一个对象，类没有名字。`@SuppressWarnings` 让编译器不要对这几行报泛型的警告，`RedisOperations` 是 Spring 定义的不带类型参数的接口，写成这样是它的标准用法。

### 2.6 短信通道

发短信要接短信服务商，不同环境的做法不一样，先写一个接口。在 `com.fairdrop.auth.sms` 包下新建 `SmsGateway.java`：

```java
/**
 * 短信通道。实现类不得把验证码写进日志：日志会被收集、转发、长期保存，看得到日志的人就能登录任何账号。
 */
public interface SmsGateway {

    /** 把登录验证码发给这个手机号。发送失败时抛异常。 */
    void sendLoginCode(String phone, String code);

    /**
     * 是否把验证码直接放进发码接口的响应里。只有 dev 环境的实现返回 true，方便本地不接短信也能登录。
     */
    default boolean echoesCodeToClient() {
        return false;
    }
}
```

`default` 方法是接口里带默认实现的方法，实现类不写它就用这个默认值。两个实现写在 `SmsGatewayConfig.java` 里：

```java
/**
 * 短信通道的装配：dev 环境不发短信，验证码回显在响应里；其他环境在接入真实短信服务之前，发码接口返回 503。
 */
@Configuration
public class SmsGatewayConfig {

    private static final Logger log = LoggerFactory.getLogger(SmsGatewayConfig.class);

    @Bean
    @Profile("dev")
    public SmsGateway devEchoSmsGateway() {
        log.warn("dev 短信通道：不发真实短信，验证码只放在 /api/auth/code 的响应里（devCode 字段），仅限本地开发");
        return new SmsGateway() {
            @Override
            public void sendLoginCode(String phone, String code) {
                // 什么都不做，也不打日志。验证码由 AuthService 放进响应。
            }

            @Override
            public boolean echoesCodeToClient() {
                return true;
            }
        };
    }

    @Bean
    @Profile("!dev")
    public SmsGateway unconfiguredSmsGateway() {
        return (phone, code) -> {
            throw BizException.serviceUnavailable("SMS_NOT_CONFIGURED", "短信服务未配置，暂时无法发送验证码");
        };
    }
}
```

`@Bean` 标在方法上，方法的返回值交给 Spring 管理，别的类注入 `SmsGateway` 时拿到的就是它。`@Profile("dev")` 让这个方法只在 dev profile 下生效，`@Profile("!dev")` 是除了 dev 以外都生效，两个里正好有一个生效。「环境准备」里 `mvn spring-boot:run` 默认带着 dev profile，启动日志里会多一行 `dev 短信通道：...` 的提醒。

- dev 的实现什么都不发，`echoesCodeToClient()` 返回 `true`，验证码会放进响应，本地不接短信服务也能登录；
- 其他环境的实现是一个 lambda：`SmsGateway` 只有一个没有默认实现的方法，可以用 lambda 写，`(phone, code) -> { ... }` 就是 `sendLoginCode` 的方法体。它直接抛 503。真要上线，再写一个调短信服务商接口的实现换掉它。

接口注释里那句很重要：验证码不能打进日志。日志会被收集到日志平台、保存很久，能看日志的人比能登录服务器的人多得多，验证码进了日志，这些人就能登录任何人的账号。dev 的实现里特地写了「也不打日志」。

`serviceUnavailable` 是 `BizException` 的又一个工厂方法，加上：

```java
    public static BizException serviceUnavailable(String code, String message) {
        return new BizException(HttpStatus.SERVICE_UNAVAILABLE, code, message);
    }
```

### 2.7 发验证码

发码、登录、登出的逻辑都在 `AuthService.java` 里，先写类的开头和发码：

```java
/**
 * 短信验证码登录。
 *
 * <p>和原版黑马点评相比改了这几处：同一手机号 60 秒内只能发一次；验证码不进日志；
 * 校验和删除在一个 Lua 脚本里原子完成，用过即失效；最多试错 5 次；登出会删 token。
 */
@Service
public class AuthService {

    public static final String DEV_CODE_NOTICE = "仅限 dev 环境：验证码直接放在响应里方便本地调试，其他环境不会返回该字段";

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final DefaultRedisScript<Long> VERIFY_CODE_SCRIPT = new DefaultRedisScript<>();

    static {
        // 文件名全小写：原版 unlock.lua / unLock.lua 大小写不一致，打成 jar 或在 Linux 上就找不到
        VERIFY_CODE_SCRIPT.setLocation(new ClassPathResource("lua/verify_login_code.lua"));
        VERIFY_CODE_SCRIPT.setResultType(Long.class);
    }

    private final StringRedisTemplate redis;
    private final SmsGateway smsGateway;
    private final TokenStore tokenStore;
    private final UserService userService;
    private final FairdropProperties.Auth config;

    public AuthService(StringRedisTemplate redis, SmsGateway smsGateway, TokenStore tokenStore,
                       UserService userService, FairdropProperties properties) {
        this.redis = redis;
        this.smsGateway = smsGateway;
        this.tokenStore = tokenStore;
        this.userService = userService;
        this.config = properties.auth();
    }

    public SendCodeResult sendCode(String phone) {
        String cooldownKey = RedisKeys.loginCodeCooldown(phone);
        Duration interval = config.codeResendInterval();
        // SET NX EX：判断「60 秒内发过没有」和「记下这次发送」是一条命令，并发请求只有一个能通过
        Boolean first = redis.opsForValue().setIfAbsent(cooldownKey, "1", interval);
        if (!Boolean.TRUE.equals(first)) {
            Long ttl = redis.getExpire(cooldownKey, TimeUnit.SECONDS);
            long retryAfter = ttl == null || ttl < 1 ? 1 : ttl;
            throw BizException.tooManyRequests("CODE_SEND_TOO_FREQUENT",
                    "验证码发送太频繁，请 " + retryAfter + " 秒后再试", retryAfter);
        }

        String code = String.format("%06d", RANDOM.nextInt(1_000_000));
        String codeKey = RedisKeys.loginCode(phone);
        redis.opsForValue().set(codeKey, code, config.codeTtl());
        redis.delete(RedisKeys.loginCodeAttempts(phone));
        try {
            smsGateway.sendLoginCode(phone, code);
        } catch (RuntimeException e) {
            // 没发出去就不占用冷却时间，让用户可以马上重试
            redis.delete(List.of(codeKey, cooldownKey));
            throw e;
        }
        String devCode = smsGateway.echoesCodeToClient() ? code : null;
        return new SendCodeResult(interval.toSeconds(), config.codeTtl().toSeconds(), devCode);
    }

    // ...

    /** @param devCode 仅 dev 环境有值 */
    public record SendCodeResult(long cooldownSeconds, long expiresInSeconds, String devCode) {
    }

    // ...
}
```

类注释里的「原版黑马点评」是很多人学 Spring Boot 时做过的一个点评项目，它也用短信验证码登录。注释列的几处，就是这一章要讲的几件事。`static { ... }` 和 `VERIFY_CODE_SCRIPT` 是下一节校验验证码用的，`// ...` 省掉的是登录、登出两个方法和登录的返回值，下一节和 2.11 节写。

`sendCode` 分三步。

**第一步，60 秒内只能发一次。** `setIfAbsent(cooldownKey, "1", interval)` 对应 Redis 的 `SET key 1 NX EX 60`：`NX` 是 key 不存在时才写，`EX 60` 是 60 秒后过期。key 不存在，写进去，返回 `true`，这次可以发；key 已经在了，什么都不写，返回 `false`。「判断有没有」和「记下来」是同一条命令，Redis 一次只执行一条命令，两个请求同时来，只有一个拿到 `true`。

拿到 `false` 时，`getExpire` 查这个 key 还剩几秒过期，对应 `TTL` 命令，放进 429 里告诉客户端还要等多久。`ttl < 1` 时按 1 秒算：可能查的这一刻 key 正好过期了，`TTL` 返回 -2，告诉客户端「等 -2 秒」没有意义。`Boolean.TRUE.equals(first)` 这样写，是因为 `first` 是包装类型 `Boolean`，可能是 `null`，直接写 `!first` 遇到 `null` 会抛空指针异常。

**第二步，生成验证码存进 Redis。** `RANDOM.nextInt(1_000_000)` 取 0 到 999999 的随机数，`String.format("%06d", ...)` 补足 6 位，`42` 变成 `000042`。`1_000_000` 里的下划线只是让数字好读，和 `1000000` 一样。`set(codeKey, code, config.codeTtl())` 存验证码，5 分钟过期，再发一次就覆盖掉旧的。旧验证码的试错次数也删掉，新验证码从 0 次算起。

**第三步，发短信。** 发送失败时，把刚写的验证码和冷却 key 都删掉再把异常抛出去，不然用户没收到短信，还得白等 60 秒才能重发。最后，dev 环境把验证码放进返回值，其他环境是 `null`。

429 要带上还要等几秒，用 `BizException` 的第 4 个字段 `retryAfterSeconds`，「门店管理」的 `GlobalExceptionHandler` 看到它不是 `null`，就加上 `Retry-After` 响应头。工厂方法：

```java
    public static BizException tooManyRequests(String code, String message, long retryAfterSeconds) {
        return new BizException(HttpStatus.TOO_MANY_REQUESTS, code, message, retryAfterSeconds);
    }
```

它调的是 `private` 的那个 4 个参数的构造方法，这个类自己的方法可以调。

接下来写接口。这两个接口不登录也要能调，参考项目用一个自己写的注解 `@PublicApi` 把它们标出来，2.10 节的拦截器看到这个注解就放行。先在 `auth` 包里把注解建好：

```java
/**
 * 标在 Controller 方法或类上，表示这个接口不需要登录。
 *
 * <p>默认所有接口都要登录，只有显式标了这个注解的才放行（默认拒绝）。原版黑马点评是反过来的：
 * 拦截器里列一串不拦的路径，漏写一条或写宽一条（比如 /shop/**），管理接口就对匿名用户开放了。
 *
 * <p>/api/admin/** 下的接口即使标了这个注解也仍然要求 ADMIN，见 {@link LoginRequiredInterceptor}。
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.TYPE})
public @interface PublicApi {
}
```

`@interface` 定义一个注解。`@Target` 说它能标在哪：`METHOD` 是方法，`TYPE` 是类。`@Retention(RetentionPolicy.RUNTIME)` 让它在程序运行时还在，拦截器才读得到；不写的话编译以后就没了。`@Documented` 让它出现在生成的 API 文档里。注释里说的默认拒绝，2.10 节讲。

新建 `AuthController.java`，先写发码接口：

```java
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    static final String PHONE_REGEX = "^1[3-9]\\d{9}$";

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    /** 发送登录验证码。同一手机号 60 秒内只能发一次，超过返回 429 和 Retry-After。 */
    @PublicApi
    @PostMapping("/code")
    public SendCodeResponse sendCode(@Valid @RequestBody SendCodeRequest request) {
        AuthService.SendCodeResult result = authService.sendCode(request.phone());
        return new SendCodeResponse(result.cooldownSeconds(), result.expiresInSeconds(), result.devCode(),
                result.devCode() == null ? null : AuthService.DEV_CODE_NOTICE);
    }

    // ...

    public record SendCodeRequest(
            @NotBlank(message = "手机号不能为空") @Pattern(regexp = PHONE_REGEX, message = "手机号格式不正确") String phone) {
    }

    /**
     * @param devCode   只有 dev 环境才有，其他环境这个字段不出现
     * @param devNotice devCode 的说明
     */
    public record SendCodeResponse(long cooldownSeconds, long expiresInSeconds, String devCode, String devNotice) {
    }

    // ...
}
```

请求体和响应体都写成 Controller 里的 record。`@Pattern` 用正则表达式检查手机号：`^1` 以 1 开头，`[3-9]` 第二位是 3 到 9，`\\d{9}` 后面再跟 9 位数字（Java 字符串里反斜杠要写两个），`$` 到这里结束，一共 11 位。`devCode` 是 `null` 时，`devNotice` 也给 `null`。参考项目的 `application.yml` 里有一行 `default-property-inclusion: non_null`，让值是 `null` 的字段不出现在 JSON 里，所以接上真的短信服务以后，响应里没有这两个字段。你的 `application.yml` 里还没有这一行，加在 `spring:` 下面：

```yaml
spring:
  # ...
  jackson:
    default-property-inclusion: non_null
```

`jackson` 是 Spring Boot 把对象转成 JSON 用的库。

启动应用，发一次码，马上再发一次。`curl -i` 把响应头也打出来：

```bash
curl -s -i -X POST -H 'Content-Type: application/json' -d '{"phone":"13908080001"}' localhost:8080/api/auth/code
curl -s -i -X POST -H 'Content-Type: application/json' -d '{"phone":"13908080001"}' localhost:8080/api/auth/code
```

```text
HTTP/1.1 200 
Content-Type: application/json
Transfer-Encoding: chunked
Date: Sun, 29 Nov 2026 05:33:59 GMT

{"cooldownSeconds":60,"expiresInSeconds":300,"devCode":"394341","devNotice":"仅限 dev 环境：验证码直接放在响应里方便本地调试，其他环境不会返回该字段"}
HTTP/1.1 429 
Retry-After: 59
Content-Type: application/problem+json
Transfer-Encoding: chunked
Date: Sun, 29 Nov 2026 05:33:59 GMT

{"type":"about:blank","title":"Too Many Requests","status":429,"detail":"验证码发送太频繁，请 59 秒后再试","instance":"/api/auth/code","code":"CODE_SEND_TOO_FREQUENT"}
```

第二次回 429，`Retry-After: 59` 是还要等 59 秒。

下面这个组件把这一章的 8 个请求一步步走一遍：每个请求先经过 Spring MVC 的路由，再经过两层拦截器（2.9、2.10 节写），然后才到 Controller；右边是 Redis 里有关的 key，和这条线程上放着的当前用户。用上面的下拉框切换请求：

:::widget widgets/08-login-flow.html height=1180

[组件里看第二次发码怎么被 SET NX 挡下](#widget:08-login-flow?path=resend&step=end)。到 Redis 里看三个 key 的剩余秒数（`TTL` 返回 -2 表示 key 不存在）：

```bash
docker exec fairdrop-redis-master-1 redis-cli TTL 'login:code-cooldown:{13908080001}'
docker exec fairdrop-redis-master-1 redis-cli TTL 'login:code:{13908080001}'
docker exec fairdrop-redis-master-1 redis-cli TTL 'login:code-attempts:{13908080001}'
```

```text
60
300
-2
```

冷却 key 和验证码 key 都在，一个 60 秒、一个 300 秒；还没有输错过，试错计数的 key 不存在。这几条是在 429 之后马上查的，`Retry-After` 是 59、这里是 60：`getExpire` 按毫秒取剩余时间再往下取整，`redis-cli` 的 `TTL` 是四舍五入。key 名外面加单引号，是因为花括号在有些 shell 里有特殊含义。

### 2.8 校验验证码和登录

登录时要做三件事：读出 Redis 里的验证码；和用户填的比；对了就删掉，免得同一个验证码被用第二次。拆成 `GET`、Java 里比较、`DEL` 三步的话，两个请求拿着同一个验证码同时来，可能都在对方 `DEL` 之前 `GET` 到，两个都登录成功。验证码被人截到时，这就是一个漏洞。

<callout kind="predict" title="同一个正确的验证码，10 个登录请求同时到，有几个登录成功">
- [x] 1 个
- [ ] 10 个，每个请求读到的验证码都是对的
- [ ] 不一定，看请求到达的先后

1 个成功，另外 9 个回 400 CODE_EXPIRED。校验和删除在同一个 Lua 脚本里，Redis 执行一个脚本时不会插进别的命令，第一个脚本删掉验证码以后，后面 9 个脚本 GET 到的都是空。同样的命令跑了两次，都是 1 个 200、9 个 400。
</callout>

参考项目把这三步写进一个 **Lua 脚本**，整个脚本交给 Redis 执行。Redis 执行脚本时不会插进别的客户端的命令，脚本里的几条命令就像一条命令一样。新建 `src/main/resources/lua/verify_login_code.lua`：

```lua
-- 原子地校验并消费登录验证码。
-- KEYS[1] 验证码 key，KEYS[2] 试错计数 key（两个 key 用同一个 hash tag，Redis Cluster 下落在同一个 slot）
-- ARGV[1] 用户提交的验证码，ARGV[2] 最多试错次数，ARGV[3] 计数 key 的过期秒数
-- 返回：1 通过（验证码已删除，不能再用）；0 不匹配；-1 不存在或已过期；-2 试错次数用完（验证码已作废）
local stored = redis.call('GET', KEYS[1])
if not stored then
    return -1
end
if stored == ARGV[1] then
    redis.call('DEL', KEYS[1], KEYS[2])
    return 1
end
local attempts = redis.call('INCR', KEYS[2])
if attempts == 1 then
    redis.call('EXPIRE', KEYS[2], tonumber(ARGV[3]))
end
if attempts >= tonumber(ARGV[2]) then
    redis.call('DEL', KEYS[1], KEYS[2])
    return -2
end
return 0
```

Lua 的语法这里用到的不多：`--` 开头是注释；`local` 声明一个变量；`if 条件 then ... end` 是 if 语句；`redis.call('GET', ...)` 在脚本里执行一条 Redis 命令。脚本收两组参数：`KEYS` 是要操作的 key，`ARGV` 是别的值，下标从 1 开始，`tonumber` 把字符串转成数字。

从上往下读：

1. `GET` 验证码，取不到（过期了、用过了、没发过）返回 -1；
2. 和用户填的一样，`DEL` 掉验证码和试错计数，返回 1；
3. 不一样，`INCR` 把试错计数加 1。`INCR` 对不存在的 key 先当成 0 再加，所以第一次输错时计数 key 才建出来，这时给它设上和验证码一样的过期时间；
4. 次数到了上限（5 次），把验证码和计数一起删掉，返回 -2，这个验证码作废，只能重新发码；没到上限返回 0。

试错上限是为了挡住猜：验证码只有 6 位数字，一共 100 万种，不限次数的话，写个程序一个个试，总能试出来。限 5 次以后，每发一次码最多猜 5 次，猜中的机会是 20 万分之一；再要猜，得重新发码，发码又有 60 秒的冷却。

回到 `AuthService`，类开头的 `static { ... }` 是**静态初始化块**，类第一次加载时执行一次：`DefaultRedisScript` 是 Spring 对 Lua 脚本的封装，`setLocation` 告诉它脚本在 classpath 的 `lua/verify_login_code.lua`，`setResultType(Long.class)` 说脚本返回的是整数。注释里提到原版的脚本文件名大小写不一致：macOS 和 Windows 的文件系统默认不分大小写，本地能跑，打成 jar 或者放到 Linux 上就找不到文件。

`AuthService` 里加登录的方法：

```java
    public LoginResult login(String phone, String code) {
        Long verdict = redis.execute(VERIFY_CODE_SCRIPT,
                List.of(RedisKeys.loginCode(phone), RedisKeys.loginCodeAttempts(phone)),
                code, String.valueOf(config.codeMaxAttempts()), String.valueOf(config.codeTtl().toSeconds()));
        if (verdict == null || verdict != 1L) {
            throw codeRejected(verdict);
        }
        User user = userService.findOrCreateByPhone(phone);
        LoginUser loginUser = new LoginUser(user.getId(), user.getNickname(), user.getRole());
        String token = tokenStore.issue(loginUser);
        return new LoginResult(token, tokenStore.ttl().toSeconds(), user);
    }
```

```java
    private static BizException codeRejected(Long verdict) {
        if (verdict != null && verdict == -1L) {
            return BizException.badRequest("CODE_EXPIRED", "验证码已过期或未发送，请重新获取");
        }
        if (verdict != null && verdict == -2L) {
            return BizException.badRequest("CODE_ATTEMPTS_EXCEEDED", "验证码错误次数过多，请重新获取");
        }
        return BizException.badRequest("CODE_MISMATCH", "验证码错误");
    }
```

```java
    public record LoginResult(String token, long expiresInSeconds, User user) {
    }
```

`redis.execute(脚本, key 列表, 其余参数...)` 执行 Lua 脚本：`List.of(...)` 里的两个 key 成了脚本里的 `KEYS[1]`、`KEYS[2]`，后面三个字符串成了 `ARGV[1]` 到 `ARGV[3]`。返回 1 才往下走，其余的由 `codeRejected` 换成对应的 400。

通过以后，按手机号找到或注册用户，用它的 id、昵称、角色签一个 token，连同有效期和用户一起返回。`verdict != 1L` 里的 `1L` 是 `long` 类型的 1，`verdict` 是 `Long`，和 `long` 比较时 Java 会把它拆成 `long` 再比。

`AuthController` 里加登录的接口和它的请求体、响应体：

```java
    /** 验证码登录；手机号没注册过就自动注册。 */
    @PublicApi
    @PostMapping("/login")
    public LoginResponse login(@Valid @RequestBody LoginRequest request) {
        AuthService.LoginResult result = authService.login(request.phone(), request.code());
        return new LoginResponse(result.token(), result.expiresInSeconds(), MeView.of(result.user()));
    }
```

```java
    public record LoginRequest(
            @NotBlank(message = "手机号不能为空") @Pattern(regexp = PHONE_REGEX, message = "手机号格式不正确") String phone,
            @NotBlank(message = "验证码不能为空") @Pattern(regexp = "^\\d{6}$", message = "验证码是 6 位数字") String code) {
    }

    public record LoginResponse(String token, long expiresInSeconds, MeView user) {
    }
```

响应里的用户不直接返回 `User`，换成 `MeView`，在 `user` 包里新建：

```java
/** 返回给前端的当前用户信息。手机号打码，实名只给「是否已实名」。 */
public record MeView(Long id, String nickname, UserRole role, String phone, boolean realNameVerified) {

    public static MeView of(User user) {
        return new MeView(user.getId(), user.getNickname(), user.getRole(), mask(user.getPhone()),
                user.realNameVerified());
    }

    static String mask(String phone) {
        if (phone == null || phone.length() != 11) {
            return phone;
        }
        return phone.substring(0, 3) + "****" + phone.substring(7);
    }
}
```

`mask` 留下手机号的前 3 位和后 4 位，中间换成 4 个星号。`User` 里的 `realNameHash` 不能给前端，`MeView` 只给一个「是否已实名」。

用上一节发的验证码，先输错一次，再输对，再用同一个验证码登录一次：

```bash
curl -s -X POST -H 'Content-Type: application/json' -d '{"phone":"13908080001","code":"000000"}' localhost:8080/api/auth/login
curl -s -X POST -H 'Content-Type: application/json' -d '{"phone":"13908080001","code":"394341"}' localhost:8080/api/auth/login
curl -s -X POST -H 'Content-Type: application/json' -d '{"phone":"13908080001","code":"394341"}' localhost:8080/api/auth/login
```

```text
{"type":"about:blank","title":"Bad Request","status":400,"detail":"验证码错误","instance":"/api/auth/login","code":"CODE_MISMATCH"}
{"token":"ovuHSIg9lQhaxceGtrpqCHL3MtZYlIn7rJmyItXwC3A","expiresInSeconds":1800,"user":{"id":9,"nickname":"用户_c4ii77","role":"USER","phone":"139****0001","realNameVerified":false}}
{"type":"about:blank","title":"Bad Request","status":400,"detail":"验证码已过期或未发送，请重新获取","instance":"/api/auth/login","code":"CODE_EXPIRED"}
```

第二次登录成功，第三次用的是同一个验证码，脚本已经把它删了，回 `CODE_EXPIRED`。[组件里看登录时 Lua 脚本删掉验证码、写进 token](#widget:08-login-flow?path=login&step=end)。和「环境准备」里一样，把 token 存进终端的变量 `TOKEN`，到 Redis 里看它存了什么、还有多久过期：

```bash
TOKEN=<上一步响应里的 token>
```

```bash
docker exec fairdrop-redis-master-1 redis-cli HGETALL "login:token:$TOKEN"
docker exec fairdrop-redis-master-1 redis-cli TTL "login:token:$TOKEN"
```

```text
role
USER
id
9
nickname
用户_c4ii77
1799
```

`HGETALL` 把 Hash 的字段和值一行一行交替打出来，字段的先后不固定。

试错上限换一个手机号试：发码以后连着输错 5 次，前 4 次回 `CODE_MISMATCH`，第 5 次回 `CODE_ATTEMPTS_EXCEEDED`，这时再输对也回 `CODE_EXPIRED`，验证码已经作废了：

```text
{"type":"about:blank","title":"Bad Request","status":400,"detail":"验证码错误","instance":"/api/auth/login","code":"CODE_MISMATCH"}
...
{"type":"about:blank","title":"Bad Request","status":400,"detail":"验证码错误次数过多，请重新获取","instance":"/api/auth/login","code":"CODE_ATTEMPTS_EXCEEDED"}
{"type":"about:blank","title":"Bad Request","status":400,"detail":"验证码已过期或未发送，请重新获取","instance":"/api/auth/login","code":"CODE_EXPIRED"}
```

最后验证上面那个问题：再换一个手机号发码，拿到验证码以后同时发 10 个登录请求，按响应里的 `code` 统计（`$CODE` 换成你拿到的验证码）：

```bash
seq 1 10 | xargs -P 10 -I{} curl -s -o /dev/null -w '%{http_code}\n' -X POST -H 'Content-Type: application/json' \
  -d "{\"phone\":\"13908080003\",\"code\":\"$CODE\"}" localhost:8080/api/auth/login | sort | uniq -c
```

```text
   1 200
   9 400
```

这条命令的写法「发售和款式的管理」里讲过。另一个手机号上又跑了一次，按响应体里的 `code` 数，是 9 个 `CODE_EXPIRED`、1 个拿到了 token。

### 2.9 第一层拦截器：认出带 token 的请求是谁

登录拿到了 token，接下来每个请求都要：从请求头里取出 token，去 Redis 查是谁，把这个用户交给后面的代码用。这件事每个接口都要做，不该写进每个 Controller 方法，Spring MVC 的**拦截器**（`HandlerInterceptor`）就是干这个的：它在 Controller 方法执行之前和之后各插一段代码，所有请求都经过它。

先写从请求头里取 token 的 `BearerToken.java`：

```java
/** 从 Authorization: Bearer &lt;token&gt; 里取出 token，格式不对就当没带。 */
final class BearerToken {

    private static final String PREFIX = "Bearer ";
    /** TokenStore 生成的是 32 字节随机数的 base64url（无填充），固定 43 个字符。 */
    private static final Pattern FORMAT = Pattern.compile("^[A-Za-z0-9_-]{43}$");

    private BearerToken() {
    }

    static Optional<String> from(HttpServletRequest request) {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header == null || !header.regionMatches(true, 0, PREFIX, 0, PREFIX.length())) {
            return Optional.empty();
        }
        String token = header.substring(PREFIX.length()).trim();
        return FORMAT.matcher(token).matches() ? Optional.of(token) : Optional.empty();
    }
}
```

`regionMatches(true, 0, PREFIX, 0, PREFIX.length())` 比较请求头开头的 7 个字符是不是 `Bearer `，第一个参数 `true` 表示不分大小写，`bearer ` 也认。取出 token 以后，先用正则检查是不是 43 个 base64url 字符，格式不对就当没带，不拿一个明显不对的字符串去查 Redis。

`TokenStore` 里加查 token 的方法：

```java
    /** 查 token 对应的用户；查到就把有效期续满。 */
    public Optional<LoginUser> findAndRefresh(String token) {
        String key = RedisKeys.loginToken(token);
        Map<Object, Object> hash = redis.opsForHash().entries(key);
        if (hash.isEmpty()) {
            return Optional.empty();
        }
        Optional<LoginUser> user = LoginUser.fromHash(hash);
        if (user.isPresent()) {
            // 如果这期间 token 刚被登出删除，EXPIRE 对不存在的 key 不起作用，不会把它“救活”
            redis.expire(key, ttl);
        }
        return user;
    }
```

`entries(key)` 对应 `HGETALL`，key 不存在时返回空的 `Map`。查到了，用 `EXPIRE` 把过期时间重新设成 30 分钟，这叫**续期**：token 的 30 分钟是从最后一次访问算起的，用户一直在用就一直不过期，30 分钟没有任何请求才过期。注释里说的情况：查到以后、`EXPIRE` 之前，用户正好在另一个请求里登出，key 被删了，`EXPIRE` 对不存在的 key 什么都不做，不会把它重新建出来。

查到的用户放在哪，后面的代码才拿得到？Controller、Service 的方法参数里都没有它。Tomcat 处理一个请求，从拦截器到 Controller 到 Service，一直在同一个线程上执行，可以把用户存在「当前线程」上。Java 的 `ThreadLocal` 就是这样一个变量：每个线程各有一份自己的值，线程 A 存进去的，线程 B 读不到。新建 `UserContext.java`：

```java
/**
 * 当前请求的登录用户，存在 ThreadLocal 里。
 *
 * <p>由 {@link TokenRefreshInterceptor} 在请求开始时放入、在 afterCompletion 里清掉。
 * Tomcat 的线程是复用的，不清理的话，下一个落在同一线程上的匿名请求会读到上一个人的身份。
 */
public final class UserContext {

    private static final ThreadLocal<LoginUser> CURRENT = new ThreadLocal<>();

    private UserContext() {
    }

    /** 当前登录用户，未登录时为 null。 */
    public static LoginUser get() {
        return CURRENT.get();
    }

    /** 当前登录用户，未登录时抛 401。 */
    public static LoginUser require() {
        LoginUser user = CURRENT.get();
        if (user == null) {
            throw BizException.unauthorized("请先登录");
        }
        return user;
    }

    static void set(LoginUser user) {
        CURRENT.set(user);
    }

    static void clear() {
        CURRENT.remove();
    }
}
```

`get` 和 `require` 是 `public` 的，任何包里的代码都能问「当前是谁」；`set` 和 `clear` 没写 `public`，只有 `auth` 包里的拦截器能改。

注释第二段说的是最容易出事的地方：Tomcat 用一个线程池处理请求，一个请求处理完，线程回到池里接下一个请求。`ThreadLocal` 里的值跟着线程走，请求结束时不清掉，同一个线程接的下一个请求读到的就是上一个人：

![一条从左到右的时间轴，上面一行是同一条 Tomcat 线程先后处理的两个请求，请求 1 带着用户 14 的 token，请求 2 没带 token；下面一行是 ThreadLocal 里的值，用户 14 从请求 1 开始一直留到请求 2，请求 2 那一段是红色的，标着读到的是用户 14。两个请求之间有一处蓝色的标记，写着本该在这里清掉。](../figures/08-threadlocal-leak.png)

*Tomcat 的线程是复用的；前一个请求放进 ThreadLocal 的用户没有清掉，同一条线程接的下一个请求没带 token，读到的还是上一个人。*

第一层拦截器 `TokenRefreshInterceptor.java`：

```java
/**
 * 第一层拦截器，拦所有请求，只做两件事，从不拦截：
 * <ol>
 *   <li>带了有效 token：把用户放进 {@link UserContext}，并把 token 有效期续满；</li>
 *   <li>请求结束（无论成功还是异常）：清掉 ThreadLocal。</li>
 * </ol>
 * 要不要登录由第二层 {@link LoginRequiredInterceptor} 判断。拆成两层是为了让公开接口也能续期：
 * 用户一直在逛公开页面时，token 不会因为「没访问需要登录的接口」而过期。
 *
 * <p>异步接口（返回 CompletableFuture，比如登记）要多处理一处：处理器一返回 future，请求线程就交还给 Tomcat，
 * 这时 Spring 不调用 afterCompletion，而是调用 {@link #afterConcurrentHandlingStarted}，所以那里也要清 ThreadLocal，
 * 否则这条线程接的下一个请求会带着上一个人的身份。结果出来后 Spring 会再分派一次（DispatcherType.ASYNC），
 * 那一次不再查 token：处理器不会再执行，登录态早在第一次分派时就判断过了。
 */
@Component
public class TokenRefreshInterceptor implements AsyncHandlerInterceptor {

    private final TokenStore tokenStore;

    public TokenRefreshInterceptor(TokenStore tokenStore) {
        this.tokenStore = tokenStore;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        // 防御：万一上一个请求没清干净，先清再放
        UserContext.clear();
        // ...
        BearerToken.from(request)
                .flatMap(tokenStore::findAndRefresh)
                .ifPresent(UserContext::set);
        return true;
    }

    // ...

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler,
                                Exception ex) {
        UserContext.clear();
    }
}
```

注释的第二段和两处 `// ...` 讲的是异步接口：方法返回 `CompletableFuture` 时，请求线程会提前交还给 Tomcat，要在另一个回调里也清一次。这一章的接口都是同步的，执行完方法才返回，这部分放到「登记洪峰与截止对账」一章，登记接口第一次返回 `CompletableFuture` 时再讲。`AsyncHandlerInterceptor` 是 `HandlerInterceptor` 的子接口，多出来的那个方法有默认实现，照上面这样不写它也能编译。注释里提到的 `afterConcurrentHandlingStarted` 就是那个方法。

两个方法：

- `preHandle` 在 Controller 方法之前执行。`BearerToken.from(request)` 得到一个 `Optional<String>`；`flatMap(tokenStore::findAndRefresh)` 有 token 就拿去查，查到得到 `Optional<LoginUser>`；`ifPresent(UserContext::set)` 查到了才放进 `UserContext`。中间任何一步是空的，后面都跳过。`tokenStore::findAndRefresh` 这种写法叫方法引用，「发售和款式的管理」里见过。最后返回 `true`，请求接着往下走，这一层从不拦人；
- `afterCompletion` 在整个请求处理完以后执行，Controller 抛了异常也会执行，在这里清掉 `ThreadLocal`。`preHandle` 开头也清一次，万一哪里漏了，至少不会把上一个人带进这个请求。

拦截器写好要注册。在 `com.fairdrop.config` 包下新建 `WebMvcConfig.java`：

```java
/**
 * 双拦截器：第 0 层续期 + 放 ThreadLocal，第 1 层判断要不要登录、要不要管理员。
 * 两层都拦 /**，不靠路径白名单决定谁不用登录，白名单由 @PublicApi 注解表达。
 */
@Configuration
public class WebMvcConfig implements WebMvcConfigurer {

    private final TokenRefreshInterceptor tokenRefreshInterceptor;
    private final LoginRequiredInterceptor loginRequiredInterceptor;

    public WebMvcConfig(TokenRefreshInterceptor tokenRefreshInterceptor,
                        LoginRequiredInterceptor loginRequiredInterceptor) {
        this.tokenRefreshInterceptor = tokenRefreshInterceptor;
        this.loginRequiredInterceptor = loginRequiredInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(tokenRefreshInterceptor).addPathPatterns("/**").order(0);
        registry.addInterceptor(loginRequiredInterceptor).addPathPatterns("/**")
                // /error 是框架转发错误用的，拦了会把 404/500 变成 401
                .excludePathPatterns("/error")
                .order(1);
    }
}
```

`WebMvcConfigurer` 是 Spring MVC 留的配置入口，重写 `addInterceptors` 就能注册拦截器。`addPathPatterns("/**")` 是拦所有路径，`order(0)` 是先后，数字小的先执行。第二个拦截器下一节写，现在先把构造方法里的 `loginRequiredInterceptor` 参数、字段和 `addInterceptors` 里的第二段去掉，只注册第一个。

最后写查看自己的接口，`user` 包里的 `UserController.java`：

```java
/** 当前登录用户。这里的接口都要登录（没有 @PublicApi）。 */
@RestController
@RequestMapping("/api/users/me")
public class UserController {

    private final UserService userService;

    public UserController(UserService userService) {
        this.userService = userService;
    }

    @GetMapping
    public MeView me() {
        return MeView.of(userService.require(UserContext.require().id()));
    }

    // ...
}
```

`// ...` 是绑定实名的接口，「实名和资格」一章写。`UserContext.require()` 拿到当前用户，没登录就抛 401。返回的信息从 `fd_user` 重新查，不用 token 里存的那份，因为昵称、实名这些信息可能在登录以后改过。

重启应用，带 token 和不带 token 各查一次，再不带 token 查一次管理端的发售列表：

```bash
curl -s -H "Authorization: Bearer $TOKEN" localhost:8080/api/users/me
curl -s localhost:8080/api/users/me
curl -s -o /dev/null -w '%{http_code}\n' 'localhost:8080/api/admin/drops?size=1'
```

```text
{"id":15,"nickname":"用户_pvcxz2","role":"USER","phone":"139****0015","realNameVerified":false}
{"type":"about:blank","title":"Unauthorized","status":401,"detail":"请先登录","instance":"/api/users/me","code":"UNAUTHENTICATED"}
200
```

重启以后不用重新登录：token 存在 Redis 里，不在应用的内存里。用一个实例签发的 token 去请求另一个刚启动的实例，也能查到是谁，这正是 2.1 节说的好处。上面的输出是另一个手机号登录的 15 号用户，你那里是自己登录的那个用户。不带 token 查自己回 401，这个 401 是 `UserContext.require()` 抛出来的。可是管理端的接口不带 token 照样回 200：第一层只认人，不拦人，要靠下一节的第二层拦下来。

续期也可以看到。一个 token 闲置 20 秒，剩余时间少了 20 秒左右；带着它访问一次发售列表，又回到 1800 秒：

```text
TTL before = 1779
TTL after 20s idle = 1758
GET /api/drops -> 200
TTL after public request = 1800
```

这几行是一段脚本打出来的：先用 `redis-cli TTL` 查一次，`sleep 20` 以后再查一次，带 token 请求 `/api/drops`，再查一次。[组件里看第一层拦截器怎么续期、放进和清掉 UserContext](#widget:08-login-flow?path=me&step=end)。

### 2.10 第二层拦截器：默认拒绝

第二层决定这个接口要不要登录、要不要管理员。先想清楚「哪些接口不用登录」怎么表达，有两种做法：

- 在拦截器里列一个白名单，写上不用登录的路径，比如 `/api/auth/**`、`/api/drops`，其余的都要登录；
- 每个接口自己声明：标了 `@PublicApi` 的不用登录，没标的都要登录。

第一种，新加一个公开接口时要记得去改白名单；更麻烦的是写宽了，比如图省事写了 `/api/**`，管理接口就对所有人开放了。第二种是**默认拒绝**：忘了标注解，最坏的结果是一个本该公开的接口要登录，用户马上会发现；不会出现本该保护的接口被放开。`@PublicApi` 的注释里说的就是这件事。

管理接口再多一条：`/api/admin` 下的接口一律要求管理员，标了 `@PublicApi` 也一样。判断「是不是管理接口」看的是路径，这里有个坑。同一个接口，URL 可以有好几种写法：

| 请求里的 URL | Spring 路由到哪 | `request.getRequestURI()` 拿到的 |
|---|---|---|
| `/api/admin/drops` | `AdminDropController.list` | `/api/admin/drops` |
| `/api;x=1/admin/drops` | `AdminDropController.list` | `/api;x=1/admin/drops` |
| `/api/%61dmin/drops` | `AdminDropController.list` | `/api/%61dmin/drops` |

第二行的分号后面是**路径参数**，Spring 匹配路由前把它去掉；第三行的 `%61` 是字母 `a` 的 URL 编码，Spring 匹配前先解码。所以三种写法都到了同一个管理接口。可是 `getRequestURI()` 返回的是请求里原样的路径，没有去掉分号、也没有解码，后两种都不以 `/api/admin` 开头。拿它判断，这两种写法就被当成了普通接口。要判断的是 Spring 规整过路径以后、实际匹配上的那个，下面的代码就是这么做的。

<callout kind="predict" title="把判断改成看原始 URL 的前缀，普通用户的 token 访问 /api;x=1/admin/drops，回什么">
- [ ] 403，这个请求还是到了管理接口
- [ ] 404，Spring 不认分号
- [x] 200，管理端的发售列表照常返回

回 200。在一个照这一章搭的工程里，把判断改成看 request.getRequestURI() 是不是以 /api/admin 开头，用普通用户的 token 请求 /api/admin/drops 回 403，请求 /api;x=1/admin/drops 回 200，返回了管理端的发售列表；/api/%61dmin/drops 也回 200。getRequestURI() 返回的是原样的路径，不以 /api/admin 开头。
</callout>

第二层拦截器 `LoginRequiredInterceptor.java`：

```java
/**
 * 第二层拦截器：判断这个接口要不要登录、要不要管理员。
 *
 * <ul>
 *   <li>默认要登录；只有标了 {@link PublicApi} 的接口放行。</li>
 *   <li>路由在 /api/admin 下的接口要求 ADMIN，不看 {@link PublicApi}。</li>
 * </ul>
 *
 * <p>判断「是不是管理接口」用的是 Spring 匹配上的路由模板（比如 /api/admin/drops），不是原始 URL。
 * 原始 URL 可以被写成 /api;x=1/admin/drops 这类形式，Spring 照样路由到管理接口，
 * 但字符串前缀判断会认为它不是 /api/admin 开头，从而被绕过。
 *
 * <p>异步接口的结果出来后，Spring 会再分派一次（DispatcherType.ASYNC）。那一次直接放行：
 * 是否登录、是否管理员已经在第一次分派时判断过，处理器也不会再执行。
 */
@Component
public class LoginRequiredInterceptor implements HandlerInterceptor {

    static final String ADMIN_ROUTE_PREFIX = "/api/admin";

    private final ObjectMapper objectMapper;

    public LoginRequiredInterceptor(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws IOException {
        // ...
        if (!(handler instanceof HandlerMethod method)) {
            // 本项目关了静态资源映射，这里只会是框架内部的处理器
            return true;
        }
        LoginUser user = UserContext.get();
        if (isAdminRoute(request)) {
            if (user == null) {
                return reject(response, HttpStatus.UNAUTHORIZED, ErrorCodes.UNAUTHENTICATED, "请先登录");
            }
            if (!user.isAdmin()) {
                return reject(response, HttpStatus.FORBIDDEN, ErrorCodes.FORBIDDEN, "需要管理员权限");
            }
            return true;
        }
        if (isPublic(method) || user != null) {
            return true;
        }
        return reject(response, HttpStatus.UNAUTHORIZED, ErrorCodes.UNAUTHENTICATED, "请先登录");
    }

    private static boolean isAdminRoute(HttpServletRequest request) {
        Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        if (pattern == null) {
            return false;
        }
        String p = pattern.toString();
        return p.equals(ADMIN_ROUTE_PREFIX) || p.startsWith(ADMIN_ROUTE_PREFIX + "/");
    }

    private static boolean isPublic(HandlerMethod method) {
        return method.hasMethodAnnotation(PublicApi.class)
                || method.getBeanType().isAnnotationPresent(PublicApi.class);
    }

    private boolean reject(HttpServletResponse response, HttpStatus status, String code, String detail)
            throws IOException {
        ProblemDetail body = GlobalExceptionHandler.problem(status, code, detail);
        response.setStatus(status.value());
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        objectMapper.writeValue(response.getOutputStream(), body);
        return false;
    }
}
```

注释最后一段和 `preHandle` 开头的 `// ...` 也是异步接口的事，和第一层一样留到「登记洪峰与截止对账」一章。

`preHandle` 的参数 `handler` 是这次请求要交给谁处理。普通的 Controller 方法，Spring 给的是 `HandlerMethod`，从它能拿到方法上和类上的注解。`handler instanceof HandlerMethod method` 是 Java 16 起的写法，判断类型的同时把它转成 `HandlerMethod` 放进变量 `method`。不是 `HandlerMethod` 的只有框架自己的处理器，直接放行。

接下来按顺序判断：

1. 是管理接口：没登录回 401，登录了不是管理员回 403，是管理员放行；
2. 不是管理接口：标了 `@PublicApi`，或者已经登录，放行；
3. 剩下的就是没登录又访问了要登录的接口，回 401。

`isAdminRoute` 不看原始 URL，看的是 `HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE` 这个请求属性。Spring 找到匹配的 Controller 方法以后，把匹配上的**路由模板**存在这里，比如 `/api/admin/drops`、`/api/admin/drops/{dropId}`，不管原始 URL 写成什么样，这里都是 Controller 上写的那个路径。判断用的是「等于 `/api/admin`」或者「以 `/api/admin/` 开头」，后面带斜杠，`/api/administrator` 这种路径不会被误判。

`isPublic` 先看方法上有没有 `@PublicApi`，再看方法所在的类上有没有，两处标一处就行。

`reject` 在拦截器里直接写响应。拦截器在 Controller 之外，抛 `BizException` 的话 `GlobalExceptionHandler` 也能处理，参考项目选择自己写：用「门店管理」里那个 `public static` 的 `problem` 拼出同样格式的响应体，设好状态码、编码和 `Content-Type`，用 Spring 配好的 `ObjectMapper` 把它写成 JSON，返回 `false` 表示请求到此为止，不再往下走。这样写出来的响应没有 `instance` 字段，因为 `instance` 是 Spring 处理异常时按请求路径填的。

回到 `WebMvcConfig`，把上一节去掉的第二个拦截器加回来，就是上一节贴的完整写法。第二段注册多了一个 `excludePathPatterns("/error")`：请求的路径不存在、或者处理时出了没接住的异常，Spring Boot 会把请求转给 `/error` 生成错误响应，这次转发也要过拦截器。`/error` 上没有 `@PublicApi`，拦下来的话，没登录的人访问一个不存在的路径，回的会是 401，看不出是路径写错了。

加上第二层以后，前两章写的公开接口也要登录了，要把它们标上 `@PublicApi`：

- 「门店管理」里 `StoreController` 的 `list()`；
- 「发售和款式的管理」里 `DropController` 的 `list()`；
- 从参考项目把 `src/main/java/com/fairdrop/skin/SkinController.java` 复制过来，它是 `GET /api/skin`，返回当前外壳，前端按它选文案和主题，方法上已经标好了 `@PublicApi`。「发售和款式的管理」复制 `skin` 包时没复制它，就是因为它用到这个注解。

标的方法都一样，在 `@GetMapping` 上面加一行，以门店为例：

```java
    /** 启用的门店，公开。 */
    @PublicApi
    @GetMapping
    public List<StoreView> list() {
        return storeService.listEnabled();
    }
```

重启以后，不带 token 访问这几个接口：

```text
/api/drops -> 200
/api/stores -> 200
/api/skin -> 200
/api/users/me -> 401
/api/admin/drops -> 401
```

用普通用户的 token 访问管理接口，正常写法和带分号的写法都回 403：

```bash
curl -s -H "Authorization: Bearer $TOKEN" localhost:8080/api/admin/drops
curl -s -H "Authorization: Bearer $TOKEN" 'localhost:8080/api;x=1/admin/drops'
```

```text
{"type":"about:blank","title":"Forbidden","status":403,"detail":"需要管理员权限","code":"FORBIDDEN"}
{"type":"about:blank","title":"Forbidden","status":403,"detail":"需要管理员权限","code":"FORBIDDEN"}
```

[组件里看带分号的管理接口请求怎么被路由模板拦下](#widget:08-login-flow?path=admin&step=end)。把 `admin` 里的 `a` 写成 `%61` 也一样回 403，Spring 路由时先解码。

<callout kind="question" title="第一层为什么不顺手把没登录的请求拦掉，要拆成两层？">
第一层要拦所有请求，包括公开接口，因为续期要在每个带 token 的请求上做。用户打开 App 以后一直在看发售列表、门店列表这些公开页面，如果只有访问要登录的接口时才续期，30 分钟以后 token 就过期了，用户再点登记，被要求重新登录。

拆开以后，第一层只管认人和续期，对所有请求都一样；第二层只管放不放行，规则都在一处。第一层查 Redis 出了问题，也不会因为它顺带做了权限判断而误放一个请求。
</callout>

### 2.11 登出和管理员

登出就是删掉 Redis 里的 token。`TokenStore` 里加：

```java
    /** 吊销 token（登出）。删除后同一个 token 立即失效。 */
    public void revoke(String token) {
        redis.delete(RedisKeys.loginToken(token));
    }
```

`AuthService` 里加：

```java
    public void logout(String token) {
        tokenStore.revoke(token);
    }
```

`AuthController` 里加：

```java
    /** 登出：删掉 Redis 里的 token，之后再用这个 token 访问一律 401。 */
    @PostMapping("/logout")
    public void logout(HttpServletRequest request) {
        BearerToken.from(request).ifPresent(authService::logout);
    }
```

登出接口没有 `@PublicApi`，要带着有效的 token 才能调。方法返回 `void`，成功时回 200，响应体是空的。很多教程里的登出只让前端扔掉 token，服务端什么都不做，token 被别人拿到的话，在过期之前还能一直用。这里删掉了 Redis 里的 key，同一个 token 马上就不能用了：

```bash
curl -s -i -X POST -H "Authorization: Bearer $TOKEN" localhost:8080/api/auth/logout | head -1
curl -s -H "Authorization: Bearer $TOKEN" localhost:8080/api/users/me
docker exec fairdrop-redis-master-1 redis-cli EXISTS "login:token:$TOKEN"
```

```text
HTTP/1.1 200 
{"type":"about:blank","title":"Unauthorized","status":401,"detail":"请先登录","code":"UNAUTHENTICATED"}
0
```

`EXISTS` 返回 0，key 已经没了。[组件里看登出以后同一个 token 回 401](#widget:08-login-flow?path=logout&step=end)。

管理接口要管理员，管理员从哪来？这个项目没有「设置管理员」的接口，管理员在库里直接改。参考项目在 dev 环境启动时会补一个手机号 13800000000 的管理员，「环境准备」里用它登录过。你的工程连的是同一个库，这一行还在，用这个手机号登录拿到的就是管理员的 token。下面换一个自己登录过的手机号，到库里把它的角色改成 `ADMIN`，看看改了角色以后什么时候生效：

```bash
docker exec fairdrop-mysql-1 mysql -ufairdrop -pfairdrop --default-character-set=utf8mb4 fairdrop -e "UPDATE fd_user SET role = 'ADMIN' WHERE phone = '13908080004'"
```

改完马上用这个手机号原来的 token 访问管理接口，回的还是 403；可是查看自己，角色已经是 `ADMIN` 了：

```text
{"type":"about:blank","title":"Forbidden","status":403,"detail":"需要管理员权限","code":"FORBIDDEN"}
{"id":12,"nickname":"用户_sp4bze","role":"ADMIN","phone":"139****0004","realNameVerified":false}
```

查看自己是从 `fd_user` 查的，拦截器判断管理员用的是 token 里存的角色，那是登录时写进 Redis 的，还是 `USER`。`LoginUser` 的注释里写了：改角色要重新登录才生效。等过了 60 秒的冷却，重新发码登录，新 token 里的角色是 `ADMIN`，管理接口回 200。前两章管理端的命令，从现在起都要带上 `-H "Authorization: Bearer $ADMIN"`，`$ADMIN` 是管理员的 token。

## 三、跑起来验证

把这一章的接口从头走一遍。命令里的手机号是 `1390808` 开头的示例号，作者的库里原来已经有 8 个用户，所以第一个新用户是 9 号；你那里的 id、验证码、token 都会不同，后面的命令按你拿到的改。同一个手机号 60 秒内只能发一次码，下面换着用几个手机号。

1. Redis 起着：`docker exec fairdrop-redis-master-1 redis-cli PING` 回 `PONG`，见 2.2 节。

2. 不带 token 访问公开接口回 200，访问查看自己和管理接口回 401，见 2.10 节。

3. 给 `13908080001` 发码回 200，带着验证码；60 秒内再发回 429，`Retry-After` 是剩下的秒数；Redis 里冷却 key 还剩 60 秒、验证码 key 还剩 300 秒，见 2.7 节。

4. 输错一次回 `CODE_MISMATCH`，这时试错计数是 1，过期时间和验证码一样是 300 秒：

   ```bash
   docker exec fairdrop-redis-master-1 redis-cli GET 'login:code-attempts:{13908080001}'
   docker exec fairdrop-redis-master-1 redis-cli TTL 'login:code-attempts:{13908080001}'
   ```

   ```text
   1
   300
   ```

5. 输对回 200 和 token，用户是新注册的 9 号；同一个验证码再登录回 `CODE_EXPIRED`；Redis 里验证码和试错计数都删掉了，`EXISTS` 两个都是 0。token 的 Hash 里存着 `id`、`nickname`、`role`，过期时间 1799 秒。见 2.8 节。

6. 换 `13908080002`，连输错 5 次，第 5 次回 `CODE_ATTEMPTS_EXCEEDED`，再输对回 `CODE_EXPIRED`，见 2.8 节。这个手机号一次都没登录成功，库里没有它。

7. 换 `13908080003`，10 个登录请求同时带同一个验证码，1 个 200、9 个 400，见 2.8 节。

8. 带 token 查看自己回 200；请求头里漏了 `Bearer `，只写 token，回 401（见 4.1）。token 闲置 20 秒以后访问一次公开接口，剩余时间回到 1800 秒，见 2.9 节。

9. 普通用户的 token 访问 `/api/admin/drops` 和 `/api;x=1/admin/drops` 都回 403，见 2.10 节。

10. 把 `13908080004` 改成管理员，旧 token 访问管理接口还是 403，重新登录拿到新 token 以后回 200：

    ```bash
    curl -s -H "Authorization: Bearer $ADMIN" 'localhost:8080/api/admin/drops?size=1'
    ```

    ```text
    {"items":[{"id":10,"title":"【07】读者工程自检（示例）","skin":"trendy-toy","status":"CANCELLED","phase":"UNAVAILABLE",...}],"total":9,"page":1,"size":1}
    ```

11. 登出回 200，再用这个 token 回 401，Redis 里的 key 没了；不带 token 调登出也回 401，见 2.11 节。

想拿参考项目对照：参考项目的 `src/test/java/com/fairdrop/auth/` 下，`AuthFlowIntegrationTest` 测发码、登录、试错和登出，`AdminAccessIntegrationTest` 测管理接口的 401、403 和带分号的路径，`TokenRefreshInterceptorTest` 测第一层拦截器清 `ThreadLocal`。

## 四、常见错误

### 4.1 带了 token 还是 401

```bash
curl -s -H "Authorization: $TOKEN" localhost:8080/api/users/me
```

```text
{"type":"about:blank","title":"Unauthorized","status":401,"detail":"请先登录","code":"UNAUTHENTICATED"}
```

请求头要写成 `Authorization: Bearer <token>`，`Bearer` 和 token 之间一个空格。`BearerToken` 看到开头不是 `Bearer `，或者 token 不是 43 个 base64url 字符，就当成没带。从 JSON 里复制 token 时连引号一起复制了，也是这个结果。确认写法没错还是 401 的话，用 `redis-cli EXISTS 'login:token:<token>'` 看这个 token 还在不在：30 分钟没用过已经过期了，或者登出过。

### 4.2 改成管理员了还是 403

见 2.11 节：角色是登录时写进 token 的，改了库要重新登录。反过来，把一个管理员降成普通用户，这个用户手上的旧 token 在过期或者登出之前还是管理员。参考项目接受这一点：token 不活动 30 分钟就过期。要马上生效，就得在改角色时把这个用户的 token 都删掉，那要另外记下每个用户有哪些 token，这个项目没有做。

### 4.3 没带 token 的请求查到了别人

查看自己的接口，没带 token，回的却是另一个用户的信息。在一个照这一章搭的工程里，把 `TokenRefreshInterceptor` 里两处 `UserContext.clear()` 都去掉，再把 Tomcat 的线程数设成 1（`--server.tomcat.threads.max=1`），让前后两个请求一定落在同一个线程上，先带着 14 号用户的 token 请求一次，再不带 token 请求一次：

```text
{"id":14,"nickname":"用户_uhw3n2","role":"USER","phone":"139****0014","realNameVerified":false}
{"id":14,"nickname":"用户_uhw3n2","role":"USER","phone":"139****0014","realNameVerified":false}
```

第二个请求没带 token，读到的是第一个请求留在 `ThreadLocal` 里的 14 号。线程多的时候不是每次都能碰上，测试时不容易发现，上线以后偶尔有用户看到别人的信息。`afterCompletion` 里的 `clear()` 不能省，`preHandle` 开头那一次是第二道保险。

### 4.4 测试环境发码回 503

```text
{"type":"about:blank","title":"Service Unavailable","status":503,"detail":"短信服务未配置，暂时无法发送验证码","instance":"/api/auth/code","code":"SMS_NOT_CONFIGURED"}
```

不是 dev profile 时，生效的是 `unconfiguredSmsGateway`，见 2.6 节。这是故意的：没有接短信服务就不让发码，免得在测试、生产环境把验证码放进响应。这时 Redis 里也没有留下冷却 key 和验证码，`sendCode` 在发送失败时删掉了，修好以后可以马上重发。本地开发确认启动时带着 dev profile，日志里有 `dev 短信通道` 那一行；别的环境要接真的短信服务，写一个 `SmsGateway` 的实现。

### 4.5 公开接口回 401

加上第二层拦截器以后，门店列表、发售列表不带 token 回 401，响应和 4.1 的一样。默认拒绝就是这样，忘了标 `@PublicApi` 的接口都要登录。按 2.10 节的列表补上注解。以后每写一个不用登录的接口，都要记得标。

## 五、面试会怎么问

**问：登录状态为什么放 Redis，不用 Session？**

应用要部署好几台实例，Session 默认存在实例自己的内存里，请求被负载均衡分到另一台就找不到了。放进 Redis，每台实例拿 token 去同一个 Redis 查，分到哪台都一样，实例重启了登录状态也还在。token 是 32 字节的 `SecureRandom` 随机数，Base64 以后 43 个字符，在 Redis 里对应一个 Hash，存用户 id、昵称、角色，30 分钟过期，每次访问续满。签发时 `HSET` 和 `EXPIRE` 放在一个 `MULTI` 里，不会留下没有过期时间的 token。登出直接删掉这个 key，token 马上失效。

**问：短信验证码怎么防刷、怎么防猜？**

防刷是同一个手机号 60 秒只能发一次：`SET key 1 NX EX 60`，判断和记录是一条命令，并发的发码请求只有一个能过，被挡下的回 429 和 `Retry-After`。防猜是试错上限：6 位数字只有 100 万种，同一个验证码错满 5 次就作废，要重新发码。校验用一个 Lua 脚本，`GET`、比较、`DEL` 或者 `INCR` 在 Redis 里一次做完。我拿同一个正确的验证码同时发 10 个登录请求，跑了两次，都是只有 1 个成功，另外 9 个回验证码已失效。如果拆成 `GET` 和 `DEL` 两条命令，两个请求可能都在对方删除之前读到验证码。验证码也不能打进日志，看得到日志的人就能登录别人的账号。

**问：ThreadLocal 用完为什么一定要 remove？**

Tomcat 用线程池，线程处理完一个请求会接着处理下一个，`ThreadLocal` 里的值跟着线程留下来。不清掉，下一个落在这个线程上的请求没带 token，也会读到上一个人。我在一个故意去掉 `clear()`、只有一个线程的工程里试过，第二个匿名请求查看自己，返回的就是前一个用户。项目里在拦截器的 `afterCompletion` 里清，它在请求结束时一定执行，Controller 抛了异常也执行；`preHandle` 开头也清一次做保险。

**问：管理接口的权限怎么判断？为什么不直接看 URL 是不是 /api/admin 开头？**

所有接口默认要登录，标了 `@PublicApi` 的才放行；`/api/admin` 下的一律要管理员，标了注解也不例外。判断是不是管理接口，看的是 Spring 匹配上的路由模板 `BEST_MATCHING_PATTERN_ATTRIBUTE`。原始 URL 可以写成 `/api;x=1/admin/drops`，Spring 去掉分号参数以后照样路由到管理接口，可是字符串前缀判断以为它不是管理接口。我把判断改成 `getRequestURI().startsWith` 试过，普通用户用这个路径拿到了管理端的列表，回 200；换回路由模板以后回 403。

**问：把一个用户改成管理员，这个用户什么时候能用管理接口？**

要重新登录。角色是登录时写进 Redis 的 token 里的，拦截器每次从 token 里读角色，不查库，所以改了库以后旧 token 还是普通用户。反过来降权也一样，旧 token 在过期或登出之前还是管理员。这个项目接受这一点，因为 token 不活动 30 分钟就过期；要立即生效，得在改角色时删掉这个用户的所有 token。

下一章：[实名和资格](09-real-name.md)
