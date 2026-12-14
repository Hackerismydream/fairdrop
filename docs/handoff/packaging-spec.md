# FairDrop 对外包装：吉祥物、README、LICENSE、发布用的快照脚本

## 背景

FairDrop（~/code/fairdrop）是一个限量发售（登记抽签）的 Spring Boot 后端，参考黑马点评改写，也是黄同学个人站上一门免费课程的配套代码。站上同时有 Pico、bud 这样的项目。主人要把 FairDrop 包装成高 star 项目的样子：

> 你要把我们魔改点评好好包装一下，包括今天上到站上的那些图标。因为 bud 和 pico 都是有一个虚拟图标的，你也给它设计一个，然后包装成高 stars 的样子。仓库可以先开在 GitHub 上……只保留一个 init commit 就好。License 你帮我定一个。

分工：
- 你负责：吉祥物、README 和社区文件、LICENSE，以及生成公开仓库快照的脚本。
- 协调者负责：建公开仓库，推那唯一的一个 init 提交。
- 黄同学 bot 负责：站点上的改动。你只交一份可以直接贴进站点的像素图数据，不改 huangtongxue 仓库。

**并行的工作**：
- 另一串构建 workflow 正在一个模块一个模块地往本地 main 合代码，每个模块都会改 README 的「已实现」「计划中」两节和 docs/。
- 写课程的会话在往 main 合 course/。

## 先读

- 通用规则：docs/handoff/build/_common.md。工作区、合并、推送、docker、个人项目的限制、不改 course/，全照它来。你的工作区和分支名用 `packaging`。
- Pico 的做法（照着做）：
  - ~/code/pico/README.md 的开头；
  - ~/code/pico/assets/mascot/README.md：吉祥物是怎么出的，先画 16×16 像素草稿，再每张图调一次 image_gen，最后做最近邻缩放和固定色板映射；
  - ~/code/pico/scripts/render_mascot.py。
- bud 的做法：~/code/personal-agent/README.md 的开头和 docs/images/hero.png。
- 站点上的像素小图格式：~/code/huangtongxue/web/lib/pixel.ts，看 pico、mascot、muffin 三个的格子和色板字母。只读，不改。
- 生图流程：~/code/fairdrop/course/notes/figures.md 里 Codex 调 image_gen 的命令和审图清单，以及 ~/code/personal-agent/course/STYLE-FIGURES.md。
- 项目现状：README.md、docs/、docs/screenshots/、bench/REPORT.md、CHANGELOG.md。

## 要做的

### 1. 吉祥物
- **形象**：要和 FairDrop 这件事有关，也就是公平地抽限量款。可以考虑的元素有潮玩盲盒、抽签号码球、签、公示、核销码；具体由你定，在 assets/mascot/README.md 里写清楚为什么这么设计。主色用站上 FairDrop 书卡的 #be123c。和 pico（像素小终端）、bud（芽苗机器人）、蛋堡放在一起时，要一眼能分出来。

  （2026-12-14：吉祥物从签换成扭蛋机，和主站 FairDrop 书封上的扭蛋机是同一个角色，机身用 `#e2516f`（和主站 `pixel.ts` 里扭蛋机的 `F` 同色），见 `assets/mascot/README.md`。）
- **16×16 小图**：
  - 照 pixel.ts 的格式画 `fairdrop` 和一帧眨眼或动作帧；
  - 写 scripts/render_mascot.py（照 pico 的写法），渲染出 assets/mascot/sprite.png 和第二帧；
  - 另外交一份 assets/mascot/pixel-snippet.ts，内容是可以直接贴进站点 pixel.ts 的格子和用到的色板字母。新颜色要新加字母的话写明。
- **image_gen 出图**：以小图为参考，用 Codex 的 image_gen 出三张，每张调一次：
  - front.png：正面头像，缩到 40px 还能认出来；
  - hero.png：README 头图，1440×960，画面上要有 FairDrop 这件事的几个元素；
  - working.png：干活的样子。

  （2026-12-01：这三张 PNG 已换成手写的 SVG：`mascot.svg`、`mark.svg`、`hero.svg`，见 `assets/mascot/README.md`。）

  图上出现的文字要逐字核对（例如「FairDrop」）。审图不过可以重画，每张最多重画 2 次。出图以后照 pico 的做法做最近邻缩放和固定色板映射，背景色自己定，和 #be123c 搭。
- **assets/mascot/README.md**：照 pico 的格式写：每张图的尺寸、调了几次 image_gen、画面内容、已知瑕疵。
- 没有生图额度或者被沙箱拦住时，停下来报告。不要改用代码画、叠字或者拼图来凑。

### 2. README 改成高 star 项目的首页
照 Pico README 的结构写，内容按 FairDrop 来：
- 居中的头图、一句加粗的介绍、两三行说明；
- 徽章只用诚实的静态 shields 徽章：Java、Spring Boot、license MIT、测试数（取 docs/testing.md 里实跑的数）、「benchmarks: with provenance」（链到 bench/results）。**不要** CI 徽章（GitHub Actions 因为账号计费跑不起来），也不要任何编出来的数；
- 一行导航链接；
- 「为什么是 FairDrop」三四条。只写已经实现、已经实测的东西，每个数字都链到原始结果文件，例如切主演练「提示成功却不在名单里」0 对 113；
- 一段演示动图：用 docs/screenshots/ 里现有的截图合成一张 GIF 或 WebP，讲一次登记的过程（登录 → 实名 → 登记 → 处理中 → 已登记 → 开抽前检查）。不要为这个起应用；
- 架构图（用 docs/ 或课程里已有的图，没有合适的就用 Mermaid）、快速开始、功能、路线图、文档索引、配套课程、License；
- 功能那一节**保留「### 已实现」和「### 计划中」两个小标题**，名字一字不改，构建模块会往里面加内容。路线图写「连载中」，不写还没做的功能的数字；
- 配套课程：链到黄同学个人站上的 FairDrop 课程。线上地址去 Pico、bud 的 README 或 huangtongxue 的配置里找，找不到就写占位 `<课程地址>`；
- 仓库地址一律写占位 `<仓库地址>`，不写 GitHub 地址。主人定了，读者最终从 gitee 拿代码；
- 句子平实，不写金句，不写「不是 A，而是 B」这类对照句，不写营销腔。

### 3. LICENSE 和社区文件
- 根目录加 LICENSE，用 MIT，版权行写 `Copyright (c) 2026 Hackerismydream`。README 和 docs 里「保留所有权利」的说法都改掉。
- 加 CONTRIBUTING.md（中文，短：怎么跑起来、怎么跑测试、提交信息的格式）、SECURITY.md（怎么私下报安全问题，不写真实邮箱，写「在 GitHub 上用 Security Advisory 私下报告」）。
- .github/ISSUE_TEMPLATE 下补一个功能建议模板和 config.yml。
- CHANGELOG 加一条。

### 4. 发布快照脚本
公开仓库只有一个 init 提交，内容是 main 的一个快照，不带开发历史和内部材料。写：
- `.publishignore`：快照里排除的路径。至少要排除：
  - course/ 整个目录：课程正文在站上，course/notes 是写作过程材料；
  - bench/out、bench/results/local-*；
  - 所有只给开发过程用的笔记。

  逐个目录看一遍，决定哪些排除，在报告里列出理由。
- `scripts/publish-snapshot.sh <ref> <目标目录>`：
  - 把 ref 的树按 .publishignore 导出到目标目录（git archive 或 git ls-tree，不带 .git）；
  - 然后做一遍审计：公司名、公司邮箱、内网源、本机绝对路径、密钥、package-lock 的 resolved 是否全是 registry.npmjs.org、README 里指向被排除路径的链接是否会断；
  - 最后打印文件数、总大小、审计结果。

  不建仓库，不推送。
- 用它对你合并后的 main 导出一次（放 ~/.cache/fairdrop-publish-preview/），审计要全过，断链要修掉。

## 不做
- 不改 course/。不改 huangtongxue。不建 GitHub 仓库，也不改 GitHub 仓库的设置。
- 不起 docker，不起应用。截图和动图都用已有的。

## 交付
- 全部合进本地 main 并推送 main（照 _common.md 的合并规则），前端和后端测试照常要过。
- 报告写清楚：
  - 吉祥物的设计理由、调了几次 image_gen、瑕疵；
  - pixel-snippet.ts 的位置；
  - README 的结构；
  - LICENSE；
  - .publishignore 排除了什么、为什么；
  - 快照导出的审计结果、文件数和大小；
  - 建议的 GitHub 仓库描述（一句中文）、topics（8–12 个）、homepage；
  - 提交列表。
