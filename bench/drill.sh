#!/usr/bin/env bash
# Redis 切主演练：统计「接口告诉用户登记成功，最后却不在 DB 名单里」的人数。
#   bench/drill.sh BROKER_CONFIRM|REDIS_STREAM [复制延迟 ms，默认 1000] [第几秒切主，默认 20] [并发，默认 200] \
#                  [用户数，默认 100000] [结果目录名后缀，默认 run1] [LoadGen 的其他参数...]
# 每次演练的结果目录是 bench/results/<模式>-drill-<后缀>，已有 DONE 就跳过，中断的 .partial 会重跑。
# 后缀以 local- 开头时，目录改成 bench/results/local-<模式>-drill-<后缀去掉 local->（.gitignore 里的 local-*，不进 git），
# 构建阶段的冒烟用它：
#   bench/drill.sh BROKER_CONFIRM 1000 5 200 30000 local-smoke --sku-switch
#   结果在 bench/results/local-broker-confirm-drill-smoke/。3 万人、并发 200 的主轮这台机器上实测 33 秒（2026-11-29），第 5 秒切主落在主轮当中
# 第 7 个参数起原样交给 LoadGen，比如 --sku-switch：切主后让丢了去重位的人马上提交另一个款式（丢位后换款式）。
# 结果目录里的 build.txt 记下这次用的提交、src/main 有没有未提交的改动、jar 的 sha256，修复前后的结果不会搞混；
# windows.json 是主轮按隔离前后切开的 QPS 和延迟（见 failover_windows.py），verify-mode.log 是核对模式进入、退出的日志行。
#
# 步骤：
#   1. 恢复拓扑（旧主、Toxiproxy、从节点都重建），清出干净的压测数据，起应用，预热 2 万人；
#   2. 确认 token 都已经复制到从节点（两边 db 2 的 key 数一样），再给 redis-replication 加复制延迟；
#   3. 10 万人登记，主轮开始后第 N 秒由 LoadGen 切主（隔离并 kill 主节点 → 从节点 REPLICAOF NO ONE → 代理切到新主）；
#      带 --sku-switch 时，代理切到新主之后，旧主上有、新主上没有去重位的人马上提交另一个款式，和主轮同时跑；
#   4. 主轮里没拿到 200 的人等过冷却再提交（最多 3 轮），截止，等开抽前检查 ready，和 DB 对账；
#   5. 停应用，恢复拓扑；
#   6. 检查（结果写进 checks.txt，没过的话脚本退出码非 0）：切主时刻（failover.json 的 isolatedAtMsSinceMainStart）
#      要小于主轮用时，否则切主落在主轮之后，这次演练没测到东西；BROKER_CONFIRM 还要 lost-users.csv 没有数据行、
#      verify-mode.log 里有进入核对模式的一行，带 --sku-switch 时 sku-mismatch.csv 也没有数据行。
# 整个演练拿着 compose 锁（见 lib.sh），里面调的 prepare.sh、app.sh、restore-redis.sh 不再重复拿。
source "$(dirname "$0")/lib.sh"
if bench_smoke_option "${1:-}"; then shift; fi
compose_lock_hold "bench/drill.sh $*"

mode="${1:?BROKER_CONFIRM 或 REDIS_STREAM}"
latency="${2:-1000}"
at="${3:-20}"
concurrency="${4:-200}"
users="${5:-100000}"
suffix="${6:-run1}"
extra=("${@:7}")
tag="$(echo "$mode" | tr 'A-Z_' 'a-z-')"
label="$tag-drill-$suffix"
if [[ "$suffix" == local-* ]]; then
  label="local-$tag-drill-${suffix#local-}"
fi
if [[ -n "${BENCH_RUN_NAME:-}" ]]; then label="$BENCH_RUN_NAME"; fi
warmup="${BENCH_WARMUP_USERS:-20000}"
seed_users=$(( users > warmup ? users : warmup ))
trap 'bench_stop_monitor; compose_lock_release' EXIT
bench_begin drill "$label" ${smoke_args[@]+"${smoke_args[@]}"}
(( ! bench_skipped )) || exit 0

restore() {
  "$BENCH_DIR/app.sh" stop && "$BENCH_DIR/restore-redis.sh"
}
cleanup() {
  local rc=$?
  if [[ "$needs_restore" == 1 ]]; then restore || rc=1; fi
  bench_stop_monitor
  compose_lock_release
  exit "$rc"
}
needs_restore=1
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
"$BENCH_DIR/restore-redis.sh"
toxi_reset
"$BENCH_DIR/prepare.sh"
"$BENCH_DIR/app.sh" start "$mode" "$seed_users"
bench_warmup "$label" "$warmup"

log "等 token 和预热数据都复制到从节点"
for _ in $(seq 1 30); do
  m="$(redis_master DBSIZE)"; r="$(redis_replica DBSIZE)"
  [[ "$m" == "$r" ]] && break
  sleep 1
done
log "db $REDIS_DB 的 key 数：主 ${m}，从 $r"
[[ "$m" == "$r" ]] || { log "从节点没跟上，放弃"; exit 1; }
sample_token="$(sed -n 2p "$OUT_DIR/tokens.csv" | cut -d, -f2)"
[[ "$(redis_replica EXISTS "login:token:$sample_token")" == "1" ]] || { log "从节点上没有 token"; exit 1; }

log "给复制链路加 ${latency}ms 延迟（redis-replication 下行：主 → 从）"
curl -sf -X POST "$TOXI/proxies/redis-replication/toxics" -H 'Content-Type: application/json' \
  -d "{\"name\":\"repl_latency\",\"type\":\"latency\",\"stream\":\"downstream\",\"attributes\":{\"latency\":$latency}}" >/dev/null
sleep 2

BENCH_LOAD_DIR="$dir" "$BENCH_DIR/load.sh" "$label" "$concurrency" "$users" --failover-at-s "$at" --redis-db "$REDIS_DB" ${extra[@]+"${extra[@]}"}
# 主轮按隔离前后切两段的 QPS、延迟，和最后一个人第一次拿到 200 的时刻（requests.csv 不进 git，这份进）
python3 -I "$BENCH_DIR/failover_windows.py" "$dir" >"$dir/windows.json"

# 应用日志里和这次切主有关的几类行，记个数
app_log="$(cat "$OUT_DIR/app.log.path")"
{
  echo "复制延迟 ${latency}ms，主轮第 ${at} 秒切主，并发 ${concurrency}，用户 ${users}"
  for pattern in 'Reconnecting' 'Reconnected' '未处理的异常' 'RedisCommandTimeoutException' 'RedisConnectionFailureException' \
                 '未得到 broker 确认' 'Stream 登记消费出错' '从别的 Stream 消费者接手' '进死信' \
                 '登记进入核对模式' '登记退出核对模式'; do
    printf '%s\t%s\n' "$pattern" "$(grep -c -- "$pattern" "$app_log" || true)"
  done
} >"$dir/app-log-counts.tsv"
# 核对模式的进入、退出各是哪一刻（BROKER_CONFIRM 修复之后才有这两行）
grep -- '登记进入核对模式\|登记退出核对模式\|核对模式这次没退出\|核对模式的退出检查失败' "$app_log" \
  >"$dir/verify-mode.log" || true
log "演练完成：$dir/summary.json"

# ---------- 检查 ----------
data_rows() { if [[ -f "$1" ]]; then echo $(( $(wc -l <"$1") - 1 )); else echo "没有这个文件"; fi; }
python3 -I - "$dir" "$mode" "$(data_rows "$dir/lost-users.csv")" "$(data_rows "$dir/sku-mismatch.csv")" \
    "$(grep -c '登记进入核对模式' "$dir/verify-mode.log" || true)" "${extra[*]-}" <<'EOF' | tee "$dir/checks.txt"
import json, pathlib, sys
d, mode, lost, mismatch, entered, extra = pathlib.Path(sys.argv[1]), *sys.argv[2:]
isolated = json.loads((d / "failover.json").read_text())["isolatedAtMsSinceMainStart"]
main_ms = json.loads((d / "summary.json").read_text())["mainDurationMs"]
checks = [(f"切主时刻 {isolated}ms 小于主轮用时 {main_ms:.0f}ms", 0 <= isolated < main_ms)]
if mode == "BROKER_CONFIRM":
    checks.append((f"lost-users.csv 数据行 {lost}，要求 0", lost == "0"))
    if "--sku-switch" in extra:
        checks.append((f"sku-mismatch.csv 数据行 {mismatch}，要求 0", mismatch == "0"))
    checks.append((f"verify-mode.log 里进入核对模式 {entered} 行，要求至少 1 行", entered.isdigit() and int(entered) > 0))
for text, ok in checks:
    print(("通过   " if ok else "没通过 ") + text)
sys.exit(0 if all(ok for _, ok in checks) else 1)
EOF

python3 -I - "$dir" <<'PYTHON'
import json, pathlib, sys
d = pathlib.Path(sys.argv[1])
s = json.loads((d / "summary.json").read_text())
w = json.loads((d / "windows.json").read_text())
m, r = s["main"], s["reconcile"]
last = w["allToldSuccessAtMs"] if w["usersToldSuccess"] == s["users"] else None
result = dict(main200=m["http200"], main202=m["http202"], lostUsers=r["toldSuccessButNotInDb"],
              finalRows=r["dbRows"], main202Percent=100*m["http202"]/m["requests"],
              usersToldSuccess=w["usersToldSuccess"], skuMismatch=r["toldSkuDiffersFromDb"],
              lastFirst200AfterMainSeconds=max(0, (last-s["mainDurationMs"])/1000) if last is not None else None,
              isolatedAtMsSinceMainStart=w["isolatedAtMsSinceMainStart"], mainSeconds=s["mainDurationMs"]/1000)
(d / "drill-summary.json").write_text(json.dumps(result, indent=2) + "\n")
PYTHON
restore
needs_restore=0
bench_end
