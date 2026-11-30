# 实名和资格

<callout kind="info" title="前置知识">
[短信验证码登录](08-login.md)，手上的工程能登录，`UserContext.require()` 能拿到当前用户；「架构设计」，知道外壳和三个扩展点是什么。
</callout>

<callout kind="abstract" title="这一章做什么">
写绑定实名和资格检查两个接口。证件号先查格式和校验位，再用 HMAC 算成哈希存进 `fd_user`，库里没有证件号的明文；`real_name_hash` 上的唯一索引保证一个证件只绑一个账号，带 `real_name_hash IS NULL` 的条件 UPDATE 保证一个账号只实名一次。资格检查第一次用上外壳的扩展点：潮玩外壳的规则是要先实名。

读完你应该能：说清楚证件号为什么不能存明文、也不能存普通 SHA-256；把 HMAC 的密钥放在环境变量里，说清楚它为什么不能进代码仓库、为什么不能随便换；用唯一索引和条件 UPDATE 挡住并发绑定；让证件号不出现在响应、日志和错误信息里；按配置的外壳选出资格规则。
</callout>

## 一、这一章要做出什么

潮玩发售要求实名，一个证件只能对应一个账号，这样一个人注册再多手机号，也只有一个账号能登记。这一章写两个接口：

| 方法 | 路径 | 做什么 | 要登录吗 |
|---|---|---|---|
| POST | `/api/users/me/real-name` | 给当前账号绑定实名：姓名和 18 位身份证号 | 要 |
| GET | `/api/drops/{dropId}/eligibility` | 我能不能登记这场发售 | 要 |

没实名时问资格，回的是不能登记和原因；实名以后再问，就能登记了：

```bash
curl -s -H "Authorization: Bearer $TOKEN" localhost:8080/api/drops/1/eligibility
curl -s -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"realName":"张三","idNumber":"110105200009090014"}' localhost:8080/api/users/me/real-name
curl -s -H "Authorization: Bearer $TOKEN" localhost:8080/api/drops/1/eligibility
```

```text
{"dropId":1,"skin":"trendy-toy","eligible":false,"reasonCode":"REAL_NAME_REQUIRED","message":"潮玩发售需要先完成实名认证"}
{"id":20,"nickname":"用户_vg6fm8","role":"USER","phone":"139****0001","realNameVerified":true}
{"dropId":1,"skin":"trendy-toy","eligible":true}
```

1 号发售是「环境准备」里参考项目建的那场登记中的潮玩发售。实名接口的响应里只有 `realNameVerified`，没有姓名和证件号。库里也只存证件号的哈希：

```text
id	phone	real_name_hash	real_name_verified_at
20	13909090001	ecb3bda02ed9f9a4cf0ce5636808d072d6ef5b784c06abedb60470343bf753bf	2026-11-29 14:11:24.954
```

出错的情况：

| 情况 | 状态码和 `code` |
|---|---|
| 姓名或证件号为空、超过 32 个字符 | 400 `INVALID_REQUEST` |
| 证件号不是 18 位，或者校验位对不上 | 400 `ID_NUMBER_INVALID` |
| 这个账号已经实名过，又来绑 | 409 `REAL_NAME_ALREADY_VERIFIED` |
| 这个证件已经绑在别的账号上 | 409 `ID_NUMBER_ALREADY_BOUND` |
| 发售不存在、是草稿、已取消，或者不是当前外壳的 | 404 `DROP_NOT_FOUND` |
| 没登录 | 401 `UNAUTHENTICATED` |

另外，没有配 HMAC 的密钥，应用直接起不来。

## 二、一步步写

### 2.1 证件号的格式和校验位

18 位居民身份证号的结构是国家标准 GB 11643 定的：前 6 位是地区码，接着 8 位是出生日期，再 3 位是顺序码，最后 1 位是校验位。校验位由前 17 位算出来，可能是 0 到 9，也可能是 `X`（代表 10）。

在 `com.fairdrop.user` 包下新建 `ChineseIdNumber.java`：

```java
public final class ChineseIdNumber {

    private static final Pattern FORMAT = Pattern.compile("^\\d{17}[\\dX]$");
    private static final int[] WEIGHTS = {7, 9, 10, 5, 8, 4, 2, 1, 6, 3, 7, 9, 10, 5, 8, 4, 2};
    private static final char[] CHECK_CHARS = {'1', '0', 'X', '9', '8', '7', '6', '5', '4', '3', '2'};

    private ChineseIdNumber() {
    }

    /** 规范化（去空白、x 转大写）并校验；不合法返回 empty。 */
    public static Optional<String> normalize(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        String s = raw.strip().toUpperCase(Locale.ROOT);
        if (!FORMAT.matcher(s).matches() || s.charAt(17) != checkChar(s)) {
            return Optional.empty();
        }
        return Optional.of(s);
    }

    /** 按前 17 位算校验位。 */
    public static char checkChar(String first17) {
        int sum = 0;
        for (int i = 0; i < 17; i++) {
            sum += (first17.charAt(i) - '0') * WEIGHTS[i];
        }
        return CHECK_CHARS[sum % 11];
    }
}
```

`final` 加上 `private` 的构造方法，这个类不能被继承、也不能 new，只用它的两个静态方法，和「短信验证码登录」的 `RedisKeys` 一样。

`normalize` 先规整再检查：`strip()` 去掉前后的空白，`toUpperCase(Locale.ROOT)` 把小写的 `x` 变成 `X`。`Locale.ROOT` 表示不按任何语言的规则转大小写，有些语言环境里字母的大小写规则和英文不一样，写上它结果才固定。规整完要满足两条：正则 `^\d{17}[\dX]$` 是前 17 位数字、最后一位是数字或 `X`；最后一位等于按前 17 位算出来的校验位。两条都满足，返回规整后的号码；有一条不满足，返回空的 `Optional`。

`checkChar` 就是标准里的算法：前 17 位每一位乘上 `WEIGHTS` 里对应的权重，加起来除以 11 取余数，余数是几，就取 `CHECK_CHARS` 的第几个字符。`first17.charAt(i) - '0'` 把字符 `'7'` 变成数字 7，因为数字字符的编码是连着排的。拿 `11010520000909001` 算一遍：17 个乘积加起来是 173，173 除以 11 余 8，`CHECK_CHARS[8]` 是 `'4'`，完整的号码是 `110105200009090014`。

校验位能挡住手误：输错一位数字，或者把相邻两位写反，校验位一定对不上。我拿上面这个号码把所有改一位的写法（163 种）和相邻两位对调的写法（12 种）都试了一遍，一个都过不了；再随机生成 2000 个合法号码做同样的检查，也没有漏的。可它挡不住编造：随便写 17 位数字，照这个算法算出最后一位，就是一个能通过的号码。真要确认是本人，得把姓名和证件号一起送到第三方的实名核验服务，参考项目没有接，「环境准备」里也说过，校验位对得上的号码都能绑。

### 2.2 证件号存成什么

证件号要存下来，才能判断「这个证件是不是已经绑过别的账号」。直接存明文不行：数据库被人拿走（备份泄露、权限没管好、SQL 注入），所有用户的证件号就一起泄露了。

存哈希呢？哈希函数，比如 SHA-256，把任意内容算成一串固定长度的值，同样的输入一定得到同样的输出，从输出反推不出输入。库里存 `SHA-256(证件号)`，判断重复时比哈希就行。问题出在证件号的取法太少：地区码是几千个里的一个，出生日期是几万天里的一天，顺序码 1000 个。拿到数据库的人不用反推，把可能的号码一个个算一遍 SHA-256，和库里的对上，就知道是哪个号码了。

我在一台 Apple M1 Pro 上用 JDK 21 的 `MessageDigest` 单线程试了一下，连拼号码、算校验位在内，每秒能算大约 250 万个 SHA-256。一个地区码下 100 年的所有号码大约 3650 万个，一个线程 14 秒左右算完；如果还知道这个人的出生日期和地区，只剩 1000 个候选，全部算完 1 毫秒左右。

所以要用 **HMAC**：带密钥的哈希。HMAC-SHA256 的输入多了一个密钥，同一个证件号，密钥不同，算出来的完全不同。密钥只放在服务端，拿到数据库的人没有它，就没法把候选号码算一遍去对：

![左右两半。左边是普通 SHA-256：候选证件号逐个算 SHA-256，红色箭头指到库里的哈希，标着对上了、单线程约 14 秒；右边是 HMAC：同样的候选证件号进 HMAC，HMAC 还要一个只在服务端的密钥，拿到数据库的人没有它，灰色虚线箭头标着算不出来。](../figures/09-hash-vs-hmac.png)

*证件号的取法不多，存普通 SHA-256 的话，拿到数据库的人可以把候选号码逐个算一遍对上；存 HMAC，没有服务端的密钥就算不出来。*

同一个证件号、同一个密钥，HMAC 永远是同一个值，所以判断重复照样可以比哈希：`real_name_hash` 上建唯一索引，同一个证件第二次插进来就会撞上。

### 2.3 用 HMAC 算哈希

新建 `RealNameHasher.java`：

```java
/**
 * 把证件号变成可以落库的哈希：HMAC-SHA256(服务端密钥, 规范化证件号)。
 *
 * <p>为什么不用普通 SHA-256：身份证号的取值空间很小（地区码 × 出生日期 × 顺序码），
 * 库被拖走后，不带密钥的哈希可以被逐个枚举还原。HMAC 的密钥只在服务端配置里，不进数据库。
 *
 * <p>同一个证件号永远得到同一个哈希，所以 fd_user.real_name_hash 上的唯一索引能保证一证一号。
 * 代价是密钥不能随便换：换了之后旧哈希全部对不上，需要另做迁移。
 */
@Component
public class RealNameHasher {

    private static final String ALGORITHM = "HmacSHA256";
    private static final int MIN_PEPPER_LENGTH = 32;
    /** 域分隔前缀：以后如果还要哈希别的证件类型，不同类型的同一串数字不会撞在一起。 */
    private static final String DOMAIN = "cn-resident-id:";

    private final SecretKeySpec key;

    public RealNameHasher(FairdropProperties properties) {
        String pepper = properties.realName().pepper();
        if (pepper == null || pepper.length() < MIN_PEPPER_LENGTH) {
            throw new IllegalStateException(
                    "fairdrop.real-name.pepper 未配置或太短（至少 " + MIN_PEPPER_LENGTH + " 个字符），"
                            + "请设置环境变量 FAIRDROP_REAL_NAME_PEPPER");
        }
        this.key = new SecretKeySpec(pepper.getBytes(StandardCharsets.UTF_8), ALGORITHM);
    }

    /** @param normalizedIdNumber 已经过 {@link ChineseIdNumber#normalize} 的证件号 */
    public String hash(String normalizedIdNumber) {
        try {
            // Mac 不是线程安全的，每次新建；HMAC 很便宜
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(key);
            byte[] digest = mac.doFinal((DOMAIN + normalizedIdNumber).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC 计算失败", e);
        }
    }
}
```

密钥在配置里叫 `pepper`（胡椒）。密码学里给哈希加的随机值有两种叫法：每条记录各不相同、和记录存在一起的叫 salt（盐）；所有记录共用、不和数据存在一起的叫 pepper。这里要的是后一种：每条记录各用一个盐的话，同一个证件号就算出不同的哈希，没法用唯一索引查重了。

构造方法：

- `properties.realName().pepper()` 从 `FairdropProperties` 读密钥，就是 `application.yml` 里 `fairdrop.real-name.pepper` 那一行，下一节讲它怎么配；
- 密钥是 `null` 或者不到 32 个字符，直接抛异常。`RealNameHasher` 是 Spring 启动时创建的 Bean，构造方法抛异常，应用就起不来。没配密钥的应用跑起来以后，第一个实名请求才报错，或者用一个很短的密钥一直跑下去，都比启动失败更麻烦；
- `SecretKeySpec` 把密钥的字节包装成 Java 加密库要的密钥对象，第二个参数说它给哪种算法用。

`hash` 方法：

- `Mac` 是 Java 自带的消息认证码类，`Mac.getInstance("HmacSHA256")` 拿到 HMAC-SHA256 的实现，`init(key)` 放进密钥，`doFinal(...)` 算出结果，是 32 个字节；
- 注释说 `Mac` 对象不是线程安全的，多个请求线程同时用一个会算错，所以每次新建一个；
- 算 HMAC 时，证件号前面加上了 `cn-resident-id:`。注释说了原因：以后要是还存护照号之类的别的证件，同一串字符在不同证件类型下也不会算出同一个哈希；
- `HexFormat.of().formatHex(digest)` 把 32 个字节写成 64 个十六进制字符，`fd_user` 里 `real_name_hash` 的类型正好是 `CHAR(64)`；
- `GeneralSecurityException` 是加密库的受检异常，比如运行环境不支持这个算法。这种情况代码改不了什么，包成 `IllegalStateException` 抛出去。

### 2.4 密钥怎么配

`application.yml` 里这一行「发售和款式的管理」已经照抄进来了：

```yaml
fairdrop:
  # ...
  real-name:
    pepper: ${FAIRDROP_REAL_NAME_PEPPER:}
```

`${FAIRDROP_REAL_NAME_PEPPER:}` 是读环境变量 `FAIRDROP_REAL_NAME_PEPPER`，冒号后面是没设置时的默认值，这里是空的。加上 `RealNameHasher` 以后，不设这个环境变量启动，应用起不来，日志最后几行里有：

```text
Caused by: java.lang.IllegalStateException: fairdrop.real-name.pepper 未配置或太短（至少 32 个字符），请设置环境变量 FAIRDROP_REAL_NAME_PEPPER
```

密钥要用一串足够长的随机字符，自己生成：

```bash
openssl rand -base64 48
```

`openssl rand 48` 生成 48 个随机字节，`-base64` 把它们写成 64 个字符的 Base64 字符串，每次运行都不一样。生成一次，然后一直用这一个。启动应用之前设好环境变量：

```bash
export FAIRDROP_REAL_NAME_PEPPER='<上面生成的那一串>'
mvn spring-boot:run
```

`export` 只对当前这个终端有效。为了以后每次都是同一个值，把 `export` 这一行加进你的 shell 启动文件（macOS 默认的 zsh 是 `~/.zshrc`），新开的终端就都带着它；在 IntelliJ IDEA 里启动的话，在运行配置的 Environment variables 里填同样的值。这个值不要写进工程里的任何文件。

为什么不能写进代码仓库？HMAC 能挡住枚举，靠的是拿到数据库的人没有密钥。代码仓库给多少人看过：团队里的每个开发、CI、外包、换下来没清空的笔记本电脑，而且一旦提交过，以后删掉了也一直留在 git 历史里。密钥在仓库里，拿到数据库的人只要也看得到代码，就能像对付普通 SHA-256 一样把证件号算出来。密钥和数据库要放在两个地方，丢了其中一个还不够。上线时，密钥由部署平台或者专门的密钥管理服务，在启动时作为环境变量交给应用。

参考项目为了克隆下来就能跑，在 `application-dev.yml` 里写了一个只给本机开发用的值，和同一个文件里的数据库密码 `fairdrop` 一样，只配本机的假数据。你的工程不照抄它，本机也从环境变量读，仓库里从一开始就没有密钥。

密钥还有一个要求：不能随便换。哈希是用密钥算的，换了密钥，同一个证件号算出来的就是另一个值，库里已有的哈希全部对不上，唯一索引也就挡不住重复了。库里又没有证件号的明文，没法用新密钥重算。真到了要换的时候（比如密钥泄露了），只能另外做迁移，比如让用户重新提交一次证件号。参考项目没有做这个迁移。

<callout kind="predict" title="「环境准备」里在参考项目上绑过的证件号，在你的工程里给另一个账号再绑一次，回什么">
- [ ] 409 ID_NUMBER_ALREADY_BOUND，两个工程连的是同一个库
- [x] 200，绑定成功
- [ ] 400 ID_NUMBER_INVALID

回 200。我在参考项目上给一个账号绑了 110105200009090065，再在照这一章搭的工程里，给另一个账号绑同一个号码，回 200，两个账号都实名了。两个工程连的是同一个 MySQL，可参考项目用的是它 application-dev.yml 里的密钥，你的工程用的是自己生成的，同一个证件号算出两个不同的哈希，唯一索引看到的是两个不同的值。
</callout>

### 2.5 绑定实名：一证一号、一号一证

绑定实名要保证两件事：一个证件只能绑一个账号（一证一号），一个账号只能实名一次、实名以后不能换证件（一号一证）。`UserService` 里加上绑定的方法。「短信验证码登录」里让你先去掉的 `RealNameHasher`，现在加回构造方法：

```java
    public UserService(UserMapper userMapper, RealNameHasher realNameHasher, Clock clock) {
        this.userMapper = userMapper;
        this.realNameHasher = realNameHasher;
        this.clock = clock;
    }
```

```java
    public void bindRealName(long userId, String idNumber) {
        String normalized = ChineseIdNumber.normalize(idNumber)
                .orElseThrow(() -> BizException.badRequest("ID_NUMBER_INVALID", "证件号格式或校验位不正确"));
        String hash = realNameHasher.hash(normalized);
        int updated;
        try {
            // 条件里带 real_name_hash IS NULL：并发绑定时只有一次能成功，已实名的账号不会被覆盖
            updated = userMapper.update(null, new LambdaUpdateWrapper<User>()
                    .set(User::getRealNameHash, hash)
                    .set(User::getRealNameVerifiedAt, LocalDateTime.now(clock))
                    .eq(User::getId, userId)
                    .isNull(User::getRealNameHash));
        } catch (DuplicateKeyException e) {
            throw BizException.conflict("ID_NUMBER_ALREADY_BOUND", "该证件已绑定其他账号");
        }
        if (updated == 0) {
            throw BizException.conflict("REAL_NAME_ALREADY_VERIFIED", "当前账号已完成实名，不能更换");
        }
    }
```

一步步看：

1. `normalize` 规整并检查证件号，不合法时 `orElseThrow` 抛 400。提示里没有把用户填的号码写进去，后面再说为什么；
2. 用 HMAC 算出哈希。从这里往下，代码里只有哈希，证件号的明文用完就不再出现；
3. 一条 UPDATE 写进哈希和实名时间。`LambdaUpdateWrapper` 是 MyBatis-Plus 拼 UPDATE 用的，`set` 是要改的列，`eq` 和 `isNull` 是 WHERE 条件。`userMapper.update(null, wrapper)` 的第一个参数传 `null`，表示要改的列全在 wrapper 里，返回值是改了几行。实名时间用 `LocalDateTime.now(clock)`，`clock` 是「发售和款式的管理」里配的那个 `Clock`。

拼出来的 SQL，打开这个包的 DEBUG 日志就能看到：

```bash
mvn spring-boot:run -Dspring-boot.run.arguments=--logging.level.com.fairdrop.user=debug
```

```text
==>  Preparing: UPDATE fd_user SET real_name_hash=?,real_name_verified_at=? WHERE (id = ? AND real_name_hash IS NULL)
==> Parameters: 89753b6c53412892c34479fc59ccca1bcda37f99b42c88e4a5d8c359956a0c36(String), 2026-11-29T14:15:52.975242(LocalDateTime), 35(Long)
<==    Updates: 1
```

参数里只有哈希，就算打开了 SQL 日志，日志里也没有证件号。这条 UPDATE 有三种结果：

- **改了 1 行**：这个账号原来没实名，现在实名了；
- **改了 0 行**：WHERE 里的 `real_name_hash IS NULL` 不成立，这个账号已经实名过。同一个账号再绑一次，日志里是 `Updates: 0`，代码抛 409 `REAL_NAME_ALREADY_VERIFIED`。和「发售和款式的管理」里发布草稿的条件 UPDATE 一个道理：「判断还没实名」和「写进去」是同一条语句，同一个账号的两个绑定请求同时到，MySQL 给这一行加锁，一次只让一条 UPDATE 改，后改的那条看到的已经不是 `NULL`；
- **撞上唯一索引**：`real_name_hash` 上有唯一索引 `uk_user_real_name_hash`，别的账号已经存了同一个哈希，MySQL 拒绝这次 UPDATE，Spring 把错误翻译成 `DuplicateKeyException`，代码换成 409 `ID_NUMBER_ALREADY_BOUND`。

一证一号靠唯一索引，一号一证靠条件 UPDATE，两条都交给数据库判断，不用先 SELECT 查一遍再决定：先查再改的话，两个请求可能都查到「没绑过」，然后都去改。没实名的账号 `real_name_hash` 是 `NULL`，「库表设计」里试过，MySQL 的唯一索引允许有很多行是 `NULL`，所以没实名的账号再多也不冲突。

`BizException.badRequest` 和 `conflict` 前两章都加过了，这一章不用再加工厂方法。

<callout kind="predict" title="10 个没实名的账号，同时拿同一个证件号绑定，有几个成功">
- [x] 1 个
- [ ] 10 个，每个账号自己都没实名过
- [ ] 0 个，同时写同一个值会互相冲突

1 个成功，另外 9 个回 409 ID_NUMBER_ALREADY_BOUND。10 个 UPDATE 改的是 10 个不同的行，条件 UPDATE 挡不住它们，挡住它们的是唯一索引：第一个写进哈希的提交以后，其余 9 个写同一个值都撞上 uk_user_real_name_hash。我换了三个证件号跑了三次，都是 1 个 200、9 个 409。
</callout>

### 2.6 实名接口

`UserController` 里加绑定的接口和请求体：

```java
    /** 绑定实名。演示用：不接实名核验服务，只检查证件号格式和校验位。 */
    @PostMapping("/real-name")
    public MeView bindRealName(@Valid @RequestBody RealNameRequest request) {
        long userId = UserContext.require().id();
        userService.bindRealName(userId, request.idNumber());
        return MeView.of(userService.require(userId));
    }
```

```java
    public record RealNameRequest(
            @NotBlank(message = "姓名不能为空") @Size(max = 32, message = "姓名太长") String realName,
            @NotBlank(message = "证件号不能为空") @Size(max = 32, message = "证件号太长") String idNumber) {

        /** 防止有人把整个请求对象打进日志时带出证件号。 */
        @Override
        public String toString() {
            return "RealNameRequest[realName=***, idNumber=***]";
        }
    }
```

`UserController` 上没有 `@PublicApi`，绑定实名要登录。`UserContext.require()` 拿到当前用户的 id，绑完以后重新查一次用户，返回 `MeView`，里面只有 `realNameVerified`。姓名只检查不为空、不超过 32 个字符，不存：真实的系统会把它和证件号一起送去核验，参考项目没有接核验，姓名也就没有用处。`@Size(max = 32)` 给两个字段都加了长度上限，免得有人传一个很长的字符串进来。

证件号是这一章最不能泄露的东西。它会经过的地方，都要看一遍会不会被写出去：

- **响应**：`MeView` 里只有「是否已实名」，没有证件号，也没有哈希；
- **日志**：record 自动生成的 `toString()` 会把所有字段都打出来，有人写一句 `log.info("实名请求 {}", request)`，证件号就进了日志。这里重写了 `toString()`，两个字段都打成 `***`；
- **错误信息**：校验位不对时，提示是「证件号格式或校验位不正确」，不把用户填的号码放进去。参数校验失败时，「门店管理」写的 `GlobalExceptionHandler` 只回字段名和提示，不回用户填的值；
- **数据库**：只有 HMAC。上一节看到，连 SQL 日志里也只有哈希。

![上面一行从左到右：请求体带着姓名和证件号明文，进应用的内存，算完 HMAC 写进 MySQL，库里只存 real_name_hash。应用上方是环境变量，密钥在启动时读进应用，环境变量框是蓝色的。下面一行三个灰色虚线框：响应、日志、代码仓库，上方一行字说这些地方都没有证件号和密钥。](../figures/09-key-and-hash.png)

*证件号的明文只在请求和应用的内存里待一下，库里只有 HMAC；密钥从环境变量读进来，响应、日志、代码仓库里都没有证件号和密钥。*

设好环境变量，重启应用，登录一个新手机号，存好 `TOKEN`。先填一个校验位不对的号码（把最后一位 4 写成 5），再什么都不填，再填对的，最后换一个号码再绑一次：

```bash
curl -s -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"realName":"张三","idNumber":"110105200009090015"}' localhost:8080/api/users/me/real-name
curl -s -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"realName":"","idNumber":""}' localhost:8080/api/users/me/real-name
curl -s -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"realName":"张三","idNumber":"110105200009090014"}' localhost:8080/api/users/me/real-name
curl -s -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"realName":"张三","idNumber":"110105200009090022"}' localhost:8080/api/users/me/real-name
```

```text
{"type":"about:blank","title":"Bad Request","status":400,"detail":"证件号格式或校验位不正确","instance":"/api/users/me/real-name","code":"ID_NUMBER_INVALID"}
{"type":"about:blank","title":"Bad Request","status":400,"detail":"请求参数不合法","instance":"/api/users/me/real-name","code":"INVALID_REQUEST","errors":[{"message":"证件号不能为空","field":"idNumber"},{"message":"姓名不能为空","field":"realName"}]}
{"id":20,"nickname":"用户_vg6fm8","role":"USER","phone":"139****0001","realNameVerified":true}
{"type":"about:blank","title":"Conflict","status":409,"detail":"当前账号已完成实名，不能更换","instance":"/api/users/me/real-name","code":"REAL_NAME_ALREADY_VERIFIED"}
```

`errors` 里两条的先后不固定。第一个响应里没有出现用户填的号码。

再登录另一个手机号，把 `TOKEN` 换成它的，绑 20 号已经绑过的 `110105200009090014`；前后加上空格再试一次：

```bash
curl -s -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"realName":"李四","idNumber":"110105200009090014"}' localhost:8080/api/users/me/real-name
curl -s -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"realName":"李四","idNumber":" 110105200009090014 "}' localhost:8080/api/users/me/real-name
```

```text
{"type":"about:blank","title":"Conflict","status":409,"detail":"该证件已绑定其他账号","instance":"/api/users/me/real-name","code":"ID_NUMBER_ALREADY_BOUND"}
{"type":"about:blank","title":"Conflict","status":409,"detail":"该证件已绑定其他账号","instance":"/api/users/me/real-name","code":"ID_NUMBER_ALREADY_BOUND"}
```

加了空格也一样：`normalize` 先去掉空白，算出来是同一个哈希。

下面这个组件把这一章的 7 个请求一步步走一遍：每个请求经过 Controller、`UserService`、`ChineseIdNumber`、`RealNameHasher`，或者资格检查的几个类，最后到 MySQL；右边是 `fd_user` 里相关的几行。用上面的下拉框切换请求：

:::widget widgets/09-real-name-flow.html height=1340

[组件里看第一次绑定怎么写进哈希](#widget:09-real-name-flow?path=bind&step=end)，[看同一个账号再绑一次怎么只改了 0 行](#widget:09-real-name-flow?path=again&step=end)，[看另一个账号绑同一个证件怎么撞上唯一索引](#widget:09-real-name-flow?path=dup&step=end)。

最后验证上面那个问题。先登录 10 个新手机号，把它们的 token 一行一个存进文件 `tokens.txt`：

```bash
for i in $(seq 11 20); do
  P=139090900$i
  CODE=$(curl -s -H 'Content-Type: application/json' -d "{\"phone\":\"$P\"}" localhost:8080/api/auth/code | sed -E 's/.*"devCode":"([0-9]+)".*/\1/')
  curl -s -H 'Content-Type: application/json' -d "{\"phone\":\"$P\",\"code\":\"$CODE\"}" localhost:8080/api/auth/login | sed -E 's/.*"token":"([^"]+)".*/\1/' >> tokens.txt
  echo >> tokens.txt
done
```

`for i in $(seq 11 20)` 让 `i` 从 11 走到 20，手机号是 13909090011 到 13909090020。每一轮先发码，`sed -E 's/.*"devCode":"([0-9]+)".*/\1/'` 用正则从响应里取出 `devCode` 的值，存进变量 `CODE`；再登录，同样取出 `token` 追加到文件里。登录的响应末尾没有换行，`echo` 补一个。然后同时拿同一个证件号绑定：

```bash
cat tokens.txt | xargs -P 10 -I{} curl -s -o /dev/null -w '%{http_code}\n' -X POST \
  -H 'Authorization: Bearer {}' -H 'Content-Type: application/json' \
  -d '{"realName":"王五","idNumber":"110105200009090030"}' localhost:8080/api/users/me/real-name | sort | uniq -c
```

```text
   1 200
   9 409
```

`xargs -P 10 -I{}` 把文件里的每一行填进 `{}` 的位置，最多 10 个同时跑，和「发售和款式的管理」里用 `seq` 的写法一样。按响应体里的 `code` 数，是 9 个 `ID_NUMBER_ALREADY_BOUND`、1 个成功。反过来，一个账号同时发 10 个绑定请求、每个带一个不同的证件号，是 1 个成功、9 个 `REAL_NAME_ALREADY_VERIFIED`：条件 UPDATE 只让一条改到这一行。

### 2.7 资格规则：外壳的扩展点

实名是潮玩外壳的要求，别的外壳要求不一样。「架构设计」里讲过，这个项目把核心流程和外壳分开，外壳通过三个扩展点接进来：谁能登记、名额怎么分桶、怎么履约。资格检查是第一个用上扩展点的地方。

这些类「发售和款式的管理」里已经从参考项目复制进了 `skin` 包，这一节不用新建，只是第一次用到它们。先看资格规则的接口 `EligibilityPolicy.java`：

```java
/**
 * 扩展点一：谁能登记（资格规则）。
 *
 * <p>只回答「这个人有没有资格参加这场发售」。发售是否在登记期、名额还剩多少、是否已经登记过，
 * 都不归它管，由登记流程自己判断。这样换外壳时只换规则，登记流程不动。
 *
 * <p>各外壳的规则举例：潮玩要求实名；演唱会要求实名且同行人也实名（后续）；校园要求学号认证（后续）。
 */
public interface EligibilityPolicy {

    /** 属于哪个外壳，和配置 fairdrop.skin 的取值对应。 */
    String skin();

    EligibilityResult check(Registrant registrant, Drop drop);
}
```

接口只有两个方法：`skin()` 说这个实现属于哪个外壳，`check` 给出一个人能不能登记这场发售。注释最后一段里标了「（后续）」的两个，是需求文档里举例的外壳，参考项目只实现了潮玩，这两个这门课不写：

| 外壳 | 谁能登记 | 参考项目里 |
|---|---|---|
| 潮玩（`trendy-toy`） | 实名，一证一号 | 已实现 |
| 演唱会 | 实名，可以带一个同行人，同行人也要实名 | 不写 |
| 校园 | 学号认证 | 不写 |

`check` 的两个参数和返回值都是 record：

```java
/**
 * 资格规则能看到的「登记人」信息。只放规则需要的事实，不把实名哈希这类数据传进去。
 * 后续外壳需要更多事实（比如学号、同行人）时在这里加字段。
 */
public record Registrant(long userId, boolean realNameVerified) {
}
```

```java
/**
 * 资格判断结果。不通过时 reasonCode 给程序判断，message 给用户看。
 */
public record EligibilityResult(boolean eligible, String reasonCode, String message) {

    public static EligibilityResult ok() {
        return new EligibilityResult(true, null, null);
    }

    public static EligibilityResult deny(String reasonCode, String message) {
        return new EligibilityResult(false, reasonCode, message);
    }
}
```

`Registrant` 是资格规则能看到的「这个人」：用户 id 和是否已实名，没有手机号，也没有实名哈希。规则只需要知道「实名了没有」，用不着哈希，就不给它，以后写规则的人也就没机会把哈希打进日志。`EligibilityResult` 用两个静态方法创建：`ok()` 是可以登记；`deny` 带上原因的代码和给用户看的提示。

潮玩的实现 `skin/trendytoy/TrendyToyEligibilityPolicy.java`：

```java
/**
 * 潮玩的资格规则：完成实名才能登记。
 *
 * <p>实名加上 fd_user.real_name_hash 的唯一索引，保证一个证件只对应一个账号，
 * 再加上登记表 (drop_id, user_id) 唯一索引，合起来就是「一人一签」。
 */
@Component
public class TrendyToyEligibilityPolicy implements EligibilityPolicy {

    public static final String REASON_REAL_NAME_REQUIRED = "REAL_NAME_REQUIRED";

    @Override
    public String skin() {
        return TrendyToySkin.ID;
    }

    @Override
    public EligibilityResult check(Registrant registrant, Drop drop) {
        if (!registrant.realNameVerified()) {
            return EligibilityResult.deny(REASON_REAL_NAME_REQUIRED, "潮玩发售需要先完成实名认证");
        }
        return EligibilityResult.ok();
    }
}
```

`TrendyToySkin.ID` 是字符串 `"trendy-toy"`。规则本身只有一个 `if`。注释第二段说了实名在整个项目里的位置：这一章的唯一索引保证一个证件只对应一个账号，以后写登记时，登记表上的 `(drop_id, user_id)` 唯一索引保证一个账号在一场发售里只登记一次，两个合起来，一个人在一场发售里只有一次机会。

用哪个外壳的实现，由 `SkinRegistry.java` 按配置挑：

```java
/**
 * 按 fairdrop.skin 选出当前外壳的三个扩展点实现。
 *
 * <p>每个外壳为三个接口各提供一个 Spring Bean，skin() 返回外壳 id。启动时如果配置的外壳缺少任何一个实现，
 * 或者同一外壳有两个实现，直接启动失败，而不是等到请求进来才报错。
 */
@Component
public class SkinRegistry {

    private static final Logger log = LoggerFactory.getLogger(SkinRegistry.class);

    private final String activeSkin;
    private final EligibilityPolicy eligibility;
    private final QuotaBucketing quotaBucketing;
    private final FulfillmentMethod fulfillment;

    public SkinRegistry(@Value("${fairdrop.skin}") String activeSkin,
                        List<EligibilityPolicy> eligibilityPolicies,
                        List<QuotaBucketing> bucketings,
                        List<FulfillmentMethod> fulfillments) {
        this.activeSkin = activeSkin;
        this.eligibility = pick(activeSkin, "EligibilityPolicy", eligibilityPolicies, EligibilityPolicy::skin);
        this.quotaBucketing = pick(activeSkin, "QuotaBucketing", bucketings, QuotaBucketing::skin);
        this.fulfillment = pick(activeSkin, "FulfillmentMethod", fulfillments, FulfillmentMethod::skin);
        log.info("当前外壳：{}（资格规则 {}，分桶 {}，履约 {}）", activeSkin,
                eligibility.getClass().getSimpleName(), quotaBucketing.getClass().getSimpleName(),
                fulfillment.getClass().getSimpleName());
    }

    private static <T> T pick(String skin, String kind, List<T> candidates, Function<T, String> skinOf) {
        List<T> matched = candidates.stream().filter(c -> skin.equals(skinOf.apply(c))).toList();
        if (matched.size() == 1) {
            return matched.get(0);
        }
        String available = candidates.stream().map(skinOf).distinct().sorted().collect(Collectors.joining(", "));
        if (matched.isEmpty()) {
            throw new IllegalStateException("fairdrop.skin=" + skin + " 没有 " + kind + " 实现，可选外壳：[" + available + "]");
        }
        throw new IllegalStateException("fairdrop.skin=" + skin + " 有 " + matched.size() + " 个 " + kind + " 实现，只能有一个");
    }

    public String activeSkin() {
        return activeSkin;
    }

    public EligibilityPolicy eligibility() {
        return eligibility;
    }

    // ...
}
```

`// ...` 省掉的是另外两个扩展点的取值方法，写法和 `eligibility()` 一样。

- 构造方法的参数 `List<EligibilityPolicy> eligibilityPolicies`：参数是一个接口的 `List` 时，Spring 把容器里所有实现了这个接口的 Bean 都放进来。要是加了演唱会外壳，`TrendyToyEligibilityPolicy` 和演唱会的实现都在这个列表里；
- `@Value("${fairdrop.skin}")` 读配置 `fairdrop.skin`，参考项目里是 `trendy-toy`；
- `pick` 是一个泛型方法，`<T>` 让它对三种扩展点都能用：从候选里挑出 `skin()` 等于配置值的那些，正好一个就用它；一个都没有，或者有两个，都抛异常。`Function<T, String> skinOf` 是「怎么从一个实现拿到它的外壳 id」，传进来的是 `EligibilityPolicy::skin` 这样的方法引用。

和 `RealNameHasher` 一样，配置有问题时在启动时就失败。把外壳配成一个没有实现的名字，比如加上启动参数 `--fairdrop.skin=concert`，应用起不来：

```text
Caused by: java.lang.IllegalStateException: fairdrop.skin=concert 没有 EligibilityPolicy 实现，可选外壳：[trendy-toy]
```

另外两个扩展点，`TrendyToyQuotaBucketing` 和 `TrendyToyFulfillmentMethod`，参考项目里只有骨架，还没有代码调用它们，以后的抽签、门店提货用到时再讲。

![左边是 application.yml 里的 fairdrop.skin 等于 trendy-toy，箭头指向中间的 SkinRegistry；SkinRegistry 连着右边三个潮玩的实现，资格规则那个是蓝色的，另外两个标着还没有调用方；下面的 DropController 向上调 skins.eligibility()。](../figures/09-skin-registry.png)

*部署时用 fairdrop.skin 选外壳，SkinRegistry 启动时给三个扩展点各挑一个这个外壳的实现；资格检查接口只问它要资格规则。*

<callout kind="question" title="资格规则为什么不顺便判断发售是不是在登记期、名额还剩多少？">
这几件事每个外壳都一样：不管潮玩还是演唱会，截止以后都不能登记，同一个人都不能登记两次。它们放在核心的登记流程里，写一次。各个外壳不一样的只有「什么样的人能参加」，扩展点就只管这一件事。

要是规则里也判断登记期，每加一个外壳，就要在新的规则里再写一遍，写漏了或者写得不一样，同一个项目里就有了两套截止时间的算法。`EligibilityPolicy` 的注释第二段说的就是这个：换外壳时只换规则，登记流程不动。
</callout>

### 2.8 资格检查接口

资格检查要先找到发售。用户只能看到已发布的发售，草稿、已取消的，以及别的外壳的，都当作不存在。「发售和款式的管理」里 `DropQueryService` 省掉了一个 `requireVisible`，现在加上：

```java
    /** 用户可见的单场发售；草稿、已取消、其他外壳的一律当作不存在。 */
    public Drop requireVisible(long dropId) {
        Drop drop = dropMapper.selectById(dropId);
        boolean visible = drop != null
                && skins.activeSkin().equals(drop.getSkin())
                && (drop.getStatus() == DropStatus.PUBLISHED || drop.getStatus() == DropStatus.DRAWN);
        if (!visible) {
            throw BizException.notFound("DROP_NOT_FOUND", "发售不存在");
        }
        return drop;
    }
```

可见的状态是已发布（`PUBLISHED`）和已抽签（`DRAWN`）。不可见的统一回 404，不分「不存在」和「是草稿」：分开回的话，用户就能一个个 id 试出哪些草稿存在。

`DropController` 要多注入 `UserService` 和 `SkinRegistry`，再加一个接口：

```java
@RestController
@RequestMapping("/api/drops")
public class DropController {

    private final DropQueryService dropQueryService;
    private final UserService userService;
    private final SkinRegistry skins;

    public DropController(DropQueryService dropQueryService, UserService userService, SkinRegistry skins) {
        this.dropQueryService = dropQueryService;
        this.userService = userService;
        this.skins = skins;
    }

    // ...

    @GetMapping("/{dropId}/eligibility")
    public EligibilityView eligibility(@PathVariable long dropId) {
        Drop drop = dropQueryService.requireVisible(dropId);
        User user = userService.require(UserContext.require().id());
        EligibilityResult result = skins.eligibility()
                .check(new Registrant(user.getId(), user.realNameVerified()), drop);
        return new EligibilityView(drop.getId(), drop.getSkin(), result.eligible(), result.reasonCode(),
                result.message());
    }

    // ...

    public record EligibilityView(Long dropId, String skin, boolean eligible, String reasonCode, String message) {
    }
}
```

`// ...` 省掉的是公开的发售列表和它的返回值，就是前两章写的那些。

- `@GetMapping("/{dropId}/eligibility")` 里的 `{dropId}` 是路径变量，`@PathVariable long dropId` 把它取出来，和门店的按 id 查一样；
- 这个方法没有 `@PublicApi`，要登录；
- 是否实名从 `fd_user` 现查，不从 token 里读。「短信验证码登录」里改角色要重新登录，实名不用：绑完马上问资格，就是新的结果；
- `skins.eligibility()` 拿到当前外壳的规则，这里不知道、也不关心是哪个外壳；
- `EligibilityView` 里的 `reasonCode` 和 `message` 在能登记时是 `null`，「短信验证码登录」里加的 `default-property-inclusion: non_null` 让它们不出现在 JSON 里。

重启以后，先用一个没实名的账号问 1 号发售，再问一场草稿（这里的 3 号是「发售和款式的管理」里建的草稿，换成你库里一场草稿的 id），再不带 token 问一次：

```bash
curl -s -H "Authorization: Bearer $TOKEN" localhost:8080/api/drops/1/eligibility
curl -s -H "Authorization: Bearer $TOKEN" localhost:8080/api/drops/3/eligibility
curl -s localhost:8080/api/drops/1/eligibility
```

```text
{"dropId":1,"skin":"trendy-toy","eligible":false,"reasonCode":"REAL_NAME_REQUIRED","message":"潮玩发售需要先完成实名认证"}
{"type":"about:blank","title":"Not Found","status":404,"detail":"发售不存在","instance":"/api/drops/3/eligibility","code":"DROP_NOT_FOUND"}
{"type":"about:blank","title":"Unauthorized","status":401,"detail":"请先登录","code":"UNAUTHENTICATED"}
```

问一个不存在的 99999 号，回的也是同样的 404。实名以后再问 1 号，回 `{"dropId":1,"skin":"trendy-toy","eligible":true}`。[组件里看没实名时资格检查怎么走到潮玩的规则](#widget:09-real-name-flow?path=elig-no&step=end)，[看草稿怎么在 requireVisible 就停下](#widget:09-real-name-flow?path=draft&step=end)。

## 三、跑起来验证

从头走一遍。命令里的手机号是 `1390909` 开头的示例号，证件号是按 GB 11643 算出校验位的示例号码；你那里的用户 id、哈希都会不同，同一个证件号在你的库里可能已经被你自己绑过，换一个号码就行。

1. 不设 `FAIRDROP_REAL_NAME_PEPPER` 启动，应用起不来，日志里是「未配置或太短」那一行；用 `openssl rand -base64 48` 生成一个值，`export` 以后启动成功，见 2.4 节。

2. 登录一个新手机号，问 1 号发售的资格，回 `eligible` 是 false、`REAL_NAME_REQUIRED`，见 2.8 节。

3. 绑定时证件号的校验位不对，回 400 `ID_NUMBER_INVALID`，提示里没有号码；姓名和证件号都是空的，回 400 `INVALID_REQUEST`，见 2.6 节。

4. 绑定 `110105200009090014` 回 200，`realNameVerified` 是 true；库里 `real_name_hash` 是 64 个十六进制字符，没有证件号：

   ```bash
   docker exec fairdrop-mysql-1 mysql -ufairdrop -pfairdrop --default-character-set=utf8mb4 fairdrop -e "SELECT id, phone, real_name_hash, real_name_verified_at FROM fd_user WHERE phone = '13909090001'"
   ```

   ```text
   id	phone	real_name_hash	real_name_verified_at
   20	13909090001	ecb3bda02ed9f9a4cf0ce5636808d072d6ef5b784c06abedb60470343bf753bf	2026-11-29 14:11:24.954
   ```

5. 再问 1 号发售，`eligible` 是 true，见 2.8 节。

6. 同一个账号换一个证件号再绑，回 409 `REAL_NAME_ALREADY_VERIFIED`；另一个账号绑同一个证件号，回 409 `ID_NUMBER_ALREADY_BOUND`，前后加空格也一样，见 2.6 节。

7. 10 个没实名的账号同时绑同一个证件号，1 个 200、9 个 409，见 2.6 节。

8. 问草稿和不存在的发售都回 404 `DROP_NOT_FOUND`；不带 token 回 401，见 2.8 节。

9. 应用的日志里搜你用过的证件号，一处都没有。我在跑完这些请求的日志里搜 `110105200009`，0 处。

想拿参考项目对照：`src/test/java/com/fairdrop/user/RealNameTest` 测校验位、大小写和空格的规整、同一个密钥算出同一个哈希、换个密钥就不同、没配密钥或密钥太短时构造方法抛异常；`RealNameIntegrationTest` 测没实名时资格检查不通过、实名以后通过，一证一号、一号一证、校验失败不回显号码、草稿的资格检查回 404、资格检查要登录；`src/test/java/com/fairdrop/skin/` 下的 `SkinRegistryTest` 测按配置选外壳和配错时启动失败。

## 四、常见错误

### 4.1 启动时报 pepper 未配置或太短

```text
Caused by: java.lang.IllegalStateException: fairdrop.real-name.pepper 未配置或太短（至少 32 个字符），请设置环境变量 FAIRDROP_REAL_NAME_PEPPER
```

启动应用的那个终端里没有 `FAIRDROP_REAL_NAME_PEPPER`，或者值不到 32 个字符。用 `echo ${#FAIRDROP_REAL_NAME_PEPPER}` 看一下它有几个字符，0 就是没设：新开的终端没带上，或者 IDEA 的运行配置里没填。按 2.4 节设好再启动，不要为了省事把它写进 `application.yml`。

### 4.2 同一个证件号绑上了两个账号

先用一个密钥启动，账号 20 绑了 `110105200009090014`；换一个新生成的密钥重启，账号 21 绑同一个号码，回 200：

```text
{"id":21,"nickname":"用户_wzhx4y","role":"USER","phone":"139****0002","realNameVerified":true}
```

```text
id	phone	real_name_hash
20	13909090001	ecb3bda02ed9f9a4cf0ce5636808d072d6ef5b784c06abedb60470343bf753bf
21	13909090002	acdc870f11451ffef6441cda960b16da770a0ba296576526ee509237154dc9f2
```

同一个证件号，两个密钥算出两个哈希，唯一索引看到的是两个不同的值。常见的原因是每开一个终端就重新 `openssl rand` 生成一次。密钥生成一次以后要一直用同一个，见 2.4 节。2.4 节的提示框是同一回事：参考项目和你的工程用的不是同一个密钥，在两边各绑一次同一个号码，也会绑上两个账号。

### 4.3 实名回 400 ID_NUMBER_INVALID

先确认是 18 位，最后一位如果是 `X`，前面 17 位都是数字。小写的 `x` 和前后的空格没有关系，`normalize` 会处理；中间夹了空格、全角数字、用了字母 `O` 代替数字 `0`，都过不了。号码是自己编的，按 2.1 节的算法核一下校验位。

### 4.4 「环境准备」里的账号实名回 409 REAL_NAME_ALREADY_VERIFIED

「环境准备」里在参考项目上给那个手机号绑过实名，你的工程连的是同一个库，这一行的 `real_name_hash` 已经有值了，条件 UPDATE 改到 0 行。换一个新手机号登录再绑。

### 4.5 资格检查回 404 DROP_NOT_FOUND

发售存在，可是用户看不到：是草稿、已取消，或者 `skin` 不是当前外壳。用管理端的 `GET /api/admin/drops/{dropId}` 看它的 `status` 和 `skin`，草稿要先发布。

## 五、面试会怎么问

**问：身份证号在库里怎么存？为什么不用 SHA-256？**

不存明文，存 HMAC-SHA256。身份证号的取法很少：地区码几千个、出生日期几万天、顺序码 1000 个，拿到数据库的人可以把候选号码逐个算 SHA-256 去对。我在 M1 Pro 上单线程每秒能算约 250 万个，一个地区码下 100 年的号码约 3650 万个，14 秒左右算完；知道出生日期和地区的话只有 1000 个候选。HMAC 带一个只在服务端的密钥，没有密钥就没法算候选号码的哈希。同一个号码、同一个密钥算出的哈希不变，所以还能在哈希上建唯一索引查重。

**问：HMAC 的密钥放在哪？为什么不能放进代码仓库？**

放在环境变量里，上线时由部署平台或者密钥管理服务注入；没配或者不到 32 个字符，应用启动就失败。代码仓库能看到的人和系统太多，而且提交过就一直留在历史里，密钥要是在仓库里，拿到数据库的人只要也看得到代码，HMAC 就和普通 SHA-256 一样能被枚举。密钥也不能随便换：库里没有明文，换了密钥旧哈希全部对不上，唯一索引就挡不住重复。我试过换一个密钥重启，同一个证件号又绑上了第二个账号。

**问：一个证件只能绑一个账号、一个账号只能实名一次，并发下怎么保证？**

一证一号靠 `real_name_hash` 上的唯一索引，一号一证靠条件 UPDATE：`UPDATE fd_user SET real_name_hash = ? ... WHERE id = ? AND real_name_hash IS NULL`。改了 0 行说明这个账号已经实名，撞唯一索引说明证件已经绑在别的账号上，各回一个 409。都交给数据库判断，不先查再改。我让 10 个账号同时绑同一个证件号，跑了三次，都是 1 个成功、9 个 409；一个账号同时带 10 个不同的证件号绑，也是 1 个成功。

**问：怎么保证证件号不出现在日志和响应里？**

响应只给「是否已实名」。请求体的 record 重写了 `toString()`，整个对象被打进日志时只有 `***`。校验失败的提示不带用户填的值。从算出 HMAC 开始，后面的代码只拿哈希，资格规则看到的 `Registrant` 里连哈希都没有。打开 SQL 的 DEBUG 日志，参数里也只是哈希。

**问：资格规则为什么做成扩展点？**

不同的业务对「谁能参加」要求不同：潮玩要实名，演唱会还要同行人实名，校园要学号认证。资格规则是一个接口，每个外壳一个实现，部署时用 `fairdrop.skin` 选，启动时缺实现或者实现重复都直接失败。规则只回答「这个人能不能参加」，登记期、去重这些每个外壳都一样的判断留在核心流程里，换外壳时登记流程不用改。

下一章：[第一版登记](10-first-registration.md)
