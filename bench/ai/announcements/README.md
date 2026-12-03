# 公告抽取评测

dev 的 30 条用于调提示词。frozen 的 120 条只用于版本上线前对比和统一评测。两个 split 各用自己的款名、标题和正文模板。冻结集中，105 条由模板生成，其中 20 条应用编辑过的措辞，另有 15 条手写难例。每条含配置、运营公告、人工标注或模板生成的标准抽取和有意注入的差异。模型只看到标题、正文和参考日期。

从仓库根目录运行 `python3 -I bench/ai/announcements/gen_announcements.py` 可按固定种子重建。可用 `--out` 生成到临时目录并比较哈希。冻结提交包含 JSONL 和 MANIFEST.json。后者记录种子、冻结日期、两个文件的 SHA-256、配额和抽查结果。

抽查选了 20 条，五类差异各覆盖至少两条，并覆盖跨年、两种时制、全角数字、多款式、原文分隔符和缺省项。逐条对照公告、配置、truth 和 injected。已校正 F-0010 的第二个注入标签和 F-0112 的数量指代。抽查编号与结论在 audit.json，生成 manifest 时原样写入。

先使用仓库 Maven 设置构建 jar，再运行 `bench/ai/eval.sh announcements --stub --split dev`。本地桩按实际渲染后的正文分隔块查标准答案。冒烟，不上简历。

正式评测由协调人提供环境变量，在统一窗口执行 `bench/ai/eval.sh announcements --split frozen --runs 3 --concurrency 4 --max-calls 200`。脚本在每轮第一次调用之前记录 RUNS.md。结果目录中 results.jsonl 可复算，运行 `python3 -I bench/ai/announcements/score.py <结果目录>`。各比例以 0 到 1 表示，skipped 从分母排除。严格拦截只计不一致，发布拦截同时计入无法判定。抽取准确率按标准答案中的标量值统计，包括缺省值。款式按归一化名称匹配，漏项与多出的项计错。

版本对比运行 `python3 -I bench/ai/compare.py <旧目录> <新目录>`。新版本在同一冻结集上的漏拦数不能增加，误拦数最多增加一条。正式数字需要三轮有效结果。含跳过或复用调用的运行归档到同一窗口的 .failed 目录。预算不足或收到网关失败终态的无效轮次可用新 runId 补跑。复用 DONE 会同时核对 metadata 和 score 中的 split、标注文件散列、运行中的模型提供方和模型名、提示词版本及内容散列、并发、maxCalls、桩模式和指定的 runId。旧归档仍可查阅。重算先核验实际读取的标注文件字节，失败时保留已有成绩。

每次请求发出前把 runId、itemId、attempt 和预留上限写入 attempts.jsonl，收到响应后追加该项累计结果。传输中断后脚本停止下一批，收齐同批的结果，再按调用键查询网关。对尚未出现或仍在途的调用，在同一批共用的 190 秒响应期限内只读轮询。查到已结账的调用时用原键取回业务结果和微元费用。查不到、仍在途、已废弃或查询失败的项保留 RESULT_UNKNOWN；其实际次数和费用为 null，最坏预留记入 reservedUnknownAttempts。NOT_SENT 表示尚未派发。含传输中断的一轮在 .partial 内保留 FAILED、逐项结果和无效成绩，不自动补跑。进程意外退出时，以 attempts.jsonl 中只有 DISPATCHED 的调用键逐项核对。

统一窗口入口为 `bench/window.sh --window <窗口名> --only ai`。默认先运行网关演练，之后评测三轮 frozen。可用 `--dry-run` 查看轮次。加 `--smoke` 的 local 窗口改跑 dev 和本机桩。

公告评测和应用默认使用 `announcement-extract@v2`。v2 补充了 SKU 各字段的 JSON 写法。复核 v1 的 DONE 或重跑 v1 时，在评测命令上加 `--prompt announcement-extract@v1`。
