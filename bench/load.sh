#!/usr/bin/env bash
# 跑一次登记压测（应用要先用 bench/app.sh start 起好）。
#   bench/load.sh <结果目录名> <并发> [用户数，默认全部] [LoadGen 的其他参数...]
# 压测期间每 3 秒记一次 docker stats（容器 CPU、内存），写到结果目录的 docker-stats.csv。
source "$(dirname "$0")/lib.sh"

label="${1:?结果目录名}"
concurrency="${2:?并发}"
users="${3:-100000}"
shift 3 || shift $#
dir="$RESULTS_DIR/$label"
rm -rf "$dir"
mkdir -p "$dir"

(
  echo "epochMs,container,cpuPercent,memUsage"
  while true; do
    ts="$(date +%s)000"
    docker stats --no-stream --format '{{.Name}},{{.CPUPerc}},{{.MemUsage}}' 2>/dev/null \
      | grep '^fairdrop-' | sed "s/^/$ts,/"
    sleep 3
  done
) >"$dir/docker-stats.csv" &
stats_pid=$!
trap 'kill $stats_pid 2>/dev/null || true' EXIT

loadgen --out "$dir" --label "$label" --concurrency "$concurrency" --users "$users" \
  --app-pid "$(cat "$OUT_DIR/app.pid")" "$@" >/dev/null
log "完成：$dir/summary.json"
