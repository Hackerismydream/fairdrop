# 产品文档

这个目录写整个产品要做什么、库表和架构怎么设计，包括还没写的部分。怎么把项目跑起来、每个接口怎么用、压测数字和已知的不足，以仓库根目录的 [README](../README.md) 为准。

## 文件

| 文件 | 内容 |
|---|---|
| [requirements.md](requirements.md) | 需求分析：业务背景和三种玩法、现实里的规则出处、角色、需求清单（带编号）、用户故事、主流程和状态图、非功能需求、三个外壳的差异、不做什么、待定的问题 |
| [database.md](database.md) | 库表设计：约定、现有 5 张表的字段和设计理由、对现有表的变更、计划中各模块的表、ER 图、需求和表的对照 |
| [architecture.md](architecture.md) | 架构设计：分层、包结构、模块依赖、中间件、外壳扩展点、部署、登记和抽签和付款的时序图、设计原则（确认点、幂等、对账） |

## 状态标注

三份文档里的每一条需求、每一张表、每一个流程都标了状态，只有两种：

- **已实现**：代码在 main 上，有测试覆盖；
- **计划中**：只有设计，代码里没有。有的计划项在库里已经有字段、在代码里有接口骨架，文档里会写明「字段已有、逻辑没有」或「没有调用方」，状态仍然是计划中。

图里虚线框、虚线箭头是计划中的。计划中的内容是现在的设计意图，实现时可能会改；标「待定」的是还没有拿定主意的规则。

## 怎么读

1. 先读 [requirements.md](requirements.md) 的第 1～3 节，知道要做什么、需求编号是什么意思；
2. 再读 [database.md](database.md) 的第 1、2 节（约定和现有的表）和 [architecture.md](architecture.md) 的第 1～5 节（分层、包、依赖、中间件、外壳）；
3. 要看某条链路时，读 [requirements.md](requirements.md) 第 4 节的流程图，再看 [architecture.md](architecture.md) 第 7 节的时序图和 [database.md](database.md) 第 4 节对应的表。

## 其他地方的材料

| 材料 | 在哪 |
|---|---|
| 怎么跑起来、接口一览、设计取舍、已知的不足 | [../README.md](../README.md) |
| 表结构（唯一一份） | [../src/main/resources/db/schema.sql](../src/main/resources/db/schema.sql) |
| 课程目录 | [../course/README.md](../course/README.md) |
| 登记洪峰与截止对账的课程文档 | [../course/03-registration.md](../course/03-registration.md) |
| 压测和切主演练的原始结果 | [../bench/results/](../bench/results/)，完整记录见 [../bench/REPORT.md](../bench/REPORT.md) |

文档里引用的数字都照抄自 README 和 `bench/`，带着原来的测试条件；这三份文档没有新跑过压测。
