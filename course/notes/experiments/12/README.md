# 第 12 章改写实验

[四条件正式比较及结果判定](results/formal-comparison.md) · [场景与事实核查](results/draft-precheck.md) · [匿名双评、裁决及逐点成绩](results/formal-ballots.json)

正式运行采用冻结协议 v1/v1.1 和 formal-settings.json。用 `python3 -B course/notes/experiments/12/tools/compare_readers.py` 可从发布的逐点成绩重算范围、均值和门槛判定。下文两道题的流程属于早期试通。

[本轮结果](results/baseline.md) · [历史盲测逐段票](results/blind-v2.json) · [模型读者试跑](results/reader-smoke.json)

在仓库根目录运行，Python 3.9+。文体比较在本机运行；模型读者使用已经登录的 Codex CLI。V1 固定为 cde1b8f，V2 的正文哈希见核对报告。新稿另存输出，以保留基线。

```sh
exp=course/notes/experiments/12
chapter=course/chapters/12-registration.md
python3 -B "$exp/tools/audit.py" "$chapter" --out "$exp/results/audit-v2.json"
python3 -B "$exp/tools/style_distance.py" --out "$exp/results/style-baseline.json"
python3 -B "$exp/tools/reader.py" --chapter "$chapter" --bank "$exp/tools/smoke.json" --out "$exp/results/reader-smoke.json"
```

改写稿已经转成正式章，上面的 `chapter` 读到的就是它；转正前的正式章用 `git show 74cd1ae:course/chapters/12-registration.md` 取出来另存。文体比较用 `--v3 "$chapter" --out "$exp/results/style-v3.json"`。冻结题和试通题分开保存。正式 V2 用冻结题生成一份新的读者结果，V3 传入同一题库和 `--control-from <正式 V2 结果>`，复用无正文对照和剔题分母。迁移题单独使用 `--sealed`，完整答卷和题库仅留在临时目录，指定的输出只存摘要。

## 核对口径

- 同一套解析器给核对、抽样、读者引用编号。按源文件顺序，空行分隔普通段。标题、提示框标题、选项、列表项、图的替代文字、表格行各占一段。相邻普通行合段。代码附在引出它的段落下，保留原缩进供读者引用。链接取显示文字，组件指令不占段。新稿独立从 P1 编号；跨稿定位要结合版本和行号。
- `numbers` 保留每一次阿拉伯数字的上下文，包括标题和协议码。`chinese_candidates` 补列中文数词及圈号，含「一律」「一样」等词法命中。候选索引用 `evidence_key` 对应 `evidence` 里的出处笔记行号、报告行号和原始文件。仅凭值相同不能确认统计口径。表格将模式、并发或轮次与各列绑定；高频叙述用具名字段、配对计算与上下文复核。`report_checks` 还将报告内相关列独立回查原始数据。`problems` 集中列出数值冲突、没有索引来源、仅有候选来源及代码差异。改写后出现新表头或新措辞要复核候选项。原始记录缺席时注明证据等级。
- 路径取代码块引文之前一段的反引号文件路径。片段必须连续逐行相等，包含缩进和空行；独立的 `// ...` 或 `-- ...` 才允许跳过。差异报告给出章内和源文件的行及内容。无路径的示意代码单列。
- 平均句长等于汉字、字母、数字和下划线总数除以句数。中英文问号、叹号、中文句号及英文句末分界，分号保留在句内。加粗新词计段内不同的术语候选，剔除含句末标点、冒号或超过 36 字符的标签。出处括号计全角括号内以反引号开头且接「的」的说明；F 正则从 residue-check.sh 读取。密度排名取普通段的平均句长，保留图注、引言和引用中的可见字符。长路径、英文标识符会推高排名。
- 术语表用 style.md §10 推荐列和章内加粗术语。首现含标题、图注、表格；第一次加粗或遇定义提示词记为讲解。01–09 章用同一规则查找，并按稳定文字锚点纳入已核实的非加粗实例讲解，报告附文件及行号。段内先用后讲记在同一段。

## 文体比较

脚本按七组固定特征计算距离，每篇各自按段重抽 4000 次。正对照比较 V1、V2 到同一份 H 的距离差。特征定义、权重和判据已在计算基线前提交。[冻结口径](tools/style-protocol.md) · [基线结果](results/style-baseline.json)

原模型盲测已停用。判别器分不开 H 与 V1，且作者没有写过登记题材的原稿，无法控制话题泄露来源。**没有分辨力，不作为证据。** 历史判票及调用设置仍保存在 blind-v2.json。

## 模型读者

读者题库是 JSON 数组，每题含唯一 id、question、rubric；rubric 同时给出标准答案要点及逐点分值，每点 1 分。作答调用只收题面。无正文三次中任一次答全的题剔除。读章后三次各列逐步理由、P 引用和卡点，再将各自阅读笔记单独交给一次新调用做闭卷复述；这个复述测的是能否从自己的笔记重建机制。评分再起独立调用，只见匿名标签、标准答案、答卷和所引原段。引表格行时附列名。没有引用、引用无效或引文不足的步骤记为 gap。保留题按要点给分，任一步有 gap，该题的有依据得分为零。复述和卡点保留供定性比较。

实验使用相互独立的临时会话，模型 id、推理参数、CLI 版本和提示模板随模型结果保存。抽样材料、原始输出、会话日志和私藏题在权限为 0700 的系统临时目录，系统清理可能影响日后复查。隐藏题的 SHA-256 已存入 results。盲测结果只保留来源标签、段号、判票和统计，不包含作者原稿文字。
