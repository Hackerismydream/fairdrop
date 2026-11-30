#!/usr/bin/env bash
# 先用 make package 构建当前分支的 jar。仅使用本机桩与 fairdrop_bench。
set -euo pipefail
unset DEEPSEEK_API_KEY
source "$(dirname "$0")/../lib.sh"
run_id="gateway-$(date +%Y%m%d-%H%M%S)-$$"
# 直接运行时分配独立的本地窗口；放宽环境检查仍须显式传 --smoke。
export BENCH_WINDOW="${BENCH_WINDOW:-local-ai-$run_id}"
if bench_smoke_option "${1:-}"; then shift; fi
[[ $# == 0 ]] || { log "用法：gateway-drill.sh [--smoke]"; exit 2; }
compose_lock_hold "bench/ai/gateway-drill.sh"
cd "$REPO_DIR"
work=""
app_pid=""
stub_pid=""
stop_drill() {
  if [[ -n "$app_pid" ]]; then kill "$app_pid" 2>/dev/null || true; wait "$app_pid" 2>/dev/null || true; app_pid=""; fi
  if [[ -n "$stub_pid" ]]; then kill "$stub_pid" 2>/dev/null || true; wait "$stub_pid" 2>/dev/null || true; stub_pid=""; fi
  if [[ -n "$work" ]]; then rm -rf "$work"; work=""; fi
}
cleanup() {
  local rc=$?
  stop_drill
  bench_stop_monitor
  if (( rc != 0 )) && [[ -d "${dir:-}" && ! -f "$dir/FAILED" ]]; then
    echo "网关演练中断，退出码 $rc" >>"$dir/checks.txt"
    printf '{"invariant":[],"validity":["网关演练中断，退出码 %d"]}\n' "$rc" >"$dir/FAILED"
  fi
  compose_lock_release
}
trap cleanup EXIT
trap 'exit 129' HUP
trap 'exit 130' INT
trap 'exit 143' TERM
bench_begin ai "${BENCH_RUN_NAME:-gateway-drill-1}" ${smoke_args[@]+"${smoke_args[@]}"}
(( bench_skipped == 0 )) || exit 0
[[ -f "$JAR" ]] || { log "请先运行 make package 构建当前 jar"; exit 1; }
work=$(mktemp -d "$OUT_DIR/gateway.XXXXXX")
app_port=${AI_DRILL_PORT:-18090}
stub_port=${AI_STUB_PORT:-18091}
if [[ -z "$(mysql_root -e "SHOW DATABASES LIKE 'fairdrop_bench'")" ]]; then
  mysql_root -e "CREATE DATABASE fairdrop_bench CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
                 GRANT ALL PRIVILEGES ON fairdrop_bench.* TO 'fairdrop'@'%';"
fi
python3 bench/ai/stub_llm.py --port "$stub_port" >"$dir/stub.log" 2>&1 &
stub_pid=$!
for _ in {1..100}; do
  kill -0 "$stub_pid" || exit 1
  if curl -fsS "http://127.0.0.1:$stub_port/__stats" >/dev/null 2>&1; then break; fi
  sleep .1
done
export FAIRDROP_REAL_NAME_PEPPER=dev-only-pepper-do-not-use-outside-local-machine
DEEPSEEK_API_KEY=local-stub-only java -Xmx600m -jar "$JAR" --spring.profiles.active=dev,bench --server.address=127.0.0.1 --server.port="$app_port" \
    --fairdrop.bench.seed-users=1 --fairdrop.bench.token-file="$work/users.csv" --fairdrop.bench.admin-token-file="$work/admin.token" \
    --fairdrop.ai.deepseek.base-url="http://127.0.0.1:$stub_port" --fairdrop.ai.deepseek.prompt-header=true --fairdrop.ai.deepseek.connect-timeout=250ms \
    --fairdrop.ai.features.announcement-check.daily-call-cap=10000 --fairdrop.ai.features.announcement-check.attempt-timeout=1s \
    --fairdrop.ai.features.announcement-check.deadline=3s --fairdrop.ai.features.announcement-check.acquire-timeout=200ms \
    --fairdrop.ai.features.announcement-check.breaker.open-for=10s --fairdrop.ai.features.post-moderation.enabled=true \
    --fairdrop.ai.features.post-moderation.daily-call-cap=30 >"$dir/app.log" 2>&1 &
app_pid=$!
for _ in {1..240}; do
  kill -0 "$app_pid" || { echo "应用启动失败，见 $dir/app.log" >&2; exit 1; }
  [[ -s "$work/admin.token" ]] && break
  sleep .5
done
[[ -s "$work/admin.token" ]]
mysql_bench -e "DELETE FROM fd_ai_budget WHERE day=CURRENT_DATE AND feature IN ('ANNOUNCEMENT_CHECK','POST_MODERATION')"
python3 bench/ai/gateway_drill.py "$app_port" "$stub_port" "$work/admin.token" "$run_id" "$dir" "$MYSQL" "${BENCH_WINDOW}"
stop_drill
bench_end
