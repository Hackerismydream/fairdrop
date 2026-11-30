#!/usr/bin/env bash
set +x
set +a
set -euo pipefail
case "${1:-}" in
  cs)
    shift
    cd "${BASH_SOURCE[0]%/*}/../.."
    exec bench/ai/cs/run.sh "$@"
    ;;
  posts) shift ;;
  *) echo '用法：bench/ai/eval.sh posts|cs [本套参数]' >&2; exit 2 ;;
esac
# Keep credentials out of probes, Python workers and stub process environments.
unset model_credential
model_credential=${DEEPSEEK_API_KEY:-}
unset DEEPSEEK_API_KEY
source "$(dirname "$0")/../lib.sh"
cd "$REPO_DIR"
first_round=1
model=${FAIRDROP_AI_DEEPSEEK_MODEL:-deepseek-flash}
split=frozen runs=1 concurrency=4 max_calls="" prompt=post-moderation@v1 stub=0 timeouts=eval run_id="" timeout_rate=0
while (( $# )); do
  case "$1" in
    --stub) stub=1; shift ;;
    --smoke) smoke_args=(--smoke); shift ;;
    --split) split=$2; shift 2 ;;
    --round) first_round=$2; shift 2 ;;
    --runs) runs=$2; shift 2 ;;
    --concurrency) concurrency=$2; shift 2 ;;
    --max-calls) max_calls=$2; shift 2 ;;
    --prompt) prompt=$2; shift 2 ;;
    --run-id) run_id=$2; shift 2 ;;
    --timeouts) timeouts=$2; shift 2 ;;
    --timeout-rate) timeout_rate=$2; shift 2 ;;
    *) log "未知参数"; exit 2 ;;
  esac
done
[[ "$split" =~ ^(frozen|dev|human)$ && "$timeouts" =~ ^(eval|prod)$ && "$prompt" =~ ^post-moderation@v[0-9]+$ ]]
[[ $split == dev || -s bench/ai/posts/frozen.jsonl ]] || { log "frozen 还没生成，只能跑 dev"; exit 2; }
[[ -s "bench/ai/posts/$split.jsonl" ]] || { log "$split 还没生成"; exit 2; }
[[ -z "$run_id" || "$run_id" =~ ^[A-Za-z0-9_-]{1,40}$ ]]
if [[ $timeouts == prod ]]; then attempt=3 deadline=5 max_calls=${max_calls:-1500}; else attempt=10 deadline=20 max_calls=${max_calls:-800}; fi
for number in "$first_round" "$runs" "$concurrency" "$max_calls"; do [[ "$number" =~ ^[1-9][0-9]*$ ]] || exit 2; done
if (( stub )); then model_credential=local-stub-only; else [[ -n "$model_credential" ]] || { log "请在终端设置 DEEPSEEK_API_KEY"; exit 2; }; fi
python3 -I bench/ai/posts/check_leak.py
# dev 是锁定提示词前的质量检查。独立本地运行记录 VM 时钟偏差，正式窗口保留严格检查。
if [[ -z "${BENCH_WINDOW:-}" && "$split" == dev ]]; then smoke_args=(--smoke); fi
export BENCH_WINDOW="${BENCH_WINDOW:-local-ai-$(date +%Y%m%d-%H%M%S)-$$}"
compose_lock_hold "bench/ai/eval.sh posts"
work=$(mktemp -d "$OUT_DIR/eval.XXXXXX")
app_pid="" stub_pid="" verdict=""
cleanup() {
  local rc=$?
  if [[ -n "$app_pid" ]]; then kill "$app_pid" 2>/dev/null || true; wait "$app_pid" 2>/dev/null || true; fi
  if [[ -n "$stub_pid" ]]; then kill "$stub_pid" 2>/dev/null || true; wait "$stub_pid" 2>/dev/null || true; fi
  bench_stop_monitor
  if (( rc != 0 && stub )) && [[ $split != human ]] && [[ -f "$work/app.log" ]]; then
    cp "$work/app.log" "$OUT_DIR/last-post-eval-stub.log"
    log "桩应用的诊断日志见 bench/out/last-post-eval-stub.log"
  fi
  rm -rf "$work"
  compose_lock_release
  if [[ -n "$verdict" ]]; then printf '%s\n' "$verdict"; fi
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
[[ -f "$JAR" ]] || { log "请先从本分支运行 make package"; exit 1; }
# 后台 JVM 仍会从嵌套 jar 延迟加载类。当前分支可在运行期间继续构建。
cp "$JAR" "$work/application.jar"
JAR="$work/application.jar"
cp "bench/ai/posts/$split.jsonl" "$work/data.jsonl"
python3 -I bench/ai/posts/receipt.py identity "$work/data.jsonl" "$JAR" "$split" "$prompt" "$timeouts" \
  "$model" "$stub" "$timeout_rate" "$max_calls" "$concurrency" >"$work/base.json"
start_eval() {
  if [[ -z "$(mysql_root -e "SHOW DATABASES LIKE 'fairdrop_bench'")" ]]; then
    mysql_root -e "CREATE DATABASE fairdrop_bench CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci; GRANT ALL PRIVILEGES ON fairdrop_bench.* TO 'fairdrop'@'%';"
  elif [[ -n "$(mysql_bench -e "SHOW TABLES LIKE 'fd_drop'")" ]]; then
    "$REPO_DIR/db/migrate.sh" fairdrop_bench
  fi
  port=${AI_EVAL_PORT:-18090}
  stub_port=${AI_STUB_PORT:-18091}
  extra=(--fairdrop.ai.deepseek.base-url=https://api.deepseek.com)
  if (( stub )); then
    python3 -I bench/ai/stub_llm.py --port "$stub_port" --posts-oracle "$work/data.jsonl" --timeout-rate "$timeout_rate" --hang-ms 15000 >"$work/stub.log" 2>&1 &
    stub_pid=$!
    for _ in {1..100}; do kill -0 "$stub_pid"; curl -fsS "http://127.0.0.1:$stub_port/__stats" >/dev/null 2>&1 && break; sleep .1; done
    extra=(--fairdrop.ai.deepseek.base-url="http://127.0.0.1:$stub_port" --fairdrop.ai.deepseek.prompt-header=true)
  fi
  feature=--fairdrop.ai.features.post-moderation
  DEEPSEEK_API_KEY="$model_credential" FAIRDROP_REAL_NAME_PEPPER=dev-only-pepper-do-not-use-outside-local-machine java -Xmx600m -jar "$JAR" \
    --fairdrop.ai.provider=deepseek --spring.profiles.active=dev,bench --fairdrop.moderation.workers-enabled=false --server.address=127.0.0.1 --server.port="$port" \
    --fairdrop.bench.seed-users=1 --fairdrop.bench.token-file="$work/users.csv" --fairdrop.bench.admin-token-file="$work/admin.token" \
    --fairdrop.moderation.rules-directory=classpath:moderation/rules/ --fairdrop.moderation.rules-version=v1 \
    --fairdrop.ai.deepseek.model="$model" --fairdrop.ai.prompts.post-moderation="${prompt#*@}" "$feature.attempt-timeout=${attempt}s" "$feature.deadline=${deadline}s" \
    "$feature.acquire-timeout=120s" "$feature.max-concurrency=$concurrency" "$feature.daily-call-cap=2000" "$feature.daily-cost-cap-yuan=25" \
    "${extra[@]+"${extra[@]}"}" >"$work/app.log" 2>&1 &
  app_pid=$!
  unset model_credential
  for _ in {1..240}; do kill -0 "$app_pid" || { log "评测应用启动失败"; exit 1; }; [[ -s "$work/admin.token" ]] && break; sleep .5; done
  [[ -s "$work/admin.token" ]]
}
all_valid=true
for ((n=first_round;n<first_round+runs;n++)); do
  name="posts-$split-$n"
  [[ $timeouts == eval ]] || name="posts-prodtimeout-$split-$n"
  id=${run_id:-"eval-$(date +%s)-$$"}
  (( runs == 1 )) || id="$id-$n"
  result=$(bench_path ai "$name")
  python3 -I bench/ai/posts/receipt.py prepare "$result" "$work/base.json" \
    "$id" "$run_id" "$work/request.json"
  if [[ ! -f "$result/DONE" && -z "$app_pid" ]]; then start_eval; fi
  bench_begin ai "$name" ${smoke_args[@]+"${smoke_args[@]}"}
  if (( bench_skipped == 0 )); then
    rc=0
    python3 -I bench/ai/posts/run_eval.py "$work/request.json" "$work/data.jsonl" "$port" "$work/admin.token" "$dir" || rc=$?
    (( rc < 2 )) || exit "$rc"
    bench_end
  fi
  valid=$(python3 -I -c 'import json, sys; print(str(json.load(open(sys.argv[1]))["valid"]).lower())' "$result/score.json")
  if [[ $valid == false ]]; then all_valid=false; fi
  log "结果 $result"
done
verdict="valid=$all_valid"
if [[ $all_valid == false ]]; then
  [[ $timeouts == prod ]] || exit 1
  verdict+='（照生产超时，预期）'
fi
