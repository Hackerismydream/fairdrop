#!/usr/bin/env bash
# 先用 make package 构建当前分支的 jar。仅使用本机桩与 fairdrop_bench。
set -euo pipefail
source "$(dirname "$0")/../lib.sh"
compose_lock_hold "bench/ai/gateway-drill.sh"
cd "$REPO_DIR"
[[ -f "$JAR" ]] || { echo "请先运行 make package 构建当前 jar" >&2; exit 1; }
run_id="gateway-$(date +%Y%m%d-%H%M%S)-$$"
result="$RESULTS_DIR/local-ai-gateway-drill-$run_id"
mkdir -p "$result" "$OUT_DIR"
work=$(mktemp -d "$OUT_DIR/gateway.XXXXXX")
app_pid=""
stub_pid=""
cleanup() {
  if [[ -n "$app_pid" ]]; then kill "$app_pid" 2>/dev/null || true; wait "$app_pid" 2>/dev/null || true; fi
  if [[ -n "$stub_pid" ]]; then kill "$stub_pid" 2>/dev/null || true; wait "$stub_pid" 2>/dev/null || true; fi
  rm -rf "$work"
  compose_lock_release
}
trap cleanup EXIT
trap 'exit 130' INT TERM
app_port=${AI_DRILL_PORT:-18090}
stub_port=${AI_STUB_PORT:-18091}
if [[ -z "$(mysql_root -e "SHOW DATABASES LIKE 'fairdrop_bench'")" ]]; then
  mysql_root -e "CREATE DATABASE fairdrop_bench CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
                 GRANT ALL PRIVILEGES ON fairdrop_bench.* TO 'fairdrop'@'%';"
fi
python3 bench/ai/stub_llm.py --port "$stub_port" >"$result/stub.log" 2>&1 &
stub_pid=$!
for _ in {1..100}; do
  kill -0 "$stub_pid" || exit 1
  if curl -fsS "http://127.0.0.1:$stub_port/__stats" >/dev/null 2>&1; then break; fi
  sleep .1
done
export FAIRDROP_REAL_NAME_PEPPER=dev-only-pepper-do-not-use-outside-local-machine
export DEEPSEEK_API_KEY=local-stub-only
java -Xmx600m -jar "$JAR" --spring.profiles.active=dev,bench --server.address=127.0.0.1 --server.port="$app_port" \
    --fairdrop.bench.seed-users=1 --fairdrop.bench.token-file="$work/users.csv" --fairdrop.bench.admin-token-file="$work/admin.token" \
    --fairdrop.ai.deepseek.base-url="http://127.0.0.1:$stub_port" --fairdrop.ai.deepseek.prompt-header=true --fairdrop.ai.deepseek.connect-timeout=250ms \
    --fairdrop.ai.features.announcement-check.daily-call-cap=10000 --fairdrop.ai.features.announcement-check.attempt-timeout=1s \
    --fairdrop.ai.features.announcement-check.deadline=3s --fairdrop.ai.features.announcement-check.acquire-timeout=200ms \
    --fairdrop.ai.features.announcement-check.breaker.open-for=10s --fairdrop.ai.features.post-moderation.enabled=true \
    --fairdrop.ai.features.post-moderation.daily-call-cap=30 >"$result/app.log" 2>&1 &
app_pid=$!
for _ in {1..240}; do
  kill -0 "$app_pid" || { echo "应用启动失败，见 $result/app.log" >&2; exit 1; }
  [[ -s "$work/admin.token" ]] && break
  sleep .5
done
[[ -s "$work/admin.token" ]]
mysql_bench -e "DELETE FROM fd_ai_budget WHERE day=CURRENT_DATE AND feature IN ('ANNOUNCEMENT_CHECK','POST_MODERATION')"
python3 bench/ai/gateway_drill.py "$app_port" "$stub_port" "$work/admin.token" "$run_id" "$result" "$MYSQL"
