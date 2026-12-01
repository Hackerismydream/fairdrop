# 粉丝客服评测

| 集合 | 规则 | 本人状态 | 放弃 | 权限与输出隔离 | 转人工 | 合计 |
|---|---:|---:|---:|---:|---:|---:|
| dev | 18 | 24 | 6 | 9 | 3 | 60 |
| frozen | 60 | 70 | 30 | 30 | 10 | 200 |
| dev-fcfs | 1 | 0 | 0 | 0 | 0 | 1 |

`dev-fcfs` 单独运行一条库存开发题，复用原种子已公布抽签、尚无先到先得场次的「潮汐邮局」。执行 `bench/ai/eval.sh cs --stub --split dev-fcfs --prompt cs-agent@v1 --concurrency 1 --max-calls 12`。逐题结论、实际工具事件和网关调用在该轮 `results.jsonl`。

冻结数据、固定信标和种子的哈希在 MANIFEST.json。先锁定 frozen，再提交模型提示词。dev 使用单独编写的合成问题。两类候补样本在业务入口分别读回抽签位次和递补订单。脚本只读取待确认卡片，种子中的放弃通过 payment 本人接口完成。

构建使用回环桩。正式 frozen 轮由协调人按模块说明 §19.5 发起。只把没有跳题、没有重复调用且可对账样本全部一致的轮次登记为有效。未知成本和对账排除会话另列。每次正式轮在 RUNS.md 登记。

比较两个同套、同分组的结果可运行 `python3 -I bench/ai/compare.py 旧结果目录 新结果目录`。逐题结论使用 results.jsonl 的 conclusion 字段。差异写入新结果目录中的 compare.md。

评测入口通过 bench_begin 和 bench_end 采集主机、版本及耗时。桩的默认结果目录为 `bench/results/local-ai-cs/ai/<runId>/`。正式联测可设置 `BENCH_WINDOW` 写到 `bench/results/<窗口>/ai/<runId>/`，单独执行时写到 `bench/results/<runId>/`。失败轮保留在同级的 `.failed/`。凭据只经进程环境交给评测 JVM。
