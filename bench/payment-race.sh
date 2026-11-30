#!/usr/bin/env bash
# 一次到期边界演练。正式窗口由 window.sh 连续调用三次。
source "$(dirname "$0")/lib.sh"
unset DEEPSEEK_API_KEY
export BENCH_WINDOW="${BENCH_WINDOW:-local-payment-$(date +%Y%m%d-%H%M%S)-$$}"
quota=2000
if bench_smoke_option "${1:-}"; then quota=200; shift; fi
[[ $# == 0 ]] || { log "用法：bench/payment-race.sh [--smoke]"; exit 2; }
compose_lock_hold "bench/payment-race.sh"
pid=""
work=""
cleanup() {
  if [[ -n "$pid" ]]; then kill "$pid" 2>/dev/null || true; wait "$pid" 2>/dev/null || true; fi
  [[ -z "$work" ]] || rm -rf "$work"
  bench_stop_monitor
  compose_lock_release
}
trap cleanup EXIT
trap 'exit 129' HUP
trap 'exit 130' INT
trap 'exit 143' TERM
bench_begin payment "${BENCH_RUN_NAME:-run-1}" ${smoke_args[@]+"${smoke_args[@]}"}
if ((bench_skipped)); then exit 0; fi
[[ -f "$JAR" ]] || { log "请先 make package"; exit 1; }
if [[ -z "$(mysql_root -e "SHOW DATABASES LIKE 'fairdrop_bench'")" ]]; then
  mysql_root -e "CREATE DATABASE fairdrop_bench CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci; GRANT ALL PRIVILEGES ON fairdrop_bench.* TO 'fairdrop'@'%';"
fi
# 空库先按最终形态建基础表，已有库再由迁移补齐列和索引。
docker exec -i -e MYSQL_PWD=fairdrop "$MYSQL" mysql -ufairdrop --default-character-set=utf8mb4 fairdrop_bench \
  <"$REPO_DIR/src/main/resources/db/schema.sql"
"$REPO_DIR/db/migrate.sh" fairdrop_bench
work=$(mktemp -d "$OUT_DIR/payment.XXXXXX")
port=${PAYMENT_BENCH_PORT:-18093}
export FAIRDROP_REAL_NAME_PEPPER="${FAIRDROP_REAL_NAME_PEPPER:-$(sed -n 's/^FAIRDROP_REAL_NAME_PEPPER=//p' "$REPO_DIR/.env.example")}"
java "${BENCH_JVM_ARGS[@]}" -jar "$JAR" --spring.profiles.active=dev,bench --fairdrop.ai.deepseek.base-url=http://127.0.0.1:9 \
  --server.address=127.0.0.1 --server.port="$port" --fairdrop.bench.seed-users="$((quota*3/2))" \
  --fairdrop.bench.token-file="$work/users.csv" --fairdrop.bench.admin-token-file="$work/admin.token" \
  --fairdrop.registration.ack-mode=SYNC_DB --fairdrop.payment.backfill-window=PT3M \
  --fairdrop.payment.close-interval=100ms --fairdrop.payment.query-interval=2s --fairdrop.payment.query-batch=5000 \
  >"$OUT_DIR/payment-app-$$.log" 2>&1 &
pid=$!
for _ in $(seq 1 360); do
  kill -0 "$pid" || { log "演练应用退出，见 bench/out/payment-app-$$.log"; exit 1; }
  [[ -s "$work/admin.token" ]] && break
  sleep .5
done
[[ -s "$work/admin.token" ]] || { log "演练应用启动超时"; exit 1; }
python3 -B "$BENCH_DIR/payment_race.py" "$port" "$work" "$dir" "$quota"
bench_end
