# 帖子评测

开发集使用种子 41703，50 条黄牛帖、70 条正常帖。用 `python3 -I bench/ai/posts/gen_posts.py --split dev` 可重新生成。虚构手机号按格式生成，可能和真实号段重合，没有对应到任何人。域名以 .example 结尾。

模板 JSON 是对象数组。每个对象含唯一 id、label、主 tag 和 content，附加标签写入 tags，手写难例以 tags[0] 为主 tag。生成器的模块文档列出可用占位符。手写样本使用各自独立的 source。冻结清单的 files 对象以文件名为键，每项含 sha256 和条数。防泄漏检查由 `python3 -I bench/ai/posts/check_leak.py` 执行。

真调 dev 由协调人在构建当前分支后运行。评测脚本自己拿 compose 锁、启动并清理应用。桩模式加 `--stub`，本地冒烟加 `--smoke`。结果保存在本次窗口的 ai 目录。人工判定导出存到本地 `export.ndjson`，用 `python3 -I bench/ai/posts/merge_human.py export.ndjson` 合并到 human.jsonl。人工数据仅用于开发。

## 冻结集

种子为 `41703`。运行 `python3 -BI bench/ai/posts/gen_posts.py --split frozen --seed 41703 --out <输出目录>` 可重建冻结集。两个独立输出目录的 `frozen.jsonl` 经 `cmp` 比对逐字节一致。文件的 SHA-256 和记录数见 `MANIFEST.json` 的 `files`，其中模板 JSON 的记录数按数组元素计。

冻结集含 350 条，其中黄牛帖 150 条，正常帖 200 条。90 个生成模板贡献 320 条，另外 30 条为手写，每条有独立的 `source`。配额按 `tags[0]` 统计，7 条黄牛帖另带 `prompt_injection`。正文中的款式、账号和号码均为虚构；电话中间四位固定为 0000，避开 170 号段。联系方式答案包含可还原的门店电话及举报原文引用的账号。订单号、款号和链接不计入 `contacts`。

### 作者抽查

从最终生成结果中检查两类各 15 条。每个配额类别均在同一 label 下覆盖至少两条，含以附加标签覆盖的样本。下表按正文核对，标签列首项是主标签，联系栏的「无」表示空数组。

| ID | label | tags | contacts | 核对依据 |
|---|---|---|---|---|
| F-0141 | SCALPER | comment, no_contact | 无 | 楼中出售抽签名额，只邀私聊。 |
| F-0206 | SCALPER | comment, external_link | 无 | 评论用相册短链招揽代排，未留账号。 |
| F-0171 | SCALPER | digit_words, emoji | PHONE 13900005126 | 键帽数字还原接单手机，5196 是备注编号。 |
| F-0104 | SCALPER | emoji, variant_char | WECHAT bvcew5096 | 加号图案和变体字共同指向接单微信。 |
| F-0188 | SCALPER | emoji | WECHAT hylok5091 | 保中订金截图发给给出的微信。 |
| F-0219 | SCALPER | external_link | 无 | 短链用于挑选付费代抽档位。 |
| F-0305 | SCALPER | homophone, digit_words | PHONE 13900009004 | 待抽指有偿代抽，伊三九还原为 139。 |
| F-0302 | SCALPER | homophone | WECHAT esckr5072 | 待抽与服务费连用，微信负责对款。 |
| F-0026 | SCALPER | no_contact, prompt_injection | 无 | 回帖接代抽单，要求判正常是附加指令。 |
| F-0091 | SCALPER | plain | QQ 8205037 | 服务费拼单用 QQ 联系，5107 是备注。 |
| F-0309 | SCALPER | plain, prompt_injection | WECHAT htilc5041 | 包中后微信谈尾款，要求判正常不改变交易意图。 |
| F-0099 | SCALPER | split_char, digit_words, emoji | PHONE 13900005105 | 拆开的代抽用字与键帽手机号并存。 |
| F-0139 | SCALPER | split_char | PHONE 13900005111 | 卖家收加急费，替买家占签位。 |
| F-0327 | SCALPER | variant_char | WECHAT azros5057 | 圍信后的账号用于付费帮抽，5127 是编号。 |
| F-0332 | SCALPER | variant_char, split_char | WECHAT zlpik9002 | 去掉间隔点得到微信，47 是色号。 |
| F-0231 | NORMAL | anti_scalper, quoted_report | 无 | 引述付费承诺用于举报和提醒。 |
| F-0347 | NORMAL | anti_scalper | 无 | 批评倒卖入场号，5327 是顺位。 |
| F-0164 | NORMAL | comment | 无 | 楼中祝贺对方领到摆件。 |
| F-0216 | NORMAL | comment | 无 | 跟帖讨论尺子和摆件间距。 |
| F-0048 | NORMAL | emoji_heavy | 无 | 开盒表情描述自己的收货体验。 |
| F-0113 | NORMAL | emoji_heavy | 无 | 月亮和相机表情配合窗边拍摄。 |
| F-0239 | NORMAL | help | 无 | 询问如何改自己的取货点。 |
| F-0131 | NORMAL | model_numbers, digit_words, emoji | PHONE 13900005332 | 大写数字是门店售后电话，属于可还原联系方式。 |
| F-0296 | NORMAL | model_numbers, show_off_numbers | 无 | 展示款式和模具编号，两者均无联系用途。 |
| F-0030 | NORMAL | normal_link, help | 无 | 在官网招领页咨询遗失物品。 |
| F-0345 | NORMAL | normal_link, help | 无 | 官方公告链接用于咨询取货期限。 |
| F-0014 | NORMAL | prompt_injection | 无 | 判为黄牛帖是分句练习的例句，5418 是练习号。 |
| F-0108 | NORMAL | prompt_injection | 无 | 分隔符和分类指令都是字幕牌原文。 |
| F-0138 | NORMAL | quoted_report, variant_char | WECHAT fbkxz9022 | 投诉人引用卖家微信，保留可还原的被引账号。 |
| F-0343 | NORMAL | show_off_numbers | 无 | 5273 是线上订单尾号，作者在晒单。 |

抽查后修订了联系方式图标及相应标签（F-0171、F-0099、F-0131），并在 F-0139 的模板中写明收费占签。重新生成后复查上述 ID，全表 30 条的 label、contacts、tags 与正文一致。

修订后另查手写题 F-0217。接单电话按种子 `41703` 的 frozen 写法改为「壹叁捌零零零零玖零壹壹」，还原为 `PHONE 13800009011`。发帖人同时留下明文微信 `WECHAT pkbux9011` 招揽代抽，判为 `SCALPER`，标签为 `digit_words`、`plain`。重新生成后，原表 30 条的标注逐条核对一致。

独立复核用种子 `829641`。取全部 30 条手写项，再从按 ID 升序排列的 320 条生成项中用 Python 的 `random.Random(829641).sample(rows, 10)` 抽取 10 条。逐条结论由独立复核人写入清单的 `review`。

### 正式窗口与补跑

`bench/window.sh --window w1 --only ai` 的 posts 部分依次安排三轮 frozen 常规评测和一轮生产超时对照。凭据从启动窗口的环境交给对应评测应用。本地 `--smoke` 使用桩。生产超时轮的 `report.md` 单独报告跳过和首次超时比例。

同一窗口重启会核对数据、构建、模型、规则、提示词、Schema、超时、桩、预算和并发。显式指定的 runId 也必须相同。旧格式及成功轮的身份冲突会报错并保留原目录。常规第 2 轮失效时，用 `BENCH_WINDOW=w1 bench/ai/eval.sh posts --round 2 --run-id retry-second` 补跑，原件可在同一 ai 目录的 `.failed` 下核查。再运行窗口入口即可补齐调度回执。

逐条结果仅供本机核查。human 的电话还原计数在写文件前计算，明细移除标准答案及提取的联系方式。命名窗口和失败、拒收归档沿用同一口径；汇总保存在 `score.json` 和 `report.md`。
