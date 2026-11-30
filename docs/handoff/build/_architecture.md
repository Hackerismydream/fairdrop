# 架构约定：模块化单体、轻量级 DDD、设计模式

主人 11-30 加的要求。主人的原话是参考，「设计的时候注意一下即可」，所以这份约定定的是方向和几条能检查的规矩，不是一整套 DDD。

适用范围：

- **新模块**（payment、fcfs、ai-gateway、ai-rule、ai-moderation、ai-cs，以及以后的 pickup、cache）：照这份做。模块说明里写清楚分层和用到的模式，审查按这份看。
- **draw-api**：往 draw 包里加类，跟着 draw 平铺，不分四层；模块之间怎么调用、事务边界、设计模式照这份做。
- **现有代码**（auth、drop、registration、skin、store、user 等）：现在不动，见第六节。
- **draw-core（PR #11）**：写在这份之前，不要求它改。合并后只调跨模块的部分（draw-layering），内部分层和 D13 一起做，见第七节。

开发流程见 `_process.md`，计划见 `docs/handoff/2026-11-30-plan-v4.md`。

## 一、取什么、不取什么

**模块化单体**：

- 一个 Spring Boot 应用，一个 MySQL 库，不拆服务。
- 按业务分模块，一个模块一个顶层包（`com.fairdrop.<模块>`）。
- 边界靠包结构、调用规则和架构测试守住。

**轻量级 DDD**，只取五样，也是课程要学生理解的五样：

1. **领域建模**：实体、值对象、业务规则放在 domain 里，用业务的名字。
2. **模块边界**：模块之间只通过约定的入口互相调用（第三节）。
3. **依赖倒置**：domain 定义接口（仓储、外部系统的端口），infrastructure 实现。
4. **事务边界放在 application**（第四节）。
5. **业务规则封装在 domain**：状态能怎么变、金额怎么算、什么情况算违规，都写在 domain，不散在 Controller 和 SQL 里。

不上的：

- 聚合根的完整规则、工厂、领域服务和应用服务的严格区分；
- CQRS、事件溯源、六边形架构的全套命名；
- 微服务。

**少转换**：只在边界上转换。

- 边界只有两处：HTTP 的请求和响应（interfaces 的 DTO），以及外部系统的 JSON（infrastructure 的适配器）。
- domain 的实体可以直接带 MyBatis-Plus 的表映射注解（`com.baomidou.mybatisplus.annotation.*`）当持久化对象，不另建 DO，也不写 Entity 和 DO 之间的转换。这是有意的取舍：domain 对 MyBatis-Plus 的注解有一点依赖，换来少一层转换。
- application 的接口直接用 domain 的值对象和实体做参数和返回值，不为了分层再包一层。

## 二、包结构

```
src/main/java/com/fairdrop/
├── <模块>/
│   ├── interfaces/      # 入口：Controller、定时任务、MQ 监听；HTTP 的请求和响应 DTO
│   ├── application/     # 用例和事务边界；给别的模块用的接口也放这里
│   ├── domain/          # 实体、值对象、枚举、业务规则、领域事件、仓储和外部端口的接口
│   └── infrastructure/  # 仓储实现、MyBatis Mapper、Redis、MQ、外部系统适配器、装配
├── common/              # 全局的异常、错误码、分页；不放业务
├── config/              # 全局配置，比如 ClockConfig 提供的 Clock
├── auth/                # 登录：UserContext、@PublicApi、拦截器
└── bench/、dev/         # 只在 bench、dev profile 下有的接口和种子数据
```

common、config、auth 是全局基础设施。新模块可以直接用 `auth.UserContext`、`auth.PublicApi`、`config` 里的 `Clock`、`common` 的异常和分页，不算跨模块。

| 层 | 放什么 | 不放什么 |
|---|---|---|
| interfaces | Controller、`@Scheduled` 任务、`@RabbitListener`；请求和响应 DTO；参数校验 | 业务判断、事务、SQL |
| application | 一个用例一个方法；`@Transactional` 和 `TransactionTemplate`；调 domain 的规则和仓储接口；发领域事件；给别的模块用的接口；`@ConfigurationProperties` 配置类 | SQL、HTTP 细节、Redis 命令 |
| domain | 实体（可以带表映射注解）、值对象（record）、状态枚举和迁移规则、领域服务、领域事件（record）、仓储接口、外部端口接口 | Spring Web、MyBatis Mapper 和 Wrapper、Redis、AMQP、HTTP 客户端 |
| infrastructure | 仓储实现和 Mapper（条件更新的 SQL 在这里）、Redis 和 Lua、MQ 发送、外部系统适配器、`@Configuration` 装配 | 业务规则 |

**依赖方向**：interfaces → application → domain ← infrastructure；infrastructure 还可以依赖 application。

- domain 不依赖其他三层。
- application 不 import infrastructure，通过 domain 或 application 里定义的接口用它。
- infrastructure 可以依赖 application 和 domain：读配置类，实现 application 或 domain 里定义的接口。
- **配置类放 application。** `@ConfigurationProperties` 的类只是带类型的配置，不含技术细节，application 直接用。domain 要用配置值的（比如网关的准入检查），由 infrastructure 的 `@Configuration` 读配置、建好 domain 对象作为 bean 注入，domain 不 import 配置类。
- domain 可以用的框架只有这几样，其他一律不用：
  - `com.baomidou.mybatisplus.annotation.*`：表映射注解；
  - `com.baomidou.mybatisplus.extension.handlers.*`：JSON 列在 `@TableField(typeHandler = …)` 里引用的类型处理器；
  - `com.fasterxml.jackson.databind.JsonNode`：JSON 列的值（比如调用记录的 `output_summary`、校验的 `fields`），只当数据用；
  - `org.springframework.stereotype.*`：让无状态的领域服务能注入。

**定时任务和线程池**（11-30 定，#26 审查时发现）：

- `@EnableScheduling` 只在 `config/SchedulingConfiguration` 写一次（#25 加的）。全局的调度线程池用 Spring Boot 自动配置的 `taskScheduler`，线程数在 `application.yml` 的 `spring.task.scheduling.pool.size` 设（默认 1 太少），线程名前缀 `scheduling-`。
- 各模块只在 interfaces 写 `@Scheduled`，不写 `scheduler = …`，不建 `TaskScheduler`、`ScheduledExecutorService` 类型的 bean。容器里只要有一个这样的 bean，Spring Boot 就不建默认的 `taskScheduler`（`TaskSchedulingConfigurations` 上的 `@ConditionalOnMissingBean`），别的模块没写名字的 `@Scheduled` 都会跑到它上面。
- 要隔离的模块（任务会等外部、会跑很久）用自己的线程池：在组件里自己建，`@PreDestroy` 里关，照 `BrokerConfirmPublisher` 的写法；不注册成 `Executor` 类型的 bean（会让 Spring Boot 不建默认的 `applicationTaskExecutor`）。`@Scheduled` 方法只把这一轮交给它就返回；同一个任务上一轮还没跑完，这一轮跳过。
- 要隔离的模块加一条测试：任务跑在自己线程池的线程上，`DrawSchedule` 的任务仍在 `scheduling-` 线程上。

**架构测试**（硬性要求，只管新模块；11-30 定，要改成建议由协调人或主人定）：每个新模块带一个 ArchUnit 测试（`com.tngtech.archunit:archunit-junit5`，test 范围；第一个用到的模块加依赖），审查时看它过没过。只查两条：

1. `<模块>.domain` 不依赖本模块的其他三层，不依赖上面列出的以外的框架包；
2. 别的模块不 import `<模块>.infrastructure`。

下面这些也是规矩，但不写进测试，审查时人工看：

- application 不 import infrastructure；
- 别的模块只用 `<模块>.application` 和说明里列出的 domain 类型（枚举、值对象、事件）；
- 不引入新的环（第三节）。

不写进测试的原因：白名单要按模块列，每加一个对外类型就得改测试；drop、draw 这类没分层的模块也没法用「只能用 application」来查。

## 三、模块之间怎么调用

只有三种入口：

1. **对方 application 里的接口**。参数和返回值用对方 application 里的 record，或者对方 domain 里的值对象、枚举。不传仓储，不传 Mapper。
2. **对方 domain 里定义的领域事件**。
3. **对方定义的扩展点**：被调用的模块定义接口，后做的模块实现，比如发布前检查。这是依赖倒置在模块之间的用法。

**表**：每张表只属于一个模块，只有这个模块的 infrastructure 读写它。

- 别的模块要数据，调这个模块 application 里的接口。
- 别的模块给这张表加了列，在说明里写明这些列由谁写；写这些列的 SQL 放在加列的那个模块的 infrastructure 里。
- 例外：bench 脚本、对账和审计脚本可以直接查任何表。bench 专用接口可以在 `fairdrop_bench` 直接写测试数据。迁移文件和 `schema.sql` 不算访问。
- 例外：`fd_drop_sku.price_cents` 由 payment 的迁移加，读写却在 drop 的代码里（主人 11-30 定）。草稿的款式由 drop 的表单整组替换，价格是款式的一部分；放到 payment 写，建草稿就要分两步。见 `build/payment.md` 第 15 节。

**领域事件**：

- 事件是 record，放在发布方的 domain 里，由 application 用 `ApplicationEventPublisher` 发。
- 监听方写在自己的 application 层：
  - 要和发布方在同一个事务里生效的，用 `@TransactionalEventListener(phase = BEFORE_COMMIT)`；
  - 提交以后才做的（发 MQ、清缓存、通知），用 `AFTER_COMMIT`。
- 事件不用来否决对方的操作，要否决（比如发布门槛）用扩展点。
  - Spring 的同步监听和 `BEFORE_COMMIT` 监听其实也在发布方的事务里跑，抛异常也会回滚，也能用 `@Order` 排序，所以不是「事件做不到」。
  - 不用它是因为语义：事件的意思是「这件事已经发生了」，监听方让发布方回滚，发布方的成败就取决于它不知道的模块。扩展点是发布方在接口上写明「我在这里问你们，你们可以拒绝」，读发布代码的人一眼能看到。
- 要可靠送达的（进程挂了也不能丢），用 Outbox（payment 建消息表）。

**还没分层的现有模块**（drop、registration、store、user、auth、skin；draw 合并后也按这个对待，见第七节）：

- 它们的 `*Service`、`*QueryService` 当作 application 接口用；它们的实体可以当只读的值用。
- 不用它们的 Mapper，不直接查它们的表。
- 要的方法没有，就在对方包里加一个方法，PR 里写明。

**新代码不引入新的环。** 模块之间的依赖方向以 `_deps.json` 的 `deps` 为准，再加上扩展点的方向（实现方依赖定义方）。

- main 上已经有两个环：
  - drop ↔ registration：`AdminDropService` import `RegistrationGate`，registration 有 8 个文件 import drop；
  - drop ↔ skin：`skin/EligibilityPolicy` import `drop.Drop`，drop 有 3 个文件 import skin。
- 这两个环在 D13 的重构里一起打断。在那之前，不要在架构测试里加 `slices().should().beFreeOfCycles()`，会全红。

## 四、事务边界

- `@Transactional` 和 `TransactionTemplate` 只出现在 application。现有模块的 Service 本来就相当于 application。
- domain 不开事务；infrastructure 的仓储方法不自己开事务，由 application 决定。
- 事务里不做这些事：调模型、调外部 HTTP、等 broker 确认、sleep。
- **状态迁移的写法**（项目的「状态只用条件更新推进」和 DDD 的结合）：
  - domain 定规则：哪个状态能到哪个状态、要满足什么条件（比如没过期）。写在状态枚举或实体里，测试不用起 Spring。
  - infrastructure 执行：`UPDATE … SET status = :to WHERE id = :id AND status = :from AND <条件>`。
  - application 处理结果：影响 0 行，说明别人先改了，翻成业务错误码或幂等返回。
  - 不先查出实体、改字段、再整体保存。
- **依赖超时一律回 503 `SERVICE_BUSY` 加 `Retry-After`**（dep-timeouts，11-30 定，详见 `build/dep-timeouts.md`）：
  - Redis 命令超时、连不上、切主时的只读和加载中，MySQL 连接池等不到连接，都回 503，`code = SERVICE_BUSY`，带 `Retry-After`（整数秒），不回 500。具体认哪些异常见 dep-timeouts 第 3 节。
  - `common` 的全局异常处理沿 cause 链统一分类（`DependencyFailures`）。HTTP 请求链路上，不要为了翻成 503 去 catch，往上抛就行。有意降级、要自己接住的，在模块说明里写明：后台消费者和定时任务（登记的写库退避、fcfs 的消费者碰到 Redis 出错放回队列），鉴权拦截器，fcfs 的「订单生成中」。要判断是不是依赖暂时不可用，调 `DependencyFailures.classify`，不自己按类名列。
  - 503 告诉调用方：这次可能没生效，也可能生效了一部分，过 `Retry-After` 秒可以再试。默认不保证同样的请求重试安全，前端对写操作不自动重试；要前端自动重试的接口，模块说明里写明它为什么重试安全（去重、幂等键、条件更新），比如登记、fcfs 的抢购。
  - 死锁、锁等待超时不算，照旧 500：它们说明事务之间有冲突，要在模块里处理。
  - 拦截器、过滤器这类挡在前面的组件，依赖超时时也回 503，不能回成 401、403：前端见了 401 会清登录态。拦截器抛的异常经过 `@RestControllerAdvice`；过滤器抛的不经过，会走 Tomcat 的 `/error`，所以过滤器自己调 `DependencyFailures.classify`，照 `LoginRequiredInterceptor` 的写法直接写 503。
  - 要调用方过一会儿再试的 503 都带 `Retry-After`（比如 fcfs 的 `SALE_NOT_READY`）；不带的 503（比如短信没配）前端不重试。前端只按「503 加 `Retry-After`」判断，不按错误码一个个列。

## 五、设计模式

**规矩**：

- 每份模块说明有一节「用到的模式」，一行写一处：
  - 用的是什么模式；
  - 用在哪个类；
  - 为什么用；
  - 不用的话代码会变成什么样。
- 学生面试时要讲得出来，所以每一条都要能用一两句话说清楚。说不出「不用会怎样」的，就不用。
- 说明里再写「考虑过但不用的」，同样写理由：判断什么时候不用，也是要教的。
- Codex 照说明实现，类名可以改，模式和理由不能改。要改，写进 PR 的「说明里的缺口」。
- `changes/<模块 id>.md` 里也写一节「用到的模式」，给写课程的人用。
- 审查会对着这一节看代码。

**协调人列的几处，判断如下：**

| 场景 | 用什么 | 判断 | 哪个模块 |
|---|---|---|---|
| drand 和固定随机数两种来源 | 策略：`BeaconSource` 两个实现；drand 那个同时是适配器 | 合适。draw-core 已经有接口和 `FixedBeacon`，draw-api 加 `DrandBeacon` | draw-core、draw-api |
| 订单状态机 | 迁移规则表：`OrderStatus` 写明允许的迁移和条件，仓储做条件更新。不用一态一类的状态模式 | 订单的每个状态没有自己的行为，只有「能不能去哪」。一态一类全是空壳，而且条件更新还得在 SQL 里做一遍 | payment |
| 网关的限流、预算、熔断、降级 | 准入检查用责任链（过滤器链的形式，全部通过才放行）；重试和预算在一个循环里显式写；不用装饰器 | 两种关注点交错在一个循环里：幂等、熔断准入、并发是「每次调用」的事，在重试循环外面；预算预留、结账、熔断计数是「每次请求」的事，在循环里面。装饰器只能包在一层：包在外面够不到循环里，包在里面看不到整次调用。详见 `ai-gateway.md` 第 23 节 | ai-gateway |
| 黄牛帖先规则、再模型、最后人审 | 责任链 | 合适：每一环要么下结论，要么往后传；模型不可用时跳过一环，就是降级 | ai-moderation |
| 发售变更通知 | 领域事件（观察者） | 合适。draw-core 的 `DropChangeNotifier` 已经发 Spring 事件，cache 以后监听 | draw-core、cache |
| drand、支付渠道、dsh | 适配器：端口接口放 domain，实现放 infrastructure | 合适 | draw-api、payment、ai-cs |
| 资格条件 | 规格模式 | 现在不合适。潮玩的资格只有「实名」一条，`skin.EligibilityPolicy` 已经是策略。有了能组合的多个条件再说，比如场景包装章里的学号加院系 | 暂不 |
| 消息表 | Outbox | 合适 | payment |

**另外加的两处：**

| 场景 | 用什么 | 哪个模块 |
|---|---|---|
| 发布事务里的步骤、公示文件加一节 | 扩展点（依赖倒置）：drop 定义 `PublishHook`（签名见第七节）、draw 定义 `PublicationSection`，draw 和 ai-rule 实现 | draw-layering、ai-rule；ai-moderation 的开抽前检查同理 |
| 公告的逐项比对 | 策略：每类字段一个比对规则 | ai-rule |

各模块具体用哪些，以模块说明的「用到的模式」一节为准。

## 六、现有代码：现在不动（D13，11-30 定）

**现状**（main，11-30）：

- 按功能分了包，包里没分层：
  - auth 13 个类，drop 12 个，registration 32 个，skin 11 个，store 7 个，user 8 个；
  - Controller、Service、Mapper、实体都在同一层。
- 课程里有 29 个文件引用了这些类的路径，其中引用 registration 的有 500 多处。
- 测试 45 个文件，按同样的包放。

**现在不搬**（11-30 照建议定了）。理由：

1. 在做的 PR 都在改这些包：bench-scaffold #10，draw-core #11 改了 drop、skin、bench、dev。现在搬，这些 PR 都要大面积解冲突。
2. 课程第 1–12 章的代码摘录、文件路径都按现在的包写，搬一次课程要跟着改几十个文件。
3. 只搬包、不改行为，也要逐个审查：registration 有并发和故障注入测试，搬动的审查成本不低。

**什么时候搬：**

- 主线模块（到 ai-cs）都合进来以后，单独一个重构 PR：只搬包、不改行为，测试数不变。课程同步改。
- 搬之前，新模块调现有模块照第三节的过渡规则。
- 要不要把这次重构写成课程的一章（比如「把功能包整理成四层」），以后再定（11-30）。写的话，前面的章节保留平铺的写法，这一章正好讲为什么要分层、边界怎么划、搬的时候怎么保证行为不变。比一开始就讲分层更好懂，也是学生能讲的一段经历。

## 七、draw-core（PR #11）合并后要调的跨模块部分（D14，11-30 定）

draw-core 写在这份约定之前，正在审，这次不要求它改。合进来以后马上做一个小 PR（模块 id draw-layering），**只处理跨模块的部分，不改行为**。

**draw 内部先不分四层**，照第三节「还没分层的现有模块」对待，和 D13 一起搬。draw-api、payment、ai-rule 现在 import 的仍是 `com.fairdrop.draw.X`。不顺便分层的原因：

- draw 的 SQL 都是 `JdbcClient` 直接写在 `DrawRoster`、`DrawRunner`、`DrawPublication`、`DrawConfiguration` 里。照第二节分层，就要把 SQL 抽进 infrastructure 的仓储、在 domain 定仓储接口，是两三天的工作，不是「只搬包」。
- D13 搬包时所有模块一起改 import，本来就要改一次。

**现状**（PR #11 的 `257b94a`，11-30 审查时逐个核对过）：

| # | 跨模块访问 | 在哪 | 怎么处理 |
|---|---|---|---|
| 1 | 用 drop 的 Mapper 读发售 | `AdminDrawController`、`DrawRoster` 用 `DropMapper`；`DrawConfiguration` 用 `DropSkuMapper` | 改成调 drop 的方法 |
| 2 | 写 `fd_drop` 上 draw 加的三列 | `DrawConfiguration.save` 写 `config_snapshot`、`config_hash`、`draw_freeze_at` | 保留：第三节允许加列的模块写自己的列 |
| 3 | 改 `fd_drop.status` | `DrawRunner` 公布时 `UPDATE fd_drop SET status='DRAWN' WHERE id=? AND status='PUBLISHED'` | drop 加 `markDrawn` |
| 4 | 直接读 `fd_drop` | `DrawRunner` 三条 SQL JOIN `fd_drop`：找到期的发售、找待办、读 `config_snapshot` | 改成调 drop 的方法，或者只用 draw 自己的列 |
| 5 | 锁发售行 | `DrawRoster.lock` 用 #11 新加的 `DropMapper.lockById`（`SELECT … FOR UPDATE`）。`DrawRunner` 的注释写明「先锁发售，再锁抽签，与取消和冻结的顺序相同」 | drop 加一个在调用方事务里锁发售行的方法 |
| 6 | 读 registration 的表 | `RegistrationCursor` 在 draw 包里流式读 `fd_registration` | 搬进 registration |
| 7 | drop import draw | `AdminDropService.publish` 在发布事务里调 `DrawConfiguration.pin`；`bench/BenchController`、`dev/DevDataInitializer` 也直接调 `pin` | `PublishHook` |
| 8 | drop 碰 draw 的表 | #11 在 `DropMapper` 加的 `benchClose`：查 `fd_draw`（`NOT EXISTS`），还把 draw 的列 `config_hash` 置空 | 拆成两半，同一个事务：drop 改截止时间，draw 置空哈希 |
| 9 | skin import draw | #11 让 `skin.QuotaBucketing.quotaOf` 收 `draw.DropConfigSnapshot`，draw 又 import `skin.SkinRegistry`：draw ↔ skin 是 #11 新加的环。drop 本来就 import skin，只打断 drop → draw 的话，drop → skin → draw → drop 还在（写 draw-layering 说明时补的） | `quotaOf` 改收 skin 自己的类型 |

`DropConfigSnapshot.of(Drop, List<DropSku>)` 收 drop 的实体，第三节允许把没分层模块的实体当只读值用，不单列。但构造入口只留一个 `of(PublishingDrop, …)`：发布、bench 重新固定、ai-rule 校验草稿都从它算，免得两条路径算出的哈希对不上（`build/draw-layering.md` 4.3）。

**draw-layering 做这几件：**

1. 用 `PublishHook` 打断 drop → draw 的 import（第 7 处）。签名见下面。draw 实现它来固定快照，`AdminDropService` 不再 import draw。
2. drop 加两个方法，都加入调用方的事务、不另开事务：
   - `markDrawn(dropId)`：条件更新 PUBLISHED → DRAWN，替换 `DrawRunner` 里那条 UPDATE（第 3 处）；
   - 在调用方事务里锁发售行、返回只读值，替换 `DrawRoster` 直接用 `DropMapper.lockById`（第 5 处）。先锁发售、再锁抽签的顺序不变，否则冻结和取消之间可能出并发问题。
   - 其他读 drop 的地方（第 1 处）改成调 drop 的 `DropQueryService`、`AdminDropService`，缺的方法在 drop 里加。
3. `RegistrationCursor` 搬进 registration，由 registration 提供「按发售流式读登记」的方法，draw 的 `EntrySource` 适配它（第 6 处）。10 万条用游标流式读的做法不变，只是 SQL 归 registration。
4. `DrawRunner` 里 JOIN `fd_drop` 的三条 SQL（第 4 处）：改成调 drop 的方法，或者只用 draw 自己的列（`fd_drop` 上 draw 加的三列、`fd_draw`）。
5. `benchClose` 拆成两半（第 8 处）：drop 只改 `closes_at`，draw 只置空 `config_hash`。draw 的 `closeForBench` 在一个事务里锁发售行、查冻结、调 drop 改截止时间、置空哈希，bench 只调它，测试也能直接测到。整条搬到哪边，都会让一个模块写另一个模块的列。
6. bench 和 dev 的种子数据：`BenchController.create`、`DevDataInitializer` 直接插已发布的发售，改成调 draw 给出的固定快照方法 `pinPublished(dropId)`。不走钩子链（种子没有公告，ai-rule 的门槛会拒），也不绕开 draw 直接写那三列。
7. 加一个架构测试：draw 直接和间接依赖的模块（drop、registration、skin、auth、common、config、user）都不 import draw，防止环回来。
8. `skin.QuotaBucketing.quotaOf` 改收 skin 自己的「款式 id → 名额」类型，draw 从快照转过去（第 9 处）。

每一条落到哪个类、哪个方法，见 `build/draw-layering.md`。

估时一到两天。

**`PublishHook` 的约定**（只在这里定一次，draw-layering 和 ai-rule 都照这个写）：

```java
// com.fairdrop.drop（drop 分层以后放 drop.application）
public interface PublishHook {
    /**
     * 在 AdminDropService.publish 的事务里调用：草稿条件更新成 PUBLISHED、checkPublishable 通过以后，
     * 事务提交之前。提交以后才预热登记窗口（现状）。
     * 抛 BizException 就回滚整个发布，错误码原样回给前端。
     * 不能调模型、不能发外部 HTTP（第四节）。
     * 必须加入发布事务，不能 REQUIRES_NEW：新事务改 fd_drop 或锁发售行，会等外层持有的锁到超时。
     * 要锁自己的表时，发售行在前、自己的行在后；别的事务同时锁两者也照这个顺序，免得和发布事务成环。
     */
    void onPublishing(PublishingDrop drop);
}

/** drop 给出的只读视图，用发布事务里刚读出的行建。 */
public record PublishingDrop(long id, String skin, LocalDateTime opensAt, LocalDateTime closesAt,
                             LocalDateTime drawAt, int paymentWindowMinutes, List<Sku> skus) {
    public record Sku(long id, String name, int totalQuota, int priceCents) {}
}
```

- 实现类用 `@Order` 排序：draw 固定快照是 100，ai-rule 的发布门槛是 200，以后的实现往后排。
- 放在 `checkPublishable` 之后，所以截止时间已过这类错误先回原来的错误码。
- draw 的 `DropConfigSnapshot` 从 `PublishingDrop` 算，不收 `Drop` 实体。
- 谁建：draw-layering 排在 ai-rule 前面（D14），由 draw-layering 建，ai-rule 只实现。

**`CancelHook` 的约定**（11-30 协调人加，PR #11 审查 S1；draw-api 建并实现，draw-layering 已经派出，不往它里面加）：

```java
// com.fairdrop.drop（drop 分层以后放 drop.application）
public interface CancelHook {
    /**
     * 在 AdminDropService.cancel 的事务里调用：发售行已经锁住、状态是 DRAFT 或 PUBLISHED，
     * 条件更新成 CANCELLED 之前。抛 BizException 就不取消，错误码原样回给前端。
     * 其余约定同 PublishHook：加入取消事务，不能 REQUIRES_NEW；发售行在前、自己的行在后；不调模型、不发外部 HTTP。
     */
    void onCancelling(CancellingDrop drop);
}

/** reason 是管理员填的原因，没填是 null。 */
public record CancellingDrop(long id, String skin, DropStatus status, String reason) {}
```

- draw 的实现排 100：名单承诺以后，只有这一轮随机数产生以前才能取消，取消记录进公示日志（`build/draw-api.md` 第 23 节）。排在 draw 后面的钩子仍在同一事务里运行，此时 draw 已判过取消截止时间，这些钩子不能等锁、不能做耗时的事。
- 请求体（可选的 `reason`）和事务也由 draw-api 加（`build/draw-api.md` 23.2）。

## 八、说明和审查怎么体现

- 每份模块说明加两节：
  - **包结构和对外接口**：四层各放哪些类；给别的模块用的接口是哪几个；用到别的模块的哪些接口，现状是什么；
  - **用到的模式**：照第五节的格式。
- `_process.md` 第五节的审查清单加了一项「分层和模块边界」。
- `changes/<模块 id>.md` 加一节「用到的模式」。
