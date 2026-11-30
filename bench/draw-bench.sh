#!/usr/bin/env bash
# bench/draw-bench.sh [--smoke] --seed s1 [--users 10000]
source "$(dirname "$0")/lib.sh"
unset DEEPSEEK_API_KEY
export BENCH_WINDOW="${BENCH_WINDOW:-local-draw-$(date +%Y%m%d-%H%M%S)-$$}"
if bench_smoke_option "${1:-}"; then shift; fi
seed=s1
users=100000
while (($#)); do
  case "$1" in
    --seed) seed="${2:?--seed 缺少值}"; shift 2 ;;
    --users) users="${2:?--users 缺少值}"; shift 2 ;;
    *) log "用法：draw-bench.sh [--smoke] [--seed s1] [--users 人数]"; exit 2 ;;
  esac
done
[[ "$seed" =~ ^[a-zA-Z0-9_-]{1,64}$ ]] || { log "无效的公开测试种子"; exit 2; }
[[ "$users" =~ ^[1-9][0-9]{0,5}$ ]] && ((users >= 2 && users <= 100000)) || { log "人数须为 2 到 100000"; exit 2; }
if [[ "$BENCH_WINDOW" != local-* && "$users" != 100000 ]]; then log "正式窗口使用十万条登记"; exit 2; fi
compose_lock_hold "bench/draw-bench.sh --seed $seed --users $users"
work=""
pid=""
cleanup() {
  local rc=$?
  if [[ -n "$pid" ]]; then kill "$pid" 2>/dev/null || true; wait "$pid" 2>/dev/null || true; fi
  if [[ -n "$work" ]]; then rm -rf "$work"; fi
  bench_stop_monitor
  if ((rc != 0)) && [[ -d "${dir:-}" && ! -f "$dir/FAILED" ]]; then
    printf '{"invariant":[],"validity":["抽签演练中断，退出码 %d"]}\n' "$rc" >"$dir/FAILED"
  fi
  compose_lock_release
}
trap cleanup EXIT
trap 'exit 129' HUP
trap 'exit 130' INT
trap 'exit 143' TERM

[[ -f "$JAR" ]] || { log "请先运行 make package 构建当前 jar"; exit 1; }
bench_begin draw "${BENCH_RUN_NAME:-seed-$seed}" ${smoke_args[@]+"${smoke_args[@]}"}
if ((bench_skipped)); then
  python3 -I - "$result/summary.json" "$seed" "$users" <<'PYTHON'
import json, sys
with open(sys.argv[1]) as report:
    summary = json.load(report)
if (summary["seed"], summary["users"]) != (sys.argv[2], int(sys.argv[3])):
    sys.exit("同名结果的种子或人数不同，请换窗口")
if not (summary.get("hitOriginalRound") is True and summary.get("originalRoundSlackMillis", 0) > 0):
    sys.exit("同名结果缺少命中原轮次和正余裕的证据，请换窗口")
PYTHON
  exit 0
fi
printf '%s\n' "draw JVM: ${BENCH_JVM_ARGS[*]}" >>"$dir/build.txt"
assert_replica_linked
# 保留既有压测数据。旧库只跑幂等迁移，新库由 bench profile 的 schema.sql 建表。
if [[ -z "$(mysql_root -e "SHOW DATABASES LIKE 'fairdrop_bench'")" ]]; then
  mysql_root -e "CREATE DATABASE fairdrop_bench CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
                 GRANT ALL PRIVILEGES ON fairdrop_bench.* TO 'fairdrop'@'%';"
elif [[ -n "$(mysql_bench -e "SHOW TABLES LIKE 'fd_drop'")" ]]; then
  "$REPO_DIR/db/migrate.sh" fairdrop_bench
fi
work=$(mktemp -d "$OUT_DIR/draw.XXXXXX")
app_log="$OUT_DIR/draw-app-$(date +%Y%m%d-%H%M%S)-$$.log"
port=${DRAW_BENCH_PORT:-18092}
export FAIRDROP_REAL_NAME_PEPPER="${FAIRDROP_REAL_NAME_PEPPER:-$(sed -n 's/^FAIRDROP_REAL_NAME_PEPPER=//p' "$REPO_DIR/.env.example")}"
cd "$REPO_DIR"
java "${BENCH_JVM_ARGS[@]}" -jar "$JAR" --spring.profiles.active=dev,bench \
  --server.address=127.0.0.1 --server.port="$port" --fairdrop.draw.fixed-seed="$seed" \
  --fairdrop.bench.seed-users="$users" --fairdrop.bench.token-file="$work/users.csv" \
  --fairdrop.bench.admin-token-file="$work/admin.token" --logging.level.com.fairdrop.draw.timing=DEBUG \
  >"$app_log" 2>&1 &
pid=$!
for _ in $(seq 1 360); do
  kill -0 "$pid" || { log "压测应用退出，见 $app_log"; exit 1; }
  [[ -s "$work/admin.token" ]] && break
  sleep .5
done
[[ -s "$work/admin.token" ]] || { log "压测用户初始化超时，见 $app_log"; exit 1; }
python3 -BI "$BENCH_DIR/draw_bench.py" collect "$dir" "$port" "$work/admin.token" "$seed" "$users"
kill "$pid"
wait "$pid" || [[ $? == 143 ]]
pid=""
python3 -BI "$BENCH_DIR/draw_bench.py" finish "$dir" "$app_log"
bench_end
