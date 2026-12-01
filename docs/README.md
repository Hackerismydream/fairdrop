# 文档

这个目录有两类文档：一类讲怎么把项目跑起来、怎么用、已经实现的部分为什么这样写；另一类是产品文档，写整个产品要做什么、库表和架构怎么设计，包括还没写的部分。项目首页是仓库根目录的 [README](../README.md)。

## 使用和开发

| 文件 | 内容 |
|---|---|
| [getting-started.md](getting-started.md) | 从零到跑通：环境要求、起中间件、端口表、跑测试、启动后端、种子数据、用 curl 走一遍登录、建发售和登记、起前端、full profile |
| [api.md](api.md) | 接口说明：接口表、错误响应格式、错误码、登记接口的回答、压测 profile 的接口 |
| [design.md](design.md) | 设计说明：表结构的取舍、外壳扩展点、登录和鉴权、管理接口的设计、登记链路 v1（流程、三种确认模式、202、开抽前检查、Redis key、配置项）、已知的不足、和黑马点评的差异 |
| [testing.md](testing.md) | 测试：后端测试的组织和共享状态的恢复、前端测试、故障注入测试、用 Toxiproxy 干扰 RabbitMQ、CI |
| [benchmark.md](benchmark.md) | 压测和切主演练：测试条件、结果、怎么理解、怎么复现，切主演练的准备 |
| [handoff/](handoff/) | 开发过程的交接材料：计划第四版（`2026-11-30-plan-v4.md`）、各模块的说明（`build/`）和每个模块合并时的变更记录（`changes/`） |
| [frontend.md](frontend.md) | 演示前端：怎么跑、页面、登记结果的说法、开抽前检查面板、外壳、走查和截图 |
| [faq.md](faq.md) | 常见问题：Maven 镜像、npm 源、docker-compose、Colima、端口冲突、启动失败 |
| [screenshots/](screenshots/) | 前端走查的截图，文件名的含义见 [frontend.md](frontend.md#走查和截图) |

## 产品文档

| 文件 | 内容 |
|---|---|
| [requirements.md](requirements.md) | 需求分析：业务背景和三种玩法、现实里的规则出处、角色、需求清单（带编号）、用户故事、主流程和状态图、非功能需求、外壳和场景包装、不做什么、待定的问题 |
| [database.md](database.md) | 库表设计：约定、已实现的 43 张表的字段和设计理由、对现有表的变更、计划中各模块的表、ER 图、需求和表的对照 |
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
| 项目首页：功能、架构、快速开始、压测摘要 | [../README.md](../README.md) |
| 表结构（唯一一份） | [../src/main/resources/db/schema.sql](../src/main/resources/db/schema.sql) |
| 课程目录 | [../course/README.md](../course/README.md) |
| 登记洪峰与截止对账的课程文档 | [../course/chapters/12-registration.md](../course/chapters/12-registration.md) |
| 压测和切主演练的原始结果 | [../bench/results/](../bench/results/)，完整记录见 [../bench/REPORT.md](../bench/REPORT.md) |

文档里引用的数字都照抄自 `bench/` 和原来的 README，带着原来的测试条件；这些文档都没有新跑过压测。
