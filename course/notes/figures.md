# 配图和组件

这份文件记这门课的图和交互组件怎么做：谁画哪一种、配色、命名、生图流程、审图清单，以及每章出图的记录。写作规范第 6 节只写章里怎么用图，细节都在这里。

## 1. 分工

| 画什么 | 用什么画 | 谁来写 | 放在哪 |
|---|---|---|---|
| 静态的机制图：组件之间怎么连、数据放在哪、一个请求经过哪几层 | Codex 的 `image_gen` | prompt 由写作的人写，Codex 只负责调一次生图 | `course/figures/NN-短名.png`，竖版 `NN-短名-m.png` |
| 有先后、有状态的过程：一次请求走哪条路、演练一步步发生了什么 | 交互组件（HTML） | 写作的人自己写 | `course/widgets/NN-短名.html` |
| 数据图：压测、演练的数字 | matplotlib，从 `bench/results` 读 | 写作的人自己写 | 脚本在 `course/figures/src/`，图在 `course/figures/` |
| 精确的表结构、ER 图 | Mermaid 写在章里，或者 SVG | 写作的人自己写 | 章里，或者 `course/figures/` |

凡是用 HTML 画的东西，包括交互组件、SVG、动图，都由写作的人自己写，不交给 Codex。Codex 只用来跑 `image_gen` 出静态图。生图失败（没有额度、被沙箱拦住）时停下来报告，不改用别的方式造图。

一章 3 到 8 张图，组件至少一个。

## 2. 配色

照 personal-agent 课程的风格 A，只换了强调色：

| 用在哪 | 颜色 |
|---|---|
| 底色 | `#FAF9F5` |
| 线和字 | 近黑 `#141413`，线宽 2.5px，圆头 |
| 次要的字、虚线框 | 灰 `#B0AEA5` |
| 强调色 | 蓝 `#2b7de9`，只用在 prompt 的 `accent` 里点名的地方 |
| 出错、丢失 | 红 `#E5534B`，只用在 prompt 的 `red` 里点名的地方 |

强调色用蓝，因为这门课放在 huangtongxue 的网站上，组件用的是 `course/widgets/_shared/theme.css`，那里的 `--accent` 就是 `#2b7de9`，图和组件的强调色要一致。风格 A 原来的橙色 `#D97757` 不用。

matplotlib 的数据图用同一套颜色：`BROKER_CONFIRM` 用 `#2b7de9`，对照组用 `#B0AEA5`，底色 `#FAF9F5`，字和坐标轴 `#141413`，网格线灰色细虚线。中文字体用系统的 Hiragino Sans GB。

组件的颜色只用 `theme.css` 的变量，含义全书统一：`--accent` 是当前这一步、读者选中或猜的；`--ok` 是通过；`--warn` 是变了、部分成功；`--bad` 是出错、丢了；`--muted` 是还没走到。

## 3. 文件和命名

- 每张机制图出两张：横版 `NN-短名.png`（生图实际给 1672×941 左右）和竖版 `NN-短名-m.png`（约 1003×1568，单列从上往下排）。matplotlib 的图也出两张，竖版把两个子图上下排。
- 章里只引用横版：`![替代文字](../figures/12-confirm-point.png)`，下面一行斜体图注。
- 网站在 560px 及以下的宽度自动换成同名的 `-m.png`（站点生成的是 `<source media="(max-width: 560px)">`），章里不用写竖版。换图只认上一条那种写法，细节见 [site.md](site.md) 第 2 节。
- prompt 在 `course/figures/prompts/NN.yaml`，一张图一条：`id`、`goal`（就是图注）、`alt`、`layout`、`layout_m`、`accent`、`red`、`content`；竖版的字和横版不一样时另给 `content_m`（比如横版写「越往右」，竖版写「越往下」）。图里的每个字都在 `content` 里用引号写出来。
- 拼 prompt 的脚本是 `course/figures/src/build_prompts.py`，它把风格段、`content` 和版式段拼成 `prompts/sent/<id>.txt` 和 `<id>-m.txt`。
- `prompts/sent/` 和生图用的临时目录 `gen/` 都是过程目录，不提交；要重画时用脚本重新拼。
- 没过审的旧版放 `course/notes/review/rejected/<id>-vN.png`。

## 4. 生图

在仓库根目录：

```bash
uv run --with pyyaml python course/figures/src/build_prompts.py course/figures/prompts/12.yaml 12-confirm-point
mkdir -p course/figures/gen && ln -s ../prompts course/figures/gen/prompts
codex exec -m gpt-6.2-sol -s workspace-write -C course/figures/gen "读 prompts/sent/12-confirm-point.txt，原样传给生图工具调用一次，存成 12-confirm-point.png；不许用代码改图、叠字、裁切，不重试。"
```

一次调用出一张图，横版和竖版各调一次。`-C` 给的目录就是 Codex 的工作区，`gen/prompts` 是指回 `prompts/` 的链接，这样 Codex 用相对路径就能读到 prompt。不用 `danger-full-access`。出图以后逐张过第 5 节的清单，过了才挪进 `course/figures/`，最后删掉 `gen/`。

不过审就改 prompt 重画，一张最多重画两次。常见的改法：

- 多了一根箭头：在 `layout` 里写明「这两个框之间没有箭头」；
- 竖版的字太小：把那段字挪到单独一行，写明「至少 32px 高」；
- 多了一个圈号：写明「这根箭头没有圈号」；
- 容器把不该包的框包进去了：竖版干脆不画容器，在副标题里写「应用：……」。

## 5. 审图清单

每张都过一遍，有一条不过就重画：

- **字**：每个字都在 `content` 里，一字不差；没有多出来的字、圈号和空格。
- **强调**：蓝色只在 `accent` 列的地方，红色只在 `red` 列的地方。
- **语义**：箭头从哪到哪、方向、顺序和正文对得上；容器只包它该包的框。
- **手机**：竖版缩到 343px 宽，最小的字不小于 9px（约等于 900px 画布上 24px）。
- **一致**：和同一章的其他图风格一致。

## 6. 交互组件

- 文件放 `course/widgets/NN-短名.html`，章里单独一行 `:::widget widgets/NN-短名.html height=600`。
- 共用文件从 hello-backend 和 huangtongxue 复制到 `course/widgets/_shared/`，不引用别的仓库：`theme.css`、`player.js`、`piconav.html`、`inline_nav.py`。组件用相对路径引用 `_shared/theme.css` 和 `_shared/player.js`。
- 组件上站时，站点的构建会检查写法：引 `_shared` 只认两种写法，有几种写法会让整个构建失败，组件里用本书的图要写发布以后的地址。规则见 [site.md](site.md) 第 3 节。
- 逐步播放的组件用 PicoNav：`piconav.html` 的内容内联进每个组件，夹在 `<!-- piconav:start -->` 和 `<!-- piconav:end -->` 之间，不在组件里手改；改了 `piconav.html` 以后用 `python3 course/widgets/_shared/inline_nav.py course/widgets/*.html` 统一替换。`piconav.html` 复制过来时只改了开头注释里的路径。
- 文件开头写注释：目的、数据来源、控件、正文链接能带哪些参数。
- 组件里的数据只用真实的：README 和章里贴的真实输出、代码里的原文、测试断言、`bench/results` 下的结果文件。从结果文件来的数据由 `course/figures/src/` 里的脚本生成，不手抄。
- 有明确结局的组件，开始播放前让读者先猜；没走到的行在走完之前不变灰。
- 正文里放 3 到 6 个跳到组件状态的链接：`[组件里看找不到门店的那条路](#widget:06-request-path?path=notfound&step=end)`。
- 交稿前：每个组件的脚本用 `node --check` 查过；375px 宽、亮色和暗色下都没有横向溢出；截图放 `course/notes/review/`。

## 7. 出图记录

第 01 章（3 张图，6 个文件）：

| 图 | Codex 调用 | 重画的原因 |
|---|---|---|
| `01-roadmap` | 1 | |
| `01-roadmap-m` | 1 | |
| `01-follow-along` | 1 | |
| `01-follow-along-m` | 1 | |
| `01-skins` | 2 | 第 1 版三根连线上多了「设置规则」「划分名额」「选择履约」和圈号 |
| `01-skins-m` | 2 | 第 1 版连线上多了圈号和字，圈号还是倒着排的，另多了一根「接入核心」 |

第 01 章一共调了 8 次 Codex：第一遍 6 次，重画 2 次，重画的都过了审。旧版在 `course/notes/review/rejected/`。

第 02 章（3 张图，6 个文件）：

| 图 | Codex 调用 | 重画的原因 |
|---|---|---|
| `02-compose` | 1 | |
| `02-compose-m` | 2 | 第 1 版 MySQL 的框压在 Docker 容器框的边上，一半在外面 |
| `02-profiles` | 1 | |
| `02-profiles-m` | 1 | |
| `02-two-projects` | 3 | 第 1 版箭头标签带了引号；第 2 版多了一根箭头；之后图的内容改成两根箭头（起中间件并连接、连接），第 3 版过了审 |
| `02-two-projects-m` | 2 | 第 1 版是按改之前的内容画的，内容改了以后作废重画 |

第 02 章一共调了 10 次 Codex 生图：第一遍 6 次，重画 4 次，最后一版都过了审。另有 2 次 Codex 没有读到输入、卡住被停掉，没有出图，不算在里面。旧版在 `course/notes/review/rejected/`。

第 03 章（3 张图，6 个文件）：

| 图 | Codex 调用 | 重画的原因 |
|---|---|---|
| `03-fcfs-vs-lottery` | 1 | |
| `03-fcfs-vs-lottery-m` | 1 | |
| `03-roles` | 1 | |
| `03-roles-m` | 1 | |
| `03-timeline` | 1 | |
| `03-timeline-m` | 1 | |

第 03 章一共调了 6 次 Codex 生图，都是第一遍就过了审。`03-timeline` 两段洪峰的短条和开放、截止的刻度之间留了一点空，示意图里不影响读，没有重画；竖版的刻度标签画成了框，和横版不一样，没有重画。

第 04 章（3 张图，6 个文件；另有一张 Mermaid 的 ER 图）：

| 图 | Codex 调用 | 重画的原因 |
|---|---|---|
| `04-status-phase` | 1 | |
| `04-status-phase-m` | 1 | |
| `04-two-times` | 1 | |
| `04-two-times-m` | 1 | |
| `04-no-fk` | 1 | |
| `04-no-fk-m` | 3 | 第 1 版库 1 的箭头从库 2 的框中间穿过去；第 2 版箭头挪到了右边，但里面那根线从库 1 的高度就开始画，看着像库 1 连出两根 |

第 04 章一共调了 8 次 Codex 生图：第一遍 6 次，重画 2 次，最后一版都过了审。后来第四版目录不做分库分表，`04-no-fk` 和它的竖版从正文、`figures/` 和 prompt 里都删了，下面这段记录留着当历史。`04-no-fk-m` 最后一版的箭头从容器的边上出发、指到库 3 容器的边上，没有连到里面的框，意思还是从库 1、库 2 指向库 3，没有再画。旧版在 `course/notes/review/rejected/`。

第 05 章（3 张图，6 个文件；另有 1 张没画）：

| 图 | Codex 调用 | 重画的原因 |
|---|---|---|
| `05-architecture` | 1 | |
| `05-architecture-m` | 1 | |
| `05-packages` | 1 | |
| `05-packages-m` | 1 | |
| `05-two-clocks` | 2 | 第 1 版箭头标签和结果标签都画上了引号 |
| `05-two-clocks-m` | 2 | 第 1 版标签带引号，结果标签套了框，还多画了从实例连到结果的箭头 |
| `05-skin-points` | 2 | 第 1 版箭头标签画上了引号 |
| `05-skin-points-m` | 3 | 第 1 版箭头标签画上了引号；第 2 版箭头标签是黑色，和横版不一致，灰色副标题量出来缩到 343px 只有约 8.2px 高；第 3 版把「名额怎么分桶」画成了「名能怎么分桶」 |

第 05 章一共调了 13 次 Codex 生图：第一遍 8 次，重画 5 次。风格段里「带引号的标签按直引号画」会让模型把引号也画出来，重画时在两张图的 layout 里加了一行「标签是纯文字，不画引号」。`05-two-clocks` 横竖两版第 2 版过了审。`05-skin-points` 没画：横版第 2 版的箭头标签用了强调色，accent 改成「箭头 ① 和它的标签」以后横版能过，竖版第 3 版错了字，两次重画用完，整张不用，第 2.7 节改成一段文字，第 2.8 节有组件 `05-skin-pick`。灰字的高度是把竖版缩到 343px 宽，量字的上下边算的。旧版在 `course/notes/review/rejected/`（`05-skin-points-v2.png` 是能过的横版，没有竖版就没放进章里）。

第 06 章（3 张图，6 个文件）：

| 图 | Codex 调用 | 重画的原因 |
|---|---|---|
| `06-layers` | 2 | 第 1 版箭头 ④ 的标签用了强调色 |
| `06-layers-m` | 3 | 第 1 版箭头 ③ 穿过数据类的框、④ 压在 MySQL 上；第 2 版 ④ 的标签只有 20px 高 |
| `06-request-path` | 1 | |
| `06-request-path-m` | 1 | |
| `06-error-response` | 1 | |
| `06-error-response-m` | 2 | 第 1 版四个异常从一个框里出来，四种响应串成了一条链 |

第 07 章（3 张图，6 个文件）：

| 图 | Codex 调用 | 重画的原因 |
|---|---|---|
| `07-tx-proxy` | 1 | |
| `07-tx-proxy-m` | 1 | |
| `07-phase-timeline` | 2 | 第 1 版行名下面多了 prompt 里没有的灰字「记录活动的持久化状态」，「活动」不是课程用语 |
| `07-phase-timeline-m` | 3 | 第 1 版行名下面也多了自己编的灰字；第 2 版 phase 下面的灰字在 343px 宽时只有 7px 左右 |
| `07-n-plus-one` | 1 | |
| `07-n-plus-one-m` | 1 | |

第 07 章一共调了 9 次 Codex：第一遍 6 次，重画 3 次。重画以后 prompt 里写死了两行的灰字（「发布、取消时改」「拿当前时间和 opensAt、closesAt 比」），竖版另外要求灰字放不下时折成两行、不比刻度的灰字小。`07-phase-timeline-m` 第 3 版过了审，旧版在 `course/notes/review/rejected/`。

第 08 章（3 张图，6 个文件；另有 1 张没画）：

| 图 | Codex 调用 | 重画的原因 |
|---|---|---|
| `08-session-vs-token` | 1 | |
| `08-session-vs-token-m` | 1 | |
| `08-redis-keys` | 1 | |
| `08-redis-keys-m` | 1 | |
| `08-threadlocal-leak` | 1 | |
| `08-threadlocal-leak-m` | 2 | 第 1 版蓝色标记前多了一个圈号 ①，红色那一段里多写了一次「用户 14」 |
| `08-route-template` | 1 | Codex 拒绝，没有调生图工具，没画 |
| `08-route-template-m` | 1 | Codex 拒绝，没有调生图工具，没画 |

第 08 章一共调了 9 次 Codex，其中 7 次调了生图工具：第一遍 8 次，重画 1 次。重画以后 prompt 里写明了标记上没有圈号、红色那一段里面是空的。`08-route-template` 的 prompt 里有能绕过管理接口判断的请求路径，横版、竖版 Codex 都拒了，没有换说法重试，2.10 节改用表格和组件。旧版在 `course/notes/review/rejected/`。

第 09 章（3 张图，6 个文件）：

| 图 | Codex 调用 | 重画的原因 |
|---|---|---|
| `09-hash-vs-hmac` | 1 | |
| `09-hash-vs-hmac-m` | 1 | |
| `09-key-and-hash` | 1 | |
| `09-key-and-hash-m` | 1 | |
| `09-skin-registry` | 3 | 第 1 版 `application.yml` 下面的灰字写成了 `fairdrop.skin:trendy-toy`，冒号后面少了空格，不是合法的 YAML 写法；第 2 次 Codex 卡了 14 分钟没有出图，停掉了；第 3 次过了审 |
| `09-skin-registry-m` | 1 | |

第 09 章一共调了 8 次 Codex：第一遍 6 次，都调了生图工具；重画 `09-skin-registry` 2 次，其中 1 次卡住、没有出图就停掉了，所以出图的是 7 次。重画以前 prompt 的版式说明里加了一句：灰字是一行 YAML，冒号后面正好一个空格。第 1 版在 `course/notes/review/rejected/`。原计划里「三个外壳的资格规则对照」没画，改成了表格，原因见 `plan.md`。

第 10 章（3 张图，6 个文件）：

| 图 | Codex 调用 | 重画的原因 |
|---|---|---|
| `10-truncate-millis` | 1 | |
| `10-truncate-millis-m` | 1 | |
| `10-sync-write` | 1 | |
| `10-sync-write-m` | 2 | 第 1 版三根进线程的箭头上多了「① 提交」「② 提交」「③ 提交」，三个线程框被竖线串在一起，进 MySQL 的箭头有一根从「登记请求 C」出来 |
| `10-clock-gap` | 1 | |
| `10-clock-gap-m` | 1 | |

第 10 章一共调了 7 次 Codex，都调了生图工具。`10-sync-write-m` 重画以前改了竖版的版式：三个请求、三个线程改成并排三列，三根箭头直着下到 MySQL，竖版另给了 `content_m`（框名缩短成「请求 A」「线程 A」，线程框的副标题是「等 INSERT 提交」，「每个登记一条 INSERT」放进 MySQL 框的副标题，「三次 SELECT、一次 INSERT」放到 MySQL 下面一行灰字），prompt 里写明这张图的上两行不按单列排。第 1 版在 `course/notes/review/rejected/`。`10-clock-gap-m` 过了审，但比 prompt 多了几个箭头头：两条时间轴的右端、两个标签指向圆点的短线、连两个圆点的虚线（从 accepted_at 指向 created_at），意思没有变，没有重画。原计划里「两台实例的时钟差几百毫秒」没有照画，原因见 `plan.md`。

第 12 章（4 张生图、2 张 matplotlib，12 个文件）：

| 图 | Codex 调用 | 重画的原因 |
|---|---|---|
| `12-replication` | 1 | |
| `12-replication-m` | 1 | |
| `12-confirm-point` | 2 | 第 1 版横轴的标签前多了一个圈号 ① |
| `12-confirm-point-m` | 2 | 第 1 版竖着的箭头写的是「越往右」，标签也太小 |
| `12-architecture` | 3 | 第 1 版多了一根从发送线程池到批量消费者的箭头；第 2 版 `register.lua` 中间多了一个空格 |
| `12-architecture-m` | 2 | 第 1 版「应用」容器把 `register.lua` 和 RabbitMQ 队列也包了进去 |
| `12-draw-ready` | 1 | |
| `12-draw-ready-m` | 1 | |
| `12-bench`、`12-c200-compare` 和竖版 | 0 | matplotlib，`course/figures/src/bench_charts.py` |

一共调了 23 次 Codex：第一遍 14 次，重画 9 次。重画了两次的是 `06-layers-m` 和 `12-architecture`，第二次重画都过了审，没有一张停在没过审的状态。`12-draw-ready` 横版的时间轴三个刻度不按比例（3 秒和 12 秒画得差不多长），刻度下写了时间，没有重画。
