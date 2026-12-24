#!/usr/bin/env bash
# 一次登记、截止、等待 ready 并按用户对账。父套件可把输出写入尚未发布的目录。
source "$(dirname "$0")/lib.sh"
if bench_smoke_option "${1:-}"; then shift; fi
label="${1:?结果名}"; concurrency="${2:?并发}"; users="${3:-100000}"
shift 3 || shift $#
# 单独 app.sh start 时这把锁由当前工作区的 JVM 持有。
if [[ -f "$OUT_DIR/app.pid" && "$(cat "$OUT_DIR/app.pid")" == "$(cat "$COMPOSE_LOCK/pid" 2>/dev/null || true)" ]] &&
    _lock_owner_alive "$COMPOSE_LOCK"; then
  export FAIRDROP_COMPOSE_LOCK_HELD="$COMPOSE_LOCK"
fi
compose_lock_hold "bench/load.sh $label"
cleanup() {
  if [[ -n "${stats_pid:-}" ]]; then kill "$stats_pid" 2>/dev/null || true; wait "$stats_pid" 2>/dev/null || true; fi
  bench_stop_monitor
  compose_lock_release
}
trap cleanup EXIT
trap 'exit 129' HUP
trap 'exit 130' INT
trap 'exit 143' TERM
if [[ -z "${BENCH_LOAD_DIR:-}" ]]; then
  bench_begin modes "$label" ${smoke_args[@]+"${smoke_args[@]}"}
  (( ! bench_skipped )) || exit 0
else
  dir="$BENCH_LOAD_DIR"
  mkdir -p "$dir"
fi
app_log=$(cat "$OUT_DIR/app.log.path")
grep -m1 '^registration JVM: ' "$app_log" >>"$dir/build.txt" || {
  log "应用日志缺少 JVM 启动参数，请用当前 bench/app.sh 重新启动登记压测应用"; exit 1;
}
grep -m1 'Bench config ' "$app_log" | sed 's/.*Bench config /Bench config /' >>"$dir/build.txt"
(
  echo "epochMs,container,cpuPercent,memUsage"
  while true; do
    bench_stats | sed "s/^/$(date +%s)000,/"
    sleep 3
  done
) >"$dir/docker-stats.csv" &
stats_pid=$!
cd "$REPO_DIR"
loadgen --out "$dir" --label "$label" --concurrency "$concurrency" --users "$users" \
  --app-pid "$(cat "$OUT_DIR/app.pid")" "$@" >/dev/null
python3 -I - "$dir/summary.json" "$users" <<'PY'
import json, os, sys
d = json.load(open(sys.argv[1]))
if not d["afterClose"]["ready"] or d["main"]["requests"] != int(sys.argv[2]):
    sys.exit("未到 ready 或主轮人数不符")
if os.getenv("BENCH_EXPECT_ALL_200") == "1":
    if d["main"]["http200"] != d["users"] or d["reconcile"]["dbRows"] != d["users"]:
        sys.exit("冒烟失败：主轮 200 人数或最终名单人数不符")
    print(f"冒烟通过，{d['users']} 个 200，库里 {d['reconcile']['dbRows']} 行", file=sys.stderr)
PY
# 监控进程持有结果目录中的文件，发布前先结束它。
kill "$stats_pid" 2>/dev/null || true
wait "$stats_pid" 2>/dev/null || true
stats_pid=""
if [[ -z "${BENCH_LOAD_DIR:-}" ]]; then bench_end; fi
log "完成 $label"
