# 第 05 章「架构设计」的输出出处和写法上的取舍

这份是写作用的过程材料，读者不看。章在 [../../chapters/05-architecture.md](../../chapters/05-architecture.md)。

机器和软件同第 02 章（[02-setup.md](02-setup.md)）。章里摘的代码是 main 的 `9d968a2`（`src/` 最后一次改动是 `72f0d59`，章里摘的这几个文件最后一次改动是 `a2af30b`），JDK 21.0.11。

## 读者的工程是怎么验的

在 scratchpad 里复制了一份第 02 章的空工程，照章加了这几样，别的没动：

- `application.yml` 末尾加上章里 2.5 节那一段 `fairdrop:`（main 的 `application.yml` 第 64 到 76 行，两行注释省掉了，见下面「写法上的取舍」）；
- `config/FairdropProperties.java`、`config/ClockConfig.java`，和 main 一字不差；
- 启动类加 `@ConfigurationPropertiesScan`，换成 main 的写法。

外壳那几个类没有加进读者的工程：`EligibilityPolicy` 的 `check` 方法要一个 `Drop`，`Drop` 第 07 章才写，现在加进去编译不过。章里 2.7、2.8 节只讲代码、不让读者新建文件，第 07 章 2.7 节让读者把 `skin/` 整个复制过去。2.8 节演示配错外壳，用的是参考项目。

## 输出出处

都是 2026-11-29 跑的。章里的命令不带端口和 Maven 的 `-s`；实际跑的时候应用端口统一用 `--server.port=18081`（几个写作会话同时在这台机器上跑，这一章分到的是 18081），Maven 带了本机的 settings 文件。这两样都不影响贴出来的输出。

| 章里哪一节 | 输出 | 怎么跑的 |
|---|---|---|
| 2.6 | `jshell` 三行：`$1 ==> UTC`，`$2` 是 06:31:23.911359，`$3` 是 14:31:23.950829 | 14:31:21，`TZ=UTC jshell`，三行表达式和章里一字不差。表达式是从标准输入喂进去的，jshell 这时不回显输入，章里按交互时的样子把 `jshell>` 和输入补回去了，结果行原样。开头的欢迎语两行省掉了 |
| 三 | `{"status":"UP",...}` | 14:30:38 起读者的工程，14:30:46 启动完成，`curl` 健康检查。后面的组件详情省掉了，和第 02 章的写法一样 |
| 三、4.1 | `Binding to target com.fairdrop.config.FairdropProperties failed`，`Property: fairdrop.zone`，`Reason: 不能为null` | 14:31，读者的工程，`zone:` 那一行加 `#` 注释掉再启动。`不能为null` 是 Hibernate Validator 按 JVM 的默认语言（中文）给的提示，英文系统上是 `must not be null` |
| 三 | `Caused by: java.lang.IllegalStateException: fairdrop.skin=concert 没有 EligibilityPolicy 实现，可选外壳：[trendy-toy]` 和下面两行 `at` | 14:30，参考项目（main）目录下 `mvn spring-boot:run -Dspring-boot.run.arguments=--fairdrop.skin=concert`，实际参数还带了端口。`at` 只贴了 `SkinRegistry` 自己的两行，后面 JDK 反射和 Spring 的调用行省掉了。启动在创建 `SkinRegistry` 时失败，`DevDataInitializer` 没跑，共用的库没有被写 |
| 三 | `Tests run: 3, Failures: 0, Errors: 0, Skipped: 0` | 14:32，参考项目里 `mvn test -Dtest=SkinRegistryTest`，贴的是最后的汇总行 |
| 4.2 | `Parameter 0 of method clock in com.fairdrop.config.ClockConfig required a bean of type ...` | 14:35，读者的工程，启动类去掉 `@ConfigurationPropertiesScan` 再启动 |
| 2.8 组件 ok 最后一步 | `当前外壳：trendy-toy（资格规则 TrendyToyEligibilityPolicy，分桶 TrendyToyQuotaBucketing，履约 TrendyToyFulfillmentMethod）` | 13:54，参考项目用 dev profile 正常启动的日志，前面的时间、进程号、线程名在组件里省成了 `...` |
| 2.8 组件 unknown 最后一步 | 同上面 concert 那行 `Caused by` | 14:30 |
| 2.8 组件 dup 第 3 步 | `fairdrop.skin=trendy-toy 有 2 个 EligibilityPolicy 实现，只能有一个` | 14:31:47，没有起应用：把参考项目编译出的 `target/classes` 复制出来，加上依赖的 classpath 进 `jshell`，直接 `new SkinRegistry("trendy-toy", List.of(两个 TrendyToyEligibilityPolicy), ...)`，打出抛的异常。同一段脚本里也 `new` 了 concert 和配对的情况，结果和上面两行一致 |

跑完读者的工程和参考项目都停了，18081 端口空着。共用的那套 compose 没动。

## 写法上的取舍

- `application.yml` 第 65 行「外壳…这一批只有 trendy-toy」和第 75 行「HMAC 密钥，至少 32 个字符；为空时应用启动失败」两行注释省成了 `# ...`。第 65 行有「这一批」。第 75 行说密钥为空时启动失败，那是第 09 章加了实名的代码以后的事，读者这一章的工程密钥空着也能启动（三节真跑过），留着这句会和正文「现在空着就行」对不上；正文说了省掉的是密钥的要求、第 09 章再看。
- `ClockConfig` 的 Javadoc（第 7 到 11 行）有「后续章节讲「服务端时间权威」时」，省成了 `// ...`，章里 2.6 节正文说了为什么要一个时钟。
- `QuotaBucketing`、`FulfillmentMethod` 的 Javadoc（第 3 到 11 行、第 3 到 9 行）有「这一批」，省成了 `// ...`，两个接口的用途在 2.7 节正文里说了。
- `FairdropProperties`、`FairdropApplication`、`EligibilityPolicy`、`Registrant`、`EligibilityResult`、`TrendyToySkin`、`TrendyToyEligibilityPolicy`、`SkinRegistry` 是整个文件。`SkinRegistry` 的 Javadoc 里有一句「而不是」，是原文，没改。
- 摘的 12 段代码用 `render/verbatim.py` 和 main 逐行比过，除了上面列的省略，一字不差。
- 2.3 节 Redis、2.4 节 RabbitMQ 只讲为什么要用，没有给同步写库扛不住的数字，数字在第 11、12 章。
- 图里「实例 1 本机时钟慢一点、实例 2 快一点」是示意，没有量过两台机器的时钟差。
