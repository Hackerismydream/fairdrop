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
run_name="${BENCH_RUN_NAME:-seed-$seed}"
result=$(bench_path draw "$run_name")
# 预检和调度器共用外壳与冻结余量。
draw_skin=trendy-toy
freeze_margin_seconds=120
if [[ ! -f "$result/DONE" ]]; then
  assert_replica_linked
  database=$(mysql_root -e "SELECT schema_name FROM information_schema.schemata WHERE schema_name='fairdrop_bench'")
  if [[ -z "$database" ]]; then
    mysql_root -e "CREATE DATABASE fairdrop_bench CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
                   GRANT ALL PRIVILEGES ON fairdrop_bench.* TO 'fairdrop'@'%';"
  else
    drop_table=$(mysql_bench -e "SELECT table_name FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='fd_drop'")
    if [[ -n "$drop_table" ]]; then
      "$REPO_DIR/db/migrate.sh" fairdrop_bench
      # 初始化和两场发售的固定等待预留十分钟，按人数为造数、冻结和复算另留时间。
      run_minutes=$((10 + 2 * ((users + 9999) / 10000)))
      run_end=$(mysql_bench -e "SELECT UTC_TIMESTAMP(3) + INTERVAL 8 HOUR + INTERVAL $run_minutes MINUTE")
      preflight_sql=$(cat "$BENCH_DIR/draw-preflight.sql")
      conflicts=$(mysql_bench -e "SET @active_skin='$draw_skin', @run_end='$run_end', @freeze_margin_seconds=$freeze_margin_seconds; $preflight_sql")
      if [[ -n "$conflicts" ]]; then
        log "以下 $draw_skin 发售可能在本次运行结束前（$run_end，UTC+8）自动冻结："
        printf 'id\tcloses_at\tdraw_freeze_at\tdraw_at\n%s\n' "$conflicts" >&2
        log "确认可以清空共享压测数据后，手动执行 bench/prepare.sh（重建 fairdrop_bench、清 Redis db 2 和 .bench 队列），再重跑同一窗口。"
        exit 1
      fi
    fi
  fi
fi
bench_begin draw "$run_name" ${smoke_args[@]+"${smoke_args[@]}"}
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
work=$(mktemp -d "$OUT_DIR/draw.XXXXXX")
app_log="$OUT_DIR/draw-app-$(date +%Y%m%d-%H%M%S)-$$.log"
port=${DRAW_BENCH_PORT:-18092}
export FAIRDROP_REAL_NAME_PEPPER="${FAIRDROP_REAL_NAME_PEPPER:-$(sed -n 's/^FAIRDROP_REAL_NAME_PEPPER=//p' "$REPO_DIR/.env.example")}"
cd "$REPO_DIR"
java "${BENCH_JVM_ARGS[@]}" -jar "$JAR" --spring.profiles.active=dev,bench \
  --fairdrop.skin="$draw_skin" --fairdrop.draw.freeze-margin="${freeze_margin_seconds}s" \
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
