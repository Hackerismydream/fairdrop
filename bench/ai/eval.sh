#!/usr/bin/env bash
set +x
set +a
set -euo pipefail
unset model_credential
model_credential=${DEEPSEEK_API_KEY:-}
unset DEEPSEEK_API_KEY
source "$(dirname "$0")/../lib.sh"
cd "$REPO_DIR"

if [[ "${1:-}" == --smoke ]]; then smoke_args=(--smoke); shift; fi
suite=${1:?指定评测集}
shift
case "$suite" in
  announcements) feature=announcement-check; prompt_id=announcement-extract; max_calls=200 ;;
  *) log "未知评测集"; exit 2 ;;
esac
split=frozen runs=1 concurrency=4 prompt="$prompt_id@v1" stub=0 run_id="" verify_only=0
while (( $# )); do
  case "$1" in
    --verify-done) verify_only=1; shift ;;
    --stub) stub=1; shift ;;
    --smoke) smoke_args=(--smoke); shift ;;
    --split) split=$2; shift 2 ;;
    --runs) runs=$2; shift 2 ;;
    --concurrency) concurrency=$2; shift 2 ;;
    --max-calls) max_calls=$2; shift 2 ;;
    --prompt) prompt=$2; shift 2 ;;
    --run-id) run_id=$2; shift 2 ;;
    *) log "未知参数"; exit 2 ;;
  esac
done
[[ "$split" =~ ^(dev|frozen)$ && "$prompt" =~ ^${prompt_id}@v[0-9]+$ ]]
[[ -z "$run_id" || "$run_id" =~ ^[a-zA-Z0-9_-]{1,40}$ ]]
for n in "$runs" "$concurrency" "$max_calls"; do [[ "$n" =~ ^[1-9][0-9]*$ ]] || exit 2; done
if (( stub )); then
  model_credential=local-stub-only
elif (( verify_only )); then
  model_credential=""
elif [[ -z "$model_credential" ]]; then
  log "需要 DEEPSEEK_API_KEY"
  exit 2
fi
if [[ -z "${BENCH_WINDOW:-}" && "$split" == dev ]]; then smoke_args=(--smoke); fi
export BENCH_WINDOW="${BENCH_WINDOW:-local-ai-$(date +%Y%m%d-%H%M%S)-$$}"
compose_lock_hold "bench/ai/eval.sh $suite"
work=$(mktemp -d "$OUT_DIR/eval.XXXXXX")
app_pid="" stub_pid=""
cleanup() {
  local rc=$?
  if [[ -n "$app_pid" ]]; then kill "$app_pid" 2>/dev/null || true; wait "$app_pid" 2>/dev/null || true; fi
  if [[ -n "$stub_pid" ]]; then kill "$stub_pid" 2>/dev/null || true; wait "$stub_pid" 2>/dev/null || true; fi
  bench_stop_monitor
  if (( rc != 0 && stub )) && [[ -f "$work/app.log" ]]; then cp "$work/app.log" "$OUT_DIR/last-announcement-stub.log"; fi
  rm -rf "$work"
  compose_lock_release
}
trap cleanup EXIT
trap 'exit 129' HUP
trap 'exit 130' INT
trap 'exit 143' TERM
[[ -f "$JAR" ]] || { log "请先运行 make package"; exit 1; }
if [[ -z "$(mysql_root -e "SHOW DATABASES LIKE 'fairdrop_bench'")" ]]; then
  mysql_root -e "CREATE DATABASE fairdrop_bench CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci; GRANT ALL PRIVILEGES ON fairdrop_bench.* TO 'fairdrop'@'%';"
elif [[ -n "$(mysql_bench -e "SHOW TABLES LIKE 'fd_drop'")" ]]; then
  "$REPO_DIR/db/migrate.sh" fairdrop_bench
fi
cp "$JAR" "$work/application.jar"
JAR="$work/application.jar"
port=${AI_EVAL_PORT:-18090}
stub_port=${AI_STUB_PORT:-18091}
extra=()
if (( stub )); then
  python3 -I bench/ai/stub_llm.py --port "$stub_port" --oracle "bench/ai/$suite/dev.jsonl" "bench/ai/$suite/frozen.jsonl" >"$work/stub.log" 2>&1 &
  stub_pid=$!
  for _ in {1..100}; do kill -0 "$stub_pid"; curl -fsS "http://127.0.0.1:$stub_port/__stats" >/dev/null 2>&1 && break; sleep .1; done
  extra+=(--fairdrop.ai.deepseek.base-url="http://127.0.0.1:$stub_port" --fairdrop.ai.deepseek.prompt-header=true)
fi
policy=--fairdrop.ai.features.$feature
DEEPSEEK_API_KEY="$model_credential" FAIRDROP_REAL_NAME_PEPPER=dev-only-pepper-do-not-use-outside-local-machine java -Xmx600m -jar "$JAR" \
  --spring.profiles.active=dev,bench --server.address=127.0.0.1 --server.port="$port" \
  --fairdrop.bench.seed-users=1 --fairdrop.bench.token-file="$work/users.csv" --fairdrop.bench.admin-token-file="$work/admin.token" \
  "--fairdrop.ai.prompts.$prompt_id=${prompt#*@}" "$policy.max-retries=1" "$policy.schema-reask=1" \
  "$policy.acquire-timeout=120s" "$policy.max-concurrency=$concurrency" "$policy.daily-call-cap=2000" "$policy.daily-cost-cap-yuan=100" \
  "${extra[@]+"${extra[@]}"}" >"$work/app.log" 2>&1 &
app_pid=$!
unset model_credential
for _ in {1..240}; do kill -0 "$app_pid" || { log "评测应用启动失败"; exit 1; }; [[ -s "$work/admin.token" ]] && break; sleep .5; done
[[ -s "$work/admin.token" ]]
failed=0
for ((n=1;n<=runs;n++)); do
  name="$suite-$split-$n"
  if (( runs == 1 )); then name=${BENCH_RUN_NAME:-$name}; fi
  result=$(bench_path ai "$name")
  if (( verify_only )) && [[ ! -f "$result/DONE" ]]; then log "缺少待核对的 DONE"; exit 2; fi
  if [[ -s "$result.partial/attempts.jsonl" ]]; then
    log "已有派发记录且缺少 DONE，保留 $result.partial；请先按调用键核对"
    exit 2
  fi
  bench_begin ai "$name" ${smoke_args[@]+"${smoke_args[@]}"}
  expected_id=$run_id
  if [[ -n "$expected_id" && "$runs" != 1 ]]; then expected_id="$expected_id-$n"; fi
  if (( ! bench_skipped )); then
    id=${run_id:-"eval-$(date +%s)-$$"}
    (( runs == 1 )) || id="$id-$n"
    rc=0
    python3 -I "bench/ai/$suite/run_eval.py" "$split" "$id" "$concurrency" "$max_calls" "$prompt" "$port" "$work/admin.token" "$dir" "$stub" || rc=$?
    if (( rc > 1 )) || [[ ! -s "$dir/score.json" ]]; then
      bench_stop_monitor
      if [[ ! -e "$dir/FAILED" ]]; then
        echo '{"invariant":[],"validity":["评测未完成，请核对本轮元数据及派发记录"]}' >"$dir/FAILED"
      fi
      exit 2
    fi
    if (( rc != 0 )); then
      bench_stop_monitor
      echo '{"invariant":[],"validity":["评测含 skipped 或复用调用，详见 score.json"]}' >"$dir/FAILED"
      bench_archive_partial .failed
      log "本轮无效，结果保留在 $(dirname "$result")/.failed；可在同一窗口使用新 runId 补跑"
      failed=1
      continue
    fi
    bench_end
    log "结果 $result"
  else
    python3 -I "bench/ai/$suite/run_eval.py" "$split" "$expected_id" "$concurrency" "$max_calls" "$prompt" "$port" "$work/admin.token" "$result" "$stub" verify
  fi
  python3 -I -c 'import json,sys;sys.exit(0 if json.load(open(sys.argv[1]))["valid"] else 1)' "$result/score.json" || failed=1
done
exit "$failed"
