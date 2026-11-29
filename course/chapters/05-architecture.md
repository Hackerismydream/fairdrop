# 架构设计

要先学过：[需求分析](03-requirements.md)，知道一人一签、截止点只有一个、告诉了成功就一定在名单里这几条需求；[库表设计](04-schema.md)，五张表已经建好；Java 的接口和实现类。

<callout kind="abstract" title="这一章做什么">
写代码之前先定下四件事：代码怎么分包，每个包里怎么分层，为什么要用 Redis 和 RabbitMQ，三个外壳的差别放在哪里。前两件是后面每一章都照着走的约定；第三件从第 03 章的需求一条条推出来；第四件讲外壳的三个扩展点和按配置挑实现的 `SkinRegistry`。

读完你的工程里多了 `config` 包的两个类：把 `application.yml` 里 `fairdrop:` 那一段读成一个对象的 `FairdropProperties`，以及全应用唯一的时钟 `ClockConfig`。你还会把参考项目的外壳配错一次，看它怎样在启动时就失败。
</callout>

## 一、这一章要做出什么

做完这一章，你的工程里多出或者改了这几样，后三个都在 `src/main/java/com/fairdrop/` 下面：

- `src/main/resources/application.yml`：末尾加上 `fairdrop:` 一段，有外壳、业务时区、登录和实名的配置；
- `config/FairdropProperties.java`：把 `fairdrop:` 那一段读成一个对象，启动时检查有没有漏配；
- `config/ClockConfig.java`：全应用唯一的时钟，时区固定为 Asia/Shanghai；
- `FairdropApplication.java`：启动类上加一个注解，让 Spring 找到 `FairdropProperties`。

其余的是设计，后面各章照着写。整个系统长这样：

![左边是用户和管理员；中间一个容器是应用，里面有实例 1 和实例 2；右边从上到下是 Redis、RabbitMQ、MySQL。应用连 Redis 写着登录 token、判截止、去重；应用到 RabbitMQ 写着登记先排队；RabbitMQ 到 MySQL 写着批量写库，用强调色；应用到 MySQL 写着其他读写。](../figures/05-architecture.png)

*应用跑多个实例。Redis 放所有实例共用的东西，RabbitMQ 让登记先排队、再批量写进 MySQL，MySQL 里的登记名单是最后的依据。*

图里的应用画了两个实例：同一份代码在两台机器上各跑一份，前面由负载均衡把请求分给它们。本地开发只跑一个，但设计要按多个实例来想，2.3 节的几条理由都和这一点有关。

## 二、一步步写

### 2.1 按业务分包

参考项目的代码都在 `com.fairdrop` 下面，按业务分成几个包，每个包放一块业务的全部代码：

| 包 | 放什么 | 在哪一章写 |
|---|---|---|
| `store` | 门店 | 第 06 章 |
| `common` | 各个包共用的东西：业务异常、错误码、统一的错误响应、分页结果 | 第 06 章 |
| `drop` | 发售和款式 | 第 07 章 |
| `auth` | 验证码登录、token、两个拦截器 | 第 08 章 |
| `user` | 用户、实名 | 第 08、09 章 |
| `registration` | 登记 | 第 10、12 章 |
| `skin` | 外壳的三个扩展点 | 这一章讲，第 07 章放进工程 |
| `config` | 全应用的配置、时钟、拦截器的注册 | 这一章和第 08 章 |

参考项目里还有 `dev` 和 `bench` 两个包：一个在 dev 环境启动时插示例数据，一个准备压测用的数据，你的工程不用写。抽签、订单、提货这些包，到了那一章再加。

另一种分法是按层分包：所有 Controller 放一个包，所有 Service 放一个包，所有 Mapper 放一个包。两种分法放在一起比：

![左右两个容器。左边按层分包，有 controller、service、mapper 三个框，每个框里都有门店和发售的类；右边按业务分包，有 store、drop 两个框，每个框里是这个业务自己的三层，右边容器用强调色。两个容器下面各有一行灰字。](../figures/05-packages.png)

*按层分包，改门店的功能要动三个包；按业务分包，门店的 Controller、Service、Mapper 都在 store 一个包里。*

这个项目选按业务分包，原因有三个：

- 改一个功能，改动集中在一个包里。加一个门店的字段，从 Controller 到 Mapper 都在 `store` 下面；
- 包和包之间谁用了谁，看 `import` 就知道。比如 `drop` 包里出现了 `import com.fairdrop.store...`，就说明发售依赖了门店，依赖多了一眼能看出来；
- 以后要把某块业务拆出去单独部署，按业务分的包可以整个搬走，按层分的就得从三个包里各挑几个类出来。

### 2.2 每个包里分三层

一个业务包里通常有这几种类：

| 层 | 放什么 | 不放什么 | 第一次写在哪 |
|---|---|---|---|
| Controller | 哪个路径对应哪个方法，请求体变成 Java 对象，回什么状态码 | 业务规则、SQL | 第 06 章 |
| Service | 业务规则，比如门店名不能重复；事务；调 Redis 和消息队列 | HTTP 相关的东西 | 第 06 章 |
| Mapper | SQL | 业务规则 | 第 06 章 |
| 实体、视图 | 实体对应一张表；视图是接口返回给前端的对象 | 逻辑 | 第 06 章 |

上一层只调下一层：Controller 调 Service，Service 调 Mapper，反过来不行。第 06 章会从门店的实体类写起，一层一层往上写，那一章的图把每一层画了出来。

另外有几条全项目都遵守的约定，写在哪一章、为什么，到时候细讲：

| 约定 | 在哪一章 |
|---|---|
| 出错统一抛 `BizException`，由一个地方转成统一格式的错误响应 | 第 06 章 |
| 状态的变化用带条件的 UPDATE，不先查后改 | 第 07 章 |
| 取「现在」的时间只有一个来源 | 这一章 2.6 节 |
| 登录态在拦截器里处理，Controller 不用自己检查 | 第 08 章 |

### 2.3 为什么要 Redis

只用 MySQL 能不能把这个项目做出来？第 10 章的第一版登记就只用 MySQL：在处理请求的线程里 INSERT 一行，靠第 04 章的唯一索引保证一人一签。功能是对的。可是第 03 章还有几条需求，只靠 MySQL、或者每个实例各管各的，就做不到了。

第一条是登录。用户登录以后拿到一个 token，后面每个请求都带着它。token 要是只记在某一个实例的内存里，下一个请求被分到另一个实例，那个实例不认识这个 token，用户就被当成没登录。所以 token 要放在所有实例都能查到的地方，而且每个请求都要查一次。Redis 是一个把数据放在内存里的数据库，按 key 存取，所有实例连的是同一个 Redis，查一个 token 只要一次按 key 的读取（第 08 章）。

第二条是「截止点只有一个：截止以后，不管请求落到哪一台服务器，一律拒收」。每个实例都有自己的系统时钟，不同机器的时钟总会差一点。各用各的时钟判截止，就会出现下面的情况：

![上面一个框是负载均衡，下面两个框是实例 1 和实例 2，各自写着本机时钟慢一点、快一点；两根箭头从负载均衡分别指向两个实例；实例 1 下面写着收下，实例 2 下面用红色写着已截止，拒绝；最下面一行灰字。](../figures/05-two-clocks.png)

*两个实例各用自己的时钟判截止。截止前后的同一时刻，一台收下了登记，另一台已经拒绝，截止点就不止一个。*

用 Redis 的时间来判，所有实例看的就是同一个钟（第 12 章）。

第三条是一人一签在洪峰下怎么挡。唯一索引兜底，可是同一个人连点十次，十个请求都要走到 MySQL 才被挡下。在 Redis 里给每场发售记一份「谁已经登记过」，重复的请求在 Redis 这一步就回答，不用再碰 MySQL。判截止和查重要在一步里做完，中间不能插进别的请求，第 12 章用一段在 Redis 里执行的脚本做到。

| 需求 | 只用 MySQL、或者各个实例自己做，会怎样 | Redis 做什么 | 在哪一章 |
|---|---|---|---|
| 登录以后换了实例也认得 | token 记在一个实例的内存里，换个实例就不认识 | 存 token，所有实例共用 | 第 08 章 |
| 截止点只有一个 | 各个实例的时钟不一样，截止点不止一个 | 用 Redis 的时间判截止 | 第 12 章 |
| 一人一签，洪峰时也挡得住 | 重复的请求都打到 MySQL 才被唯一索引挡下 | 记下谁登记过，重复的直接回答 | 第 12 章 |
| 开售那一刻大家都在看同一场发售 | 每次都查库 | 缓存发售详情 | 第 13 章 |

后面先到先得的库存（第 16 章）和限流（第 19 章）也用 Redis。

Redis 里的数据主要放在内存里，主节点宕机、切到从节点时，可能丢掉最近写进去的一点。所以登记名单只认 MySQL 里的行，Redis 里丢了的东西要能从 MySQL 恢复，这是第 12 章要处理的。

### 2.4 为什么要 RabbitMQ

再看写库。第 10 章的第一版在请求线程里 INSERT，提交了才告诉用户成功。洪峰时所有人的登记同时变成 INSERT，压到同一个 MySQL 上，它能扛多少，第 11 章会用压测量出来。第 03 章的需求是洪峰的写入不直接压到数据库上，办法是先把登记收下排队，后台再按批写库。写库的快慢由后台决定，不跟着请求量走。

收下的登记放在哪？需求里还有一条「回了登记成功的人，开抽前名单里都有」。告诉用户成功的那一刻，这条登记必须已经放在一个不会丢的地方。RabbitMQ 是一个消息队列服务：应用把一条登记作为消息发给它，它把消息写进磁盘上的队列以后，回一个确认；应用收到确认，才告诉用户登记成功。后台的消费者从队列里一批批取出来写库。告诉用户成功的时机定在 RabbitMQ 确认以后，这个时机叫**确认点**，第 12 章细讲。

<callout kind="question" title="在应用里放一个内存队列，后台线程慢慢写库，不行吗">
不行。队列在应用的内存里，这个实例一重启、一崩溃，队列里还没写库的登记就没了，可是用户已经被告诉成功了。要做到告诉了成功就一定在名单里，收下登记的地方必须在应用进程之外，而且写了盘。第 12 章还会拿只放在 Redis 里就告诉成功的做法做对照，在 Redis 切主的演练里看它丢不丢。
</callout>

后面中签以后超时未付款要关单、关单以后要递补（第 15 章），也会用到消息队列。

用了 Redis 和 RabbitMQ，代价是多了两样要维护的东西，数据也分散在三个地方：Redis 和 MySQL 要对得上，同一条消息可能被投递两次，写库要能重复执行而结果不变。这些都是第 12 章的内容。它们解决的只是第 03 章那几条需求，所以第 10 章的第一版先只用 MySQL，第 11 章量出它的上限，第 12 章再加上它们。

### 2.5 把业务配置读成一个对象

外壳选哪个、业务时区是什么、token 多久过期，这些是项目自己的配置，都放在 `application.yml` 的 `fairdrop:` 下面。在你的工程的 `application.yml` 末尾加上这一段：

`src/main/resources/application.yml`

```yaml
fairdrop:
  # ...
  skin: trendy-toy
  # 业务时区。服务端判断「是否在登记期」统一用这个时区的 Clock
  zone: Asia/Shanghai
  auth:
    token-ttl: 30m
    code-ttl: 5m
    code-resend-interval: 60s
    code-max-attempts: 5
  real-name:
    # ...
    pepper: ${FAIRDROP_REAL_NAME_PEPPER:}
```

- `skin` 是外壳，`trendy-toy` 就是潮玩，2.7 节讲；
- `zone` 是业务时区，2.6 节的时钟用它；
- `auth` 下面是登录用的：token 30 分钟过期，验证码 5 分钟过期，同一个手机号 60 秒内只能发一次验证码，一个验证码最多试 5 次。`30m`、`60s` 是带单位的时长，`m` 是分钟，`s` 是秒。第 08 章用；
- `real-name` 下面是实名用的密钥，第 09 章用。`${FAIRDROP_REAL_NAME_PEPPER:}` 的意思是读环境变量 `FAIRDROP_REAL_NAME_PEPPER`，没有设就是空的，现在空着就行。省掉的那一行注释说的是密钥的要求，到第 09 章再看。

代码里要用这些值，可以在每个用到的地方用注解一个一个读，但写错一个名字要到运行时才发现。这个项目把整段读成一个对象。新建 `src/main/java/com/fairdrop/config/FairdropProperties.java`：

`src/main/java/com/fairdrop/config/FairdropProperties.java`

```java
package com.fairdrop.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.time.ZoneId;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * fairdrop.* 下的业务配置。外壳选择 fairdrop.skin 由 {@link com.fairdrop.skin.SkinRegistry} 单独读取。
 */
@Validated
@ConfigurationProperties(prefix = "fairdrop")
public record FairdropProperties(
        @NotNull ZoneId zone,
        @Valid @NotNull Auth auth,
        @Valid @NotNull RealName realName,
        Dev dev) {

    /**
     * @param tokenTtl           登录 token 的有效期；每次带 token 访问都会续期
     * @param codeTtl            验证码有效期
     * @param codeResendInterval 同一手机号两次发码的最小间隔
     * @param codeMaxAttempts    一个验证码最多试错几次，超过即作废
     */
    public record Auth(
            @NotNull Duration tokenTtl,
            @NotNull Duration codeTtl,
            @NotNull Duration codeResendInterval,
            @Min(1) int codeMaxAttempts) {
    }

    /** @param pepper 实名信息 HMAC 的密钥，只放在服务端配置或环境变量里 */
    public record RealName(String pepper) {
    }

    /** @param adminPhone dev 种子数据里的管理员手机号 */
    public record Dev(String adminPhone) {
    }
}
```

这个文件里第一次出现的写法：

- `record` 是 Java 16 加的一种类，括号里列出字段，编译器自动生成构造方法和读取字段的方法。读 `zone` 字段写 `properties.zone()`，不带 `get`。record 的字段不能改，配置读进来以后也不该被改；
- `@ConfigurationProperties(prefix = "fairdrop")` 告诉 Spring Boot：把配置里 `fairdrop.` 开头的项，按名字填进这个对象。YAML 里的 `real-name`、`token-ttl` 对应 Java 里的 `realName`、`tokenTtl`，横线写法和驼峰写法 Spring Boot 都认；
- 字段的类型就是转换的目标：`zone` 是 `ZoneId`，字符串 `Asia/Shanghai` 被转成一个时区对象；`tokenTtl` 是 `Duration`，`30m` 被转成 30 分钟。配置写错了格式，启动时就报转换失败；
- `@Validated` 让 Spring Boot 在填完以后检查一遍，字段上的 `@NotNull`（不能为空）、`@Min(1)`（最小是 1）就是检查的条件。`@Valid` 写在 `auth`、`realName` 上，表示里面那个对象的字段也要检查。漏配了必填的项，应用启动时就失败，错误信息里写着是哪一项；
- `Auth`、`RealName`、`Dev` 是写在里面的三个 record，对应 `fairdrop:` 下面的三个子段。`/** @param ... */` 是 Javadoc 注释，给每个字段写说明。`Dev` 是参考项目在 dev 环境插示例数据时用的，没有 `@NotNull`，你的工程不配它，它就是 `null`。

`FairdropProperties` 上面没有 `@Component` 这类注解，Spring 默认不会去找它。在启动类上加一个 `@ConfigurationPropertiesScan`，Spring 才会扫描带 `@ConfigurationProperties` 的类，创建出来并填好配置。第 02 章生成的启动类改成这样：

`src/main/java/com/fairdrop/FairdropApplication.java`

```java
package com.fairdrop;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class FairdropApplication {

    public static void main(String[] args) {
        SpringApplication.run(FairdropApplication.class, args);
    }
}
```

`import` 多了一行，类上多了一个注解。缩进从 Tab 换成了 4 个空格，和参考项目一致，用哪种都能编译。

### 2.6 全应用一个时钟

Java 里取当前时间最顺手的写法是 `LocalDateTime.now()`。它用的是这台机器的系统时区。第 04 章说过，表里的时间都按业务时区 Asia/Shanghai 存，机器的时区要是别的，写进库的时间就错了。用 JDK 自带的 `jshell` 试一下，它是一个交互式的 Java，输一行表达式、回车，就打印结果：

```bash
TZ=UTC jshell
```

`TZ=UTC` 只对这一条命令生效，把系统时区设成 UTC，模拟一台时区是 UTC 的服务器。第 04 章的 MySQL 官方镜像不设时区时用的就是 UTC，容器里很常见。在 `jshell>` 后面依次输入下面三行：

<callout kind="predict" title="机器的时区是 UTC，第二行和第三行打出来的时间差多少">
- [ ] 一样
- [ ] 差几毫秒，两行执行的时间不同
- [x] 差 8 小时
</callout>

```text
jshell> java.time.ZoneId.systemDefault()
$1 ==> UTC

jshell> java.time.LocalDateTime.now()
$2 ==> 2026-11-29T06:31:23.911359

jshell> java.time.LocalDateTime.now(java.time.Clock.system(java.time.ZoneId.of("Asia/Shanghai")))
$3 ==> 2026-11-29T14:31:23.950829
```

第一行确认系统时区是 UTC。第二行不带参数的 `now()` 打出了 UTC 的时间，比北京时间早 8 小时。第三行传进去一个时区固定为 Asia/Shanghai 的 `Clock`，打出来的是北京时间，不管机器设的是什么时区。你看到的时间是你执行时的时间。输入 `/exit` 退出。

所以这个项目的业务代码一律写 `LocalDateTime.now(clock)`，`clock` 由一个配置类统一提供。新建 `src/main/java/com/fairdrop/config/ClockConfig.java`：

`src/main/java/com/fairdrop/config/ClockConfig.java`

```java
package com.fairdrop.config;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

// ...
@Configuration
public class ClockConfig {

    @Bean
    public Clock clock(FairdropProperties properties) {
        return Clock.system(properties.zone());
    }
}
```

- `@Configuration` 标出一个配置类，Spring 启动时会创建它，并执行它里面标了 `@Bean` 的方法；
- `@Bean` 的意思是：这个方法的返回值交给 Spring 管理，叫一个 Bean，名字就是方法名 `clock`。以后哪个类的构造方法里要一个 `Clock`，Spring 就把它传进去；
- 方法的参数 `FairdropProperties properties` 也由 Spring 传进来，就是 2.5 节那个对象，所以 `ClockConfig` 必须在 `FairdropProperties` 能被找到以后才建得出来；
- `Clock.system(zone)` 是一个跟着系统时间走、时区固定为 `zone` 的时钟。

`// ...` 省掉的是类上的注释，说了两个理由：一是时区固定为业务时区，不随部署的机器变化；二是测试时可以换成一个固定的时钟，比如永远停在截止前一秒，测截止的边界就不用真的等，参考项目第一版登记的测试用的就是 `Clock.fixed`。第 07 章的 `Drop.phaseAt(now)` 把「现在」当参数传进去，也是为了测试时能传固定的时间。

这个时钟管住了时区，管不住两台机器之间的时钟差，2.3 节那张图里的情况它解决不了。所以从第 12 章起，登记判截止改用 Redis 的时间；其余地方取「现在」都用这个时钟。

### 2.7 外壳的三个扩展点

第 01 章说过，这个项目有三个外壳：潮玩、演唱会、校园。登记、截止、抽签、付款这些核心流程三个外壳一样，不一样的是三个问题：

- 谁能登记：潮玩要求实名；演唱会要求本人和同行人都实名；校园要求学号认证；
- 名额怎么分桶：同一个桶里的登记一起抽签、共享名额。潮玩按款式分，演唱会按场次和票档分，校园按院系分配；
- 中签付款以后怎么履约：潮玩到门店提货，演唱会是电子票入场，校园是现场签到。

把这三个问题各写成一个 Java 接口，叫**扩展点**。核心流程只调接口，不判断现在是哪个外壳；每个外壳为三个接口各写一个实现类。换外壳，就是换一套实现。

![最上面一个框是 SkinRegistry，写着按 fairdrop.skin 挑一行；下面一排三个框是三个接口：谁能登记、名额怎么分桶、怎么履约。再下面三行，每行一个外壳：潮玩一行三个实现，必须实名、按款式、到店提货，用强调色；演唱会、校园两行是灰色虚线框，写着第 22 章、第 23 章。一根箭头从 SkinRegistry 指向潮玩那一行。](../figures/05-skin-points.png)

*三个扩展点是三个接口，每个外壳为每个接口各写一个实现。SkinRegistry 启动时按 fairdrop.skin 挑出一个外壳的三个实现；演唱会和校园的实现在第 22、23 章写。*

这一节和下一节的代码，现在先读懂，不放进你的工程。第一个接口的 `check` 方法要传进一场发售，参数类型是发售的实体类 `Drop`，它在第 07 章才写，现在放进去编译不过。第 07 章写完 `Drop`、第一次用到 `SkinRegistry` 时，那一章会让你把整个 `skin` 包放进工程。

第一个扩展点，谁能登记：

`src/main/java/com/fairdrop/skin/EligibilityPolicy.java`

```java
package com.fairdrop.skin;

import com.fairdrop.drop.Drop;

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

接口里的每个方法只有签名，没有方法体，由实现类来写。三个接口都有一个 `skin()` 方法，返回这个实现属于哪个外壳，和配置 `fairdrop.skin` 的值对应，下一节靠它来挑。`check` 只回答这个人有没有资格，注释里写了它不管什么：时间窗口、名额、重复登记都由登记流程自己判断。这样换外壳只换规则，登记流程不用动。

`check` 的两个参数，一个是这场发售，一个是登记人。登记人和判断结果各是一个 record：

`src/main/java/com/fairdrop/skin/Registrant.java`

```java
package com.fairdrop.skin;

/**
 * 资格规则能看到的「登记人」信息。只放规则需要的事实，不把实名哈希这类数据传进去。
 * 后续外壳需要更多事实（比如学号、同行人）时在这里加字段。
 */
public record Registrant(long userId, boolean realNameVerified) {
}
```

`src/main/java/com/fairdrop/skin/EligibilityResult.java`

```java
package com.fairdrop.skin;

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

`Registrant` 只放规则要用的事实：用户 id 和是否已经实名。实名的哈希这种数据不传给规则，规则也就不可能把它用错地方。新的外壳需要更多事实，比如学号，就往这里加字段。`EligibilityResult` 里的 `ok()`、`deny(...)` 是两个静态方法，分别造出「通过」和「不通过」的结果，不通过时带一个给程序判断的原因代码和一句给用户看的话。

另外两个扩展点：

`src/main/java/com/fairdrop/skin/QuotaBucketing.java`

```java
package com.fairdrop.skin;

// ...
public interface QuotaBucketing {

    /** 属于哪个外壳，和配置 fairdrop.skin 的取值对应。 */
    String skin();

    /** 这条登记落在哪个桶，返回桶的标识，在同一场发售内唯一。 */
    String bucketOf(BucketingInput input);

    /** 分桶需要的登记信息。 */
    record BucketingInput(long dropId, long userId, long skuId) {
    }
}
```

`src/main/java/com/fairdrop/skin/FulfillmentMethod.java`

```java
package com.fairdrop.skin;

// ...
public interface FulfillmentMethod {

    /** 属于哪个外壳，和配置 fairdrop.skin 的取值对应。 */
    String skin();

    /** 履约方式标识，比如 STORE_PICKUP、E_TICKET、ONSITE_CHECKIN。 */
    String type();
}
```

`bucketOf` 给一条登记算出它在哪个桶，返回桶的名字；`BucketingInput` 是写在接口里面的 record，装着分桶要用的登记信息。`type()` 返回履约方式的名字，比如 `STORE_PICKUP`。两个接口上的注释省掉了，说的是它们现在还没有地方调用：分桶到第 14 章抽签、第 16 章先到先得才用，履约到第 17 章提货才用，用到时接口可能还要改。

潮玩的三个实现放在 `skin` 下面的子包 `trendytoy` 里。先是一个只放外壳 id 的类：

`src/main/java/com/fairdrop/skin/trendytoy/TrendyToySkin.java`

```java
package com.fairdrop.skin.trendytoy;

/** 潮玩外壳（默认外壳）。 */
public final class TrendyToySkin {

    public static final String ID = "trendy-toy";

    private TrendyToySkin() {
    }
}
```

`public static final` 是一个常量；构造方法是 `private` 的，别的类没法 `new` 它，这个类只用来放常量。然后是潮玩的资格规则：

`src/main/java/com/fairdrop/skin/trendytoy/TrendyToyEligibilityPolicy.java`

```java
package com.fairdrop.skin.trendytoy;

import com.fairdrop.drop.Drop;
import com.fairdrop.skin.EligibilityPolicy;
import com.fairdrop.skin.EligibilityResult;
import com.fairdrop.skin.Registrant;
import org.springframework.stereotype.Component;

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

- `implements EligibilityPolicy` 表示这个类实现了那个接口，`@Override` 标出实现的是接口里的哪个方法，签名写错了编译器会报错；
- `@Component` 让 Spring 启动时创建这个类的对象，交给 Spring 管理，下一节的 `SkinRegistry` 才拿得到它；
- 规则只有一条：没实名就不通过，原因代码是 `REAL_NAME_REQUIRED`。

另外两个实现一样简单：`TrendyToyQuotaBucketing` 的 `bucketOf` 返回 `"sku:"` 加上款式 id，按款式分桶；`TrendyToyFulfillmentMethod` 的 `type()` 返回 `STORE_PICKUP`，到店提货。

### 2.8 SkinRegistry：按配置挑实现

谁来决定用哪一套实现？`SkinRegistry`：

`src/main/java/com/fairdrop/skin/SkinRegistry.java`

```java
package com.fairdrop.skin;

import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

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

    public QuotaBucketing quotaBucketing() {
        return quotaBucketing;
    }

    public FulfillmentMethod fulfillment() {
        return fulfillment;
    }
}
```

这段代码里第一次出现的东西：

- `@Value("${fairdrop.skin}")` 把配置项 `fairdrop.skin` 的值作为参数传进来。这一项单独用 `@Value` 读，没有放进 `FairdropProperties`；
- 构造方法的参数 `List<EligibilityPolicy> eligibilityPolicies`：参数是一个接口的 `List` 时，Spring 会找出所有实现了这个接口、交给它管理的对象，装成一个 `List` 传进来。潮玩、演唱会、校园的实现都写好以后，这个 `List` 里就有三个；
- `pick` 是一个泛型方法，`<T>` 让同一段代码能用在三个接口上。`Function<T, String> skinOf` 是「给一个实现，取出它的外壳 id」的函数，调用时传的 `EligibilityPolicy::skin` 就是调每个实现的 `skin()` 方法；
- `Logger` 是打日志用的，`log.info(...)` 打一行 INFO 级别的日志，`{}` 依次换成后面的参数。

`pick` 做的事：在所有实现里留下 `skin()` 等于配置值的那些。正好一个，就用它；一个都没有，或者有好几个，就抛出 `IllegalStateException`，没有的时候错误信息里列出现有的实现都属于哪些外壳。这段代码在构造方法里执行，Spring 启动时创建 `SkinRegistry` 就会执行它，所以配错了外壳，应用在启动时就失败。

在组件里看三种情况。配对了的时候，三个扩展点[各挑到一个实现](#widget:05-skin-pick?path=ok&step=5)，最后[打一行日志](#widget:05-skin-pick?path=ok&step=end)；配成一个没有实现的外壳，[第一个扩展点就挑不出来](#widget:05-skin-pick?path=unknown&step=3)；同一个外壳多写了一个实现，[挑出来两个](#widget:05-skin-pick?path=dup&step=3)，也是启动失败。

:::widget widgets/05-skin-pick.html height=760

日志那一行你在第 02 章启动参考项目时见过。核心流程里要用规则的地方，比如第 09 章的资格检查，只写 `skins.eligibility().check(...)`，不写 `if (skin.equals("concert"))` 这样的判断。第 22 章加演唱会外壳，新建一个 `concert` 包，为三个接口各写一个实现，再把配置改成 `concert`，核心流程不用改。

扩展点也有包不住的差别。演唱会登记要带上同行人，登记的消息格式、去重的方式都要改；校园要按签到记录降低爽约的人下次的中签权重，抽签的打分要改。这些要动核心流程，到时候可能还要加新的扩展点，第 22、23 章再讲。

## 三、跑起来验证

先验证你的工程。在工程目录下启动，再查健康检查：

```bash
mvn spring-boot:run
```

```bash
curl -s localhost:8080/actuator/health
```

```text
{"status":"UP",...}
```

后面各个组件的详情省掉了，和第 02 章一样。启动没有报错，说明 `FairdropProperties` 填好了、通过了检查，`ClockConfig` 也拿到它建出了时钟。

再故意漏配一项。按 `Ctrl+C` 停掉应用，把 `application.yml` 里 `zone: Asia/Shanghai` 那一行前面加上 `#` 注释掉，再启动：

```text
***************************
APPLICATION FAILED TO START
***************************

Description:

Binding to target com.fairdrop.config.FairdropProperties failed:

    Property: fairdrop.zone
    Value: "null"
    Reason: 不能为null


Action:

Update your application's configuration
```

`Property` 一行说的是哪一项没配，`Reason` 是违反了哪个检查，就是 `zone` 上的 `@NotNull`。应用没有带着一个空的时区跑起来。把 `#` 去掉，恢复原样。

然后到参考项目里把外壳配错一次。先停掉你自己的应用，在参考项目的目录下启动，用参数把 `fairdrop.skin` 改成 `concert`：

<callout kind="predict" title="参考项目里只有潮玩的实现，把 fairdrop.skin 配成 concert 启动，会怎样">
- [ ] 启动成功，有人登记时才报错
- [ ] 启动成功，自动退回潮玩
- [x] 启动失败，错误信息里列出能选的外壳
</callout>

```bash
mvn spring-boot:run -Dspring-boot.run.arguments=--fairdrop.skin=concert
```

`-Dspring-boot.run.arguments=` 后面的内容会作为参数传给应用，`--fairdrop.skin=concert` 盖掉配置文件里的 `trendy-toy`。启动失败，日志里有一大段异常，最后一个 `Caused by` 是：

```text
Caused by: java.lang.IllegalStateException: fairdrop.skin=concert 没有 EligibilityPolicy 实现，可选外壳：[trendy-toy]
	at com.fairdrop.skin.SkinRegistry.pick(SkinRegistry.java:47) ~[classes/:na]
	at com.fairdrop.skin.SkinRegistry.<init>(SkinRegistry.java:32) ~[classes/:na]
```

异常是 `SkinRegistry` 的构造方法里 `pick` 抛的，`<init>` 指的就是构造方法。日志里没有第 02 章见过的「当前外壳」「种子数据就绪」那两行：创建 `SkinRegistry` 就失败了，插示例数据那一步没有走到，库里什么也没写。

参考项目里有一个测试把这三种情况都测了：

```bash
mvn test -Dtest=SkinRegistryTest
```

```text
[INFO] Tests run: 3, Failures: 0, Errors: 0, Skipped: 0
```

`-Dtest=SkinRegistryTest` 表示只跑这一个测试类。它没有启动整个应用，只把潮玩的三个实现和 `SkinRegistry` 装起来，分别配 `trendy-toy` 和 `concert`，再直接 `new` 一个传两个实现的 `SkinRegistry`，三个测试都过了。

## 四、常见错误

### 4.1 启动报 Binding to target FairdropProperties failed

`Property` 那一行写着哪一项。`fairdrop:` 那一段漏抄了一项，或者缩进错了，都是这个错。YAML 靠缩进分层级，`zone` 要比 `fairdrop` 多缩进两格，和 `skin` 对齐。`auth` 下面的几项再多缩进两格。

### 4.2 启动报 required a bean of type FairdropProperties that could not be found

```text
Parameter 0 of method clock in com.fairdrop.config.ClockConfig required a bean of type 'com.fairdrop.config.FairdropProperties' that could not be found.
```

`ClockConfig` 的 `clock` 方法要一个 `FairdropProperties`，Spring 找不到。原因是启动类上漏了 `@ConfigurationPropertiesScan`，Spring 没去扫描 `FairdropProperties`。加上它。

### 4.3 启动报 fairdrop.skin=... 没有 EligibilityPolicy 实现

配置的外壳名字写错了，比如写成 `trendytoy`，错误信息最后列出了能选的值，照着改。自己加外壳时看到它，检查新的实现类：是不是漏了 `@Component`，Spring 没有创建它；`skin()` 返回的字符串和配置是不是一字不差。

### 4.4 存进库的时间比北京时间早 8 小时

机器或者容器的系统时区是 UTC，代码里用了不带参数的 `LocalDateTime.now()`。2.6 节的 `jshell` 里看到过，两者正好差 8 小时。改成 `LocalDateTime.now(clock)`，`clock` 从构造方法传进来。如果早 8 小时的是 `created_at` 这种 MySQL 填的列，原因在 MySQL 的时区，见第 04 章 4.6 节。

## 五、面试会怎么问

**问：你们的代码为什么按业务分包，不按层分包？**

答：按业务分，一个功能的 Controller、Service、Mapper 都在一个包里，改一个功能只动一个包；包之间谁依赖谁，看 import 就清楚；以后要拆服务，一个包能整个搬走。我们的项目也有没守住的地方，比如登记包直接用了发售包的 Mapper 查款式，没有经过发售的 Service，两个包绑得比较紧，以后要拆的话得先改掉。

**问：只用 MySQL 不行吗？为什么要加 Redis 和 RabbitMQ？**

答：功能上只用 MySQL 能做，第一版登记就是这样，一人一签靠唯一索引。加它们是为了几条非功能需求：应用是多实例的，登录 token 要所有实例共用，所以放 Redis；截止点要只有一个，各台机器的时钟有差，所以用 Redis 的时间判；洪峰时写入不能直接压到数据库上，所以登记先进 RabbitMQ，再批量写库。告诉用户成功的时机放在 RabbitMQ 确认收下持久化消息以后，这样告诉了成功的登记一定会进名单。代价是多了两样要维护的东西，还要处理 Redis 和库对账、消息重复投递。名单始终只认 MySQL 里的行。

**问：三个外壳的差别是怎么实现的？加一个外壳要改哪些地方？**

答：把外壳之间不一样的三件事定义成三个接口：谁能登记、名额怎么分桶、怎么履约。每个外壳为每个接口写一个 Spring Bean，`skin()` 返回外壳 id。`SkinRegistry` 启动时按配置从每个接口的所有实现里挑出一个，挑不到或者挑到两个，应用直接起不来，错误信息里列出可选的外壳。加外壳就是新建一个包，写三个实现，改配置。扩展点包不住的差别，比如演唱会的同行人要改登记的消息格式，就得改核心流程，可能还要加新的扩展点。

**问：代码里为什么不直接用 LocalDateTime.now()？**

答：它用的是机器的系统时区，服务器或者容器设成 UTC 时，取到的时间比北京时间早 8 小时，写进库就错了。我们用一个 `Clock` Bean，时区固定为业务时区，业务代码一律 `LocalDateTime.now(clock)`。另一个好处是测试时能换成固定的时钟，测截止前后一毫秒的边界不用真等。不过它管不了多台机器之间的时钟差，所以登记判截止用的是 Redis 的时间。

下一章：[门店管理](06-store-crud.md)
