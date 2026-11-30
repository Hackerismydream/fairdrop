# 架构约定：模块化单体、轻量级 DDD、设计模式

主人 11-30 加的要求。主人的原话是参考，「设计的时候注意一下即可」，所以这份约定定的是方向和几条能检查的规矩，不是一整套 DDD。

适用范围：

- **新模块**（draw-api、payment、fcfs、ai-gateway、ai-rule、ai-moderation、ai-cs，以及以后的 pickup、cache）：照这份做。模块说明里写清楚分层和用到的模式，审查按这份看。
- **现有代码**（auth、drop、registration、skin、store、user 等）：现在不动，见第六节。
- **draw-core（PR #11）**：写在这份之前，不要求它改，见第七节。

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
│   └── infrastructure/  # 仓储实现、MyBatis Mapper、Redis、MQ、外部系统适配器、配置和装配
└── common/              # 全局的异常、错误码、分页、时钟；不放业务
```

| 层 | 放什么 | 不放什么 |
|---|---|---|
| interfaces | Controller、`@Scheduled` 任务、`@RabbitListener`；请求和响应 DTO；参数校验 | 业务判断、事务、SQL |
| application | 一个用例一个方法；`@Transactional` 和 `TransactionTemplate`；调 domain 的规则和仓储接口；发领域事件；给别的模块用的接口 | SQL、HTTP 细节、Redis 命令 |
| domain | 实体（可以带表映射注解）、值对象（record）、状态枚举和迁移规则、领域服务、领域事件（record）、仓储接口、外部端口接口 | Spring Web、MyBatis Mapper 和 Wrapper、Redis、AMQP、HTTP 客户端 |
| infrastructure | 仓储实现和 Mapper（条件更新的 SQL 在这里）、Redis 和 Lua、MQ 发送、外部系统适配器、`@ConfigurationProperties` 和 `@Configuration` | 业务规则 |

**依赖方向**：interfaces → application → domain ← infrastructure。

- domain 不依赖其他三层。
- application 不 import infrastructure，通过 domain 的接口用它。
- domain 可以用的框架只有这几样，其他一律不用：
  - `com.baomidou.mybatisplus.annotation.*`：表映射注解；
  - `com.baomidou.mybatisplus.extension.handlers.*`：JSON 列在 `@TableField(typeHandler = …)` 里引用的类型处理器；
  - `com.fasterxml.jackson.databind.JsonNode`：JSON 列的值（比如调用记录的 `output_summary`、校验的 `fields`），只当数据用；
  - `org.springframework.stereotype.*`：让无状态的领域服务能注入。

**架构测试**：每个新模块带一个 ArchUnit 测试（`com.tngtech.archunit:archunit-junit5`，test 范围；第一个用到的模块加依赖）。查三条：

1. `<模块>.domain` 不依赖本模块的其他三层，不依赖上面列出的以外的框架包；
2. `<模块>.application` 不依赖 `<模块>.infrastructure`；
3. 别的模块只用 `<模块>.application` 和说明里列出的 domain 类型（枚举、值对象、事件）。

## 三、模块之间怎么调用

只有三种入口：

1. **对方 application 里的接口**。参数和返回值用对方 application 里的 record，或者对方 domain 里的值对象、枚举。不传仓储，不传 Mapper。
2. **对方 domain 里定义的领域事件**。
3. **对方定义的扩展点**：被调用的模块定义接口，后做的模块实现，比如发布前检查。这是依赖倒置在模块之间的用法。

**表**：每张表只属于一个模块，只有这个模块的 infrastructure 读写它。

- 别的模块要数据，调这个模块 application 里的接口。
- 别的模块给这张表加了列，在说明里写明这些列由谁写；写这些列的 SQL 放在加列的那个模块的 infrastructure 里。
- 例外：bench 脚本、对账和审计脚本可以直接查任何表。迁移文件和 `schema.sql` 不算访问。

**领域事件**：

- 事件是 record，放在发布方的 domain 里，由 application 用 `ApplicationEventPublisher` 发。
- 监听方写在自己的 application 层：
  - 要和发布方在同一个事务里生效的，用 `@TransactionalEventListener(phase = BEFORE_COMMIT)`；
  - 提交以后才做的（发 MQ、清缓存、通知），用 `AFTER_COMMIT`。
- 事件不用来否决对方的操作。要否决（比如发布门槛），用扩展点：扩展点有返回值、有顺序、在对方的事务里。
- 要可靠送达的（进程挂了也不能丢），用 Outbox（payment 建消息表）。

**还没分层的现有模块**（drop、registration、store、user、auth、skin）：

- 它们的 `*Service`、`*QueryService` 当作 application 接口用；它们的实体可以当只读的值用。
- 不用它们的 Mapper，不直接查它们的表。
- 要的方法没有，就在对方包里加一个方法，PR 里写明。

**不许循环依赖。** 模块之间的依赖方向以 `_deps.json` 的 `deps` 为准，再加上扩展点的方向（实现方依赖定义方）。

## 四、事务边界

- `@Transactional` 和 `TransactionTemplate` 只出现在 application。现有模块的 Service 本来就相当于 application。
- domain 不开事务；infrastructure 的仓储方法不自己开事务，由 application 决定。
- 事务里不做这些事：调模型、调外部 HTTP、等 broker 确认、sleep。
- **状态迁移的写法**（项目的「状态只用条件更新推进」和 DDD 的结合）：
  - domain 定规则：哪个状态能到哪个状态、要满足什么条件（比如没过期）。写在状态枚举或实体里，测试不用起 Spring。
  - infrastructure 执行：`UPDATE … SET status = :to WHERE id = :id AND status = :from AND <条件>`。
  - application 处理结果：影响 0 行，说明别人先改了，翻成业务错误码或幂等返回。
  - 不先查出实体、改字段、再整体保存。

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
| 网关的限流、预算、熔断、降级 | 准入检查用责任链；重试和预算在一个循环里显式写；不用装饰器 | 装饰器每层只看得到一次 HTTP 请求，预算和调用记录要跨一次调用的所有重试，装饰器拿不到。理由详见 `ai-gateway.md` 第 23 节 | ai-gateway |
| 黄牛帖先规则、再模型、最后人审 | 责任链 | 合适：每一环要么下结论，要么往后传；模型不可用时跳过一环，就是降级 | ai-moderation |
| 发售变更通知 | 领域事件（观察者） | 合适。draw-core 的 `DropChangeNotifier` 已经发 Spring 事件，cache 以后监听 | draw-core、cache |
| drand、支付渠道、dsh | 适配器：端口接口放 domain，实现放 infrastructure | 合适 | draw-api、payment、ai-cs |
| 资格条件 | 规格模式 | 现在不合适。潮玩的资格只有「实名」一条，`skin.EligibilityPolicy` 已经是策略。有了能组合的多个条件再说，比如场景包装章里的学号加院系 | 暂不 |
| 消息表 | Outbox | 合适 | payment |

**另外加的两处：**

| 场景 | 用什么 | 哪个模块 |
|---|---|---|
| 发布事务里的步骤、公示文件加一节 | 扩展点（依赖倒置）：drop 定义 `PublishHook`、draw 定义 `PublicationSection`，draw 和 ai-rule 实现 | draw-layering、ai-rule；ai-moderation 的开抽前检查同理 |
| 公告的逐项比对 | 策略：每类字段一个比对规则 | ai-rule |

各模块具体用哪些，以模块说明的「用到的模式」一节为准。

## 六、现有代码：建议现在不动（待定 D13）

**现状**（main，11-30）：

- 按功能分了包，包里没分层：
  - auth 13 个类，drop 12 个，registration 32 个，skin 11 个，store 7 个，user 8 个；
  - Controller、Service、Mapper、实体都在同一层。
- 课程里有 29 个文件引用了这些类的路径，其中引用 registration 的有 500 多处。
- 测试 45 个文件，按同样的包放。

**建议：现在不搬。** 理由：

1. 在做的 PR 都在改这些包：bench-scaffold #10，draw-core #11 改了 drop、skin、bench、dev。现在搬，这些 PR 都要大面积解冲突。
2. 课程第 1–12 章的代码摘录、文件路径都按现在的包写，搬一次课程要跟着改几十个文件。
3. 只搬包、不改行为，也要逐个审查：registration 有并发和故障注入测试，搬动的审查成本不低。

**什么时候搬：**

- 主线模块（到 ai-cs）都合进来以后，单独一个重构 PR：只搬包、不改行为，测试数不变。课程同步改。
- 搬之前，新模块调现有模块照第三节的过渡规则。
- 建议主人考虑：把这次重构写成课程的一章，比如「把功能包整理成四层」。前面的章节保留平铺的写法，这一章正好讲为什么要分层、边界怎么划、搬的时候怎么保证行为不变。比一开始就讲分层更好懂，也是学生能讲的一段经历。

## 七、draw-core（PR #11）要调成什么样（待定 D14）

draw-core 写在这份约定之前，正在审，这次不要求它改。下面是合进来以后要调的样子。

**现状**（PR #11 的工作区，11-30 看的）：

- `com.fairdrop.draw` 一个平铺的包，16 个类。
- 有四处跨模块直接访问：
  1. `AdminDrawController`、`DrawConfiguration`、`DrawRoster` 直接用 drop 的 `DropMapper`、`DropSkuMapper`；`DrawConfiguration.pin` 直接写 `fd_drop` 的 `config_snapshot`、`config_hash`、`draw_freeze_at` 三列；`DrawRoster` 改 `fd_drop.status`；
  2. `RegistrationCursor` 在 draw 包里，直接流式读 registration 的表 `fd_registration`；
  3. `DropConfigSnapshot.of(...)` 收的是 drop 的实体 `Drop`、`DropSku`；
  4. **drop 和 draw 互相依赖**：drop 的 `AdminDropService.publish` 在发布事务里直接调 draw 的 `DrawConfiguration.pin` 固定快照（`bench/BenchController`、`dev/DevDataInitializer` 也直接调），而 draw 又 import drop 的 Mapper 和实体。

**目标：**

| 层 | 放哪些类 |
|---|---|
| interfaces | `AdminDrawController`、`PublicDrawController`、`DrawSchedule`（定时任务也是入口） |
| application | `DrawRunner`、`DrawRoster`（冻结）、`DrawPublication`（公布）、`DrawConfiguration`（算快照：拆成只算不写和算了再写两个方法，给 ai-rule 用） |
| domain | `DrawAlgorithm`、`DrawCommitment`、`DropConfigSnapshot`、端口 `BeaconSource`、`EntrySource`、`CommitLog` 的接口、抽签状态和迁移规则 |
| infrastructure | `DrawBatchMapper`、`CommitLog` 的实现、`FixedBeacon`、`DrawProperties` 和装配；`fd_drop` 上三列的写入（draw 加的列，归 draw 写） |

**四处跨模块访问改成：**

1. drop 的数据和状态：
   - 读：调 drop 的 `DropQueryService`、`AdminDropService`，缺的方法在 drop 里加；
   - 改 `fd_drop.status`（发售归 drop）：调 drop 里新加的方法，比如 `AdminDropService.markDrawn(dropId)`，条件更新在 drop 里做。
2. `RegistrationCursor` 搬进 registration，由 registration 提供「按发售流式读登记」的接口。draw 的 `EntrySource` 适配到这个接口。10 万条用游标流式读的做法不变，只是 SQL 归 registration。
3. `DropConfigSnapshot.of` 改成收 draw 自己定义的输入，或者 drop 提供的只读视图，不收 drop 的实体。
4. 打断 drop → draw 这条边：drop 定义扩展点 `PublishHook`（发布事务里、草稿条件更新成 PUBLISHED 以后依次调用，抛 `BizException` 就回滚整个发布），draw 实现它来固定快照，`AdminDropService` 不再 import draw。bench 和 dev 的种子数据走正常的发布方法，或者调 draw 的 application 方法，不直接调 `pin`。ai-rule 的发布门槛实现同一个扩展点（`ai-rule.md` 第 12 节）。

**建议：单独一个小 PR（模块 id 暂定 draw-layering），不放进 draw-api。**

- 时间：draw-core 合进来以后马上做，在 draw-api、payment、ai-rule 开工之前合。
- 理由：
  1. 这三个模块都要 import draw 的类（`DropConfigSnapshot`、`BeaconSource`、`DrawConfiguration`）。先把位置定下来，三个 PR 就不用跟着改 import。
  2. 只搬包加改四处访问，行为不变，测试数不变，审查只看「有没有改行为」。和 draw-api 的新功能混在一起，搬包的 diff 会盖住新功能的 diff。
  3. 改动量估计一天以内。
- 代价：draw-api、payment、ai-rule 要多等一个小 PR。
- 不同意单独做的话，退而求其次：放进 draw-api 的第一个提交，draw-api 的 PR 里分开列出。

## 八、说明和审查怎么体现

- 每份模块说明加两节：
  - **包结构和对外接口**：四层各放哪些类；给别的模块用的接口是哪几个；用到别的模块的哪些接口，现状是什么；
  - **用到的模式**：照第五节的格式。
- `_process.md` 第五节的审查清单加了一项「分层和模块边界」。
- `changes/<模块 id>.md` 加一节「用到的模式」。
