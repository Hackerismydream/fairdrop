#!/usr/bin/env bash
# 矩阵的一次独立运行。每个模式从相同的空库开始，先预热再测量。
source "$(dirname "$0")/lib.sh"
if bench_smoke_option "${1:-}"; then shift; fi
mode=${1:?}; label=${2:?}; concurrency=${3:?}; users=${4:?}; cpus=${5:-}
warmup="${BENCH_WARMUP_USERS:-20000}"
compose_lock_hold "mode-run $label"
restore_cpu() {
  if [[ -n "${restore_arg:-}" ]]; then
    docker update "$restore_arg" "$MYSQL" >/dev/null || return 1
    local restored
    restored="$(docker exec "$MYSQL" cat /sys/fs/cgroup/cpu.max)" || return 1
    echo "mysql cpu.max restored=$restored original=$original" >>"$dir/host-after.txt"
    [[ "$restored" == "$original" ]] || { log "MySQL CPU 配额未恢复"; return 1; }
    restore_arg=""
  fi
}
cleanup() {
  local failed=0
  restore_cpu || failed=1
  if [[ -n "${started_app:-}" ]]; then "$BENCH_DIR/app.sh" stop || failed=1; fi
  bench_stop_monitor
  compose_lock_release
  if (( failed )); then exit 1; fi
}
trap cleanup EXIT
trap 'exit 129' HUP
trap 'exit 130' INT
trap 'exit 143' TERM
bench_begin modes "$label" ${smoke_args[@]+"${smoke_args[@]}"}
(( ! bench_skipped )) || exit 0
"$BENCH_DIR/prepare.sh"
if [[ -n "$cpus" ]]; then
  original="$mysql_cpu_before"
  read -r quota period <<<"$original"
  restore_arg="--cpu-quota=-1"
  docker update --cpu-quota="$(awk -v p="$period" -v c="$cpus" 'BEGIN {printf "%.0f", p*c}')" "$MYSQL" >/dev/null
  limited="$(docker exec "$MYSQL" cat /sys/fs/cgroup/cpu.max)"
  echo "mysql cpus=$cpus cpu.max=$limited original=$original" >>"$dir/build.txt"
  awk -v c="$cpus" '$1=="max" || ($1/$2-c)^2 > 0.00000001 {exit 1}' <<<"$limited"
fi
started_app=1
"$BENCH_DIR/app.sh" start "$mode" "$(( users > warmup ? users : warmup ))"
bench_warmup "$label" "$warmup"
load_rc=0
BENCH_LOAD_DIR="$dir" "$BENCH_DIR/load.sh" "$label" "$concurrency" "$users" --db-cost || load_rc=$?
python3 -I "$BENCH_DIR/check-run.py" modes "$dir" "$mode" --load-exit "$load_rc"
"$BENCH_DIR/app.sh" stop
started_app=""
restore_cpu
bench_end
