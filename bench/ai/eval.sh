#!/usr/bin/env bash
set +x
set +a
set -euo pipefail
if [[ ${1:-} == cs ]]; then
  shift
  cd "${BASH_SOURCE[0]%/*}/../.."
  exec bench/ai/cs/run.sh "$@"
fi
# Keep credentials out of probes, Python workers and stub process environments.
unset model_credential
model_credential=${DEEPSEEK_API_KEY:-}
unset DEEPSEEK_API_KEY
source "$(dirname "$0")/../lib.sh"
cd "$REPO_DIR"
if [[ "${1:-}" == --smoke ]]; then smoke_args=(--smoke); shift; fi
suite=${1:?指定评测集}
shift
case "$suite" in
  posts) prompt_id=post-moderation ;;
  announcements) prompt_id=announcement-extract ;;
  *) log "未知评测集"; exit 2 ;;
esac
first_round=1
model=${FAIRDROP_AI_DEEPSEEK_MODEL:-deepseek-flash}
split=frozen runs=1 concurrency=4 max_calls="" prompt="$prompt_id@v1" stub=0 timeouts=eval run_id="" timeout_rate=0 verify_only=0
while (( $# )); do
  case "$1" in
    --stub) stub=1; shift ;;
    --smoke) smoke_args=(--smoke); shift ;;
    --split) split=$2; shift 2 ;;
    --runs) runs=$2; shift 2 ;;
    --concurrency) concurrency=$2; shift 2 ;;
    --max-calls) max_calls=$2; shift 2 ;;
    --prompt) prompt=$2; shift 2 ;;
    --run-id) run_id=$2; shift 2 ;;
    --verify-done) verify_only=1; shift ;;
    --round|--timeouts|--timeout-rate)
      [[ $suite == posts ]] || { log "$1 只适用于 posts"; exit 2; }
      case "$1" in
        --round) first_round=$2 ;;
        --timeouts) timeouts=$2 ;;
        --timeout-rate) timeout_rate=$2 ;;
      esac
      shift 2 ;;
    *) log "未知参数"; exit 2 ;;
  esac
done
[[ "$prompt" =~ ^${prompt_id}@v[0-9]+$ && ( -z "$run_id" || "$run_id" =~ ^[a-zA-Z0-9_-]{1,40}$ ) ]]
if [[ $suite == posts ]]; then
  [[ "$split" =~ ^(frozen|dev|human)$ && "$timeouts" =~ ^(eval|prod)$ ]]
  [[ $split == dev || -s bench/ai/posts/frozen.jsonl ]] || { log "frozen 还没生成，只能跑 dev"; exit 2; }
  [[ -s "bench/ai/posts/$split.jsonl" ]] || { log "$split 还没生成"; exit 2; }
  if [[ $timeouts == prod ]]; then attempt=3 deadline=5 max_calls=${max_calls:-1500}; else attempt=10 deadline=20 max_calls=${max_calls:-800}; fi
  python3 -I bench/ai/posts/check_leak.py
else
  [[ "$split" =~ ^(dev|frozen)$ ]]
  max_calls=${max_calls:-200}
fi
for n in "$first_round" "$runs" "$concurrency" "$max_calls"; do [[ "$n" =~ ^[1-9][0-9]*$ ]] || exit 2; done
if [[ -z "${BENCH_WINDOW:-}" && "$split" == dev ]]; then smoke_args=(--smoke); fi
export BENCH_WINDOW="${BENCH_WINDOW:-local-ai-$(date +%Y%m%d-%H%M%S)-$$}"
compose_lock_hold "bench/ai/eval.sh $suite"
work=$(mktemp -d "$OUT_DIR/eval.XXXXXX")
app_pid="" stub_pid="" verdict=""
cleanup() {
  local rc=$?
  if [[ -n "$app_pid" ]]; then kill "$app_pid" 2>/dev/null || true; wait "$app_pid" 2>/dev/null || true; fi
  if [[ -n "$stub_pid" ]]; then kill "$stub_pid" 2>/dev/null || true; wait "$stub_pid" 2>/dev/null || true; fi
  bench_stop_monitor
  if (( rc != 0 && stub )) && [[ $split != human ]] && [[ -f "$work/app.log" ]]; then
    local diag=last-announcement-stub.log
    if [[ $suite == posts ]]; then diag=last-post-eval-stub.log; fi
    cp "$work/app.log" "$OUT_DIR/$diag"
    log "桩应用的诊断日志见 bench/out/$diag"
  fi
  rm -rf "$work"
  compose_lock_release
  if [[ -n "$verdict" ]]; then printf '%s\n' "$verdict"; fi
}
trap cleanup EXIT
trap 'exit 129' HUP
trap 'exit 130' INT
trap 'exit 143' TERM
[[ -f "$JAR" ]] || { log "请先从本分支运行 make package"; exit 1; }
# 后台 JVM 仍会从嵌套 jar 延迟加载类。当前分支可在运行期间继续构建。
cp "$JAR" "$work/application.jar"
JAR="$work/application.jar"
start_eval() {
  if (( stub )); then model_credential=local-stub-only
  elif (( verify_only )); then model_credential=""
  elif [[ -z "$model_credential" ]]; then log "需要 DEEPSEEK_API_KEY"; exit 2
  fi

  if [[ -z "$(mysql_root -e "SHOW DATABASES LIKE 'fairdrop_bench'")" ]]; then
    mysql_root -e "CREATE DATABASE fairdrop_bench CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci; GRANT ALL PRIVILEGES ON fairdrop_bench.* TO 'fairdrop'@'%';"
  elif [[ -n "$(mysql_bench -e "SHOW TABLES LIKE 'fd_drop'")" ]]; then
    "$REPO_DIR/db/migrate.sh" fairdrop_bench
  fi
  port=${AI_EVAL_PORT:-18090}
  stub_port=${AI_STUB_PORT:-18091}
  extra=()
  if [[ $suite == posts ]]; then
    feature=--fairdrop.ai.features.post-moderation
    oracle=(--posts-oracle "$work/data.jsonl" --timeout-rate "$timeout_rate" --hang-ms 15000)
    policy=(--fairdrop.ai.provider=deepseek --fairdrop.ai.deepseek.model="$model"
      --fairdrop.moderation.rules-directory=classpath:moderation/rules/ --fairdrop.moderation.rules-version=v1
      "$feature.attempt-timeout=${attempt}s" "$feature.deadline=${deadline}s" "$feature.daily-cost-cap-yuan=25")
    extra=(--fairdrop.ai.deepseek.base-url=https://api.deepseek.com)
  else
    feature=--fairdrop.ai.features.announcement-check
    oracle=(--oracle "bench/ai/announcements/$split.jsonl")
    policy=("$feature.max-retries=1" "$feature.schema-reask=1" "$feature.daily-cost-cap-yuan=100")
  fi
  if (( stub )); then
    python3 -I bench/ai/stub_llm.py --port "$stub_port" "${oracle[@]}" >"$work/stub.log" 2>&1 &
    stub_pid=$!
    for _ in {1..100}; do kill -0 "$stub_pid"; curl -fsS "http://127.0.0.1:$stub_port/__stats" >/dev/null 2>&1 && break; sleep .1; done
    extra=(--fairdrop.ai.deepseek.base-url="http://127.0.0.1:$stub_port" --fairdrop.ai.deepseek.prompt-header=true)
  fi
  DEEPSEEK_API_KEY="$model_credential" FAIRDROP_REAL_NAME_PEPPER=dev-only-pepper-do-not-use-outside-local-machine java -Xmx600m -jar "$JAR" \
    --spring.profiles.active=dev,bench --fairdrop.moderation.workers-enabled=false --server.address=127.0.0.1 --server.port="$port" \
    --fairdrop.bench.seed-users=1 --fairdrop.bench.token-file="$work/users.csv" --fairdrop.bench.admin-token-file="$work/admin.token" \
    "--fairdrop.ai.prompts.$prompt_id=${prompt#*@}" "$feature.acquire-timeout=120s" "$feature.max-concurrency=$concurrency" \
    "$feature.daily-call-cap=2000" "${policy[@]}" "${extra[@]+"${extra[@]}"}" >"$work/app.log" 2>&1 &
  app_pid=$!
  unset model_credential
  for _ in {1..240}; do kill -0 "$app_pid" || { log "评测应用启动失败"; exit 1; }; [[ -s "$work/admin.token" ]] && break; sleep .5; done
  [[ -s "$work/admin.token" ]]
}
if [[ $suite == posts ]]; then
  source bench/ai/posts/rounds.sh
else
  source bench/ai/announcements/rounds.sh
fi
