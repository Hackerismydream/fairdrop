# 帖子评测

开发集使用种子 41703，50 条黄牛帖、70 条正常帖。用 `python3 -I bench/ai/posts/gen_posts.py --split dev` 可重新生成。虚构手机号按格式生成，可能和真实号段重合，没有对应到任何人。域名以 .example 结尾。

模板 JSON 是对象数组。每个对象含唯一 id、label、主 tag 和 content，附加标签写入 tags，手写难例以 tags[0] 为主 tag。生成器的模块文档列出可用占位符。手写样本使用各自独立的 source。冻结清单的 files 对象以文件名为键，每项含 sha256 和条数。防泄漏检查由 `python3 -I bench/ai/posts/check_leak.py` 执行。

真调 dev 由协调人在构建当前分支后运行。评测脚本自己拿 compose 锁、启动并清理应用。桩模式加 `--stub`，本地冒烟加 `--smoke`。结果保存在本次窗口的 ai 目录。人工判定导出存到本地 `export.ndjson`，用 `python3 -I bench/ai/posts/merge_human.py export.ndjson` 合并到 human.jsonl。人工数据仅用于开发。
