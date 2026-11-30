#!/usr/bin/env bash
# 五段审核演练。输出和临时身份仅使用本机 bench 环境。
set -euo pipefail
unset DEEPSEEK_API_KEY
source "$(dirname "$0")/../lib.sh"
cd "$REPO_DIR"
if bench_smoke_option "${1:-}"; then shift; fi
[[ $# == 0 ]] || exit 2
export BENCH_WINDOW="${BENCH_WINDOW:-local-ai-moderation-$(date +%Y%m%d-%H%M%S)-$$}"
compose_lock_hold "bench/ai/moderation-drill.sh"
trap 'bench_stop_monitor; compose_lock_release' EXIT
bench_begin ai "${BENCH_RUN_NAME:-moderation-drill-1}" ${smoke_args[@]+"${smoke_args[@]}"}
(( bench_skipped == 0 )) || exit 0
[[ -f "$JAR" ]] || { log "请先运行 make package"; exit 1; }
if [[ -z "$(mysql_root -e "SHOW DATABASES LIKE 'fairdrop_bench'")" ]]; then
  mysql_root -e "CREATE DATABASE fairdrop_bench CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci; GRANT ALL PRIVILEGES ON fairdrop_bench.* TO 'fairdrop'@'%';"
elif [[ -n "$(mysql_bench -e "SHOW TABLES LIKE 'fd_drop'")" ]]; then
  db/migrate.sh fairdrop_bench
fi
python3 -BI bench/ai/moderation_drill.py "$JAR" "$dir" "$MYSQL" "${AI_DRILL_PORT:-18090}" "${AI_STUB_PORT:-18091}"
bench_end
