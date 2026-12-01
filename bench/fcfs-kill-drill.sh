#!/usr/bin/env bash
# 只运行本次启动的 bench JVM，保留各轮的发售、订单、请求和独立审计。
source "$(dirname "$0")/lib.sh"
unset DEEPSEEK_API_KEY
export BENCH_WINDOW="${BENCH_WINDOW:-local-fcfs-$(date +%Y%m%d-%H%M%S)-$$}"
users=100000
if bench_smoke_option "${1:-}"; then users=10000; shift; fi
control=()
if [[ $users == 10000 && "${1:-}" == --confirm-boundary ]]; then control+=(--confirm-boundary); shift; fi
[[ $# == 0 ]] || { log "用法：bench/fcfs-kill-drill.sh [--smoke [--confirm-boundary]]"; exit 2; }
compose_lock_hold "fcfs kill drill"
trap 'bench_stop_monitor; compose_lock_release' EXIT
bench_begin fcfs "${BENCH_RUN_NAME:-run-1}" ${smoke_args[@]+"${smoke_args[@]}"}
if ((bench_skipped)); then exit 0; fi
[[ -f "$JAR" ]] || { log "请先 make package"; exit 1; }
if [[ -z "$(mysql_root -e "SHOW DATABASES LIKE 'fairdrop_bench'")" ]]; then
  mysql_root -e "CREATE DATABASE fairdrop_bench CHARACTER SET utf8mb4; GRANT ALL PRIVILEGES ON fairdrop_bench.* TO 'fairdrop'@'%';"
fi
docker exec -i -e MYSQL_PWD=fairdrop "$MYSQL" mysql -ufairdrop --default-character-set=utf8mb4 fairdrop_bench < "$REPO_DIR/src/main/resources/db/schema.sql"
"$REPO_DIR/db/migrate.sh" fairdrop_bench
export FAIRDROP_REAL_NAME_PEPPER="${FAIRDROP_REAL_NAME_PEPPER:-$(sed -n 's/^FAIRDROP_REAL_NAME_PEPPER=//p' "$REPO_DIR/.env.example")}"
python3 -B "$BENCH_DIR/fcfs_drill.py" "$JAR" "$dir" "$users" ${control[@]+"${control[@]}"}
bench_end
