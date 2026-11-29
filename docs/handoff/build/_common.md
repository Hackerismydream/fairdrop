# fairdrop 构建：所有模块通用的规则

fairdrop 是一个限量发售（登记抽签）的 Spring Boot 后端，参考黑马点评改写，也是一门课程的配套代码。现在要把 README「计划中」的模块一个个做完。每个模块的说明在 docs/handoff/build/<模块 id>.md，完整计划（简历条目、模块、构建顺序、统一压测）在 docs/handoff/build/_plan.md。这份文件只写所有模块通用的规则。模块说明里的「通用约束」和这里冲突时，以这里为准。**docs/handoff/ 下的文件是交接材料，模块不要改它们。**

## 在哪里工作
- 主仓库是 ~/code/fairdrop，本地 main 就检出在那里。**不要在 ~/code/fairdrop 里改文件**，那里只用来执行 `git merge --ff-only`。
- 你的工作区：`git -C ~/code/fairdrop worktree add ~/.cache/fairdrop-wt/<模块 id> -b feat/<模块 id> main`。已经存在就直接用，先看 `git status` 和 `git log main..HEAD`，弄清楚之前做到哪了。
- origin 是 GitHub 私有仓库。主人定了：能推的都推，不用再问。所以合并进 main 以后，要执行 `git -C ~/code/fairdrop push origin main`。feat 分支不要推（它会被 rebase），也不开 PR。不改写 main 上已有的提交，不用任何 force。
- 另一个聊天的课程 worker 也在往本地 main 合并 course/ 下的章节。**不改 course/ 下任何文件。** 改了 README 或 docs 的标题，要 grep 一遍 course/ 里指向它的链接，在 CHANGELOG 里列出来。

## 合并（只在收尾那一步做）
- 先 rebase 到最新的 main，跑全量测试，再执行 `git -C ~/code/fairdrop merge --ff-only feat/<模块 id>`。
- ff 失败，说明 main 又往前走了，要再 rebase。新进来的提交如果只改了 course/，不用重跑测试；改了别的，就要重跑。
- 合并后用 `git -C ~/code/fairdrop log -1` 确认，再 `git -C ~/code/fairdrop push origin main`（推送被拒说明远端多了提交：先 `git -C ~/code/fairdrop pull --ff-only`，然后再推；不用 force）。最后 `git worktree remove` 删掉工作区，分支保留。

## Docker 和 compose
- Colima 是 4 vCPU、6GiB，只有独立的 docker-compose 命令。fairdrop 的 compose 项目名和端口都固定，整台机器只有一套，从 ~/code/fairdrop 起的，现在正在跑。
- 测试和应用直接连这套正在跑的服务。**不要从你的工作区执行 docker-compose up 或 down**：项目名一样、挂载路径不同，会把容器重建掉。Redis 一重建，所有开着的发售都会进核对模式。
- 模块确实要改 docker-compose.yml（比如加一个服务）时，只对新增或改动的服务执行 up，并想清楚挂载路径从哪里来；不要 down -v；在报告里写明重建了哪些容器。
- compose 锁由 walkfix 模块建好。之后跑测试、起应用、跑压测、重启 Redis、切主、kill 应用之前，都要先拿锁。破坏性操作做完，要把环境恢复原样：主从复制、Toxiproxy 代理、MySQL read_only。
- 不碰 fairdrop 这套 compose 以外的容器，包括课程 worker 用的 fairdrop-ch04。
- 构建阶段只跑冒烟，不跑正式压测。冒烟结果放进 bench/results/local-*，不进 git。

## Maven 和 npm
- mvn 一律加 `-s ~/.cache/fairdrop-maven/settings.xml`（只连 Maven Central，依赖已经缓存，新依赖也从 Central 下）。这个路径只在命令行里用，不写进仓库。不要改 ~/.m2/settings.xml。
- 新的 Maven 依赖只能来自 Maven Central。新的 npm 包只能来自 registry.npmjs.org（web/.npmrc 已经固定），package-lock 里每个 resolved 都要指向它。
- 新工作区里第一次跑前端，先在 web/ 下 `npm ci`。

## 这是个人项目
- 代码、文档、提交信息、测试数据里都不能出现：公司名、公司邮箱、内网地址或内网源、本机绝对路径（macOS 用户目录或临时目录下的绝对路径）、密钥。合并前对新增内容 grep 一遍。
- 提交身份已经设成仓库本地配置（Hackerismydream 和 noreply 邮箱），提交前用 `git config user.email` 确认一下。每个提交信息末尾加一行 `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`。
- 仓库根目录的 LICENSE 是 MIT（主人让我定的）。不要删，也不要改。

## 密钥
- DeepSeek 的 key 只在真要调模型的那一条命令里，从 ~/code/personal-agent/.env 取出来放进环境变量，例如 `DEEPSEEK_API_KEY="$(sed -n 's/^DEEPSEEK_API_KEY=//p' ~/code/personal-agent/.env)" bench/ai/eval.sh ...`。不要 echo，也不要写进文件、日志、结果、提交或你的输出。构建阶段的测试一律用桩，不调真接口；冒烟确实需要真调的话，最多 5 次。
- HMAC pepper 这类密钥只从环境变量读。dev 的默认值只能是一看就是演示用的值。

## 不要做
- 不用 gh、orca、lark-cli 往任何地方发东西。不碰 ~/code/dianping 和 ~/code/huangtongxue。
- 别的模块已经定下的公开接口和表结构，除非模块说明要求，否则不改；要改，在报告里单独列出来。

## 写作和前端
- 文档用中文，句子平实，不写金句，不写「不是 A，而是 B」这类对照句；没测过的数不写。
- 前端照 web/ 现有写法（React、Ant Design、TanStack Query、skins/ 里的文案）。不放假数据，不放「敬请期待」这类占位。改了页面就补 Playwright 走查，受影响的 docs/screenshots/ 重截。

## 仓库地址
- 主人定了：各门课给读者的代码统一放 gitee，地址还没定。README、docs、脚本和前端里需要写仓库地址的地方，一律写占位 `<仓库地址>`，不写 GitHub 私有仓库的地址。
