#!/usr/bin/env bash
# 一种确认模式的整套登记压测：
#   1. prepare.sh 清出一份干净的压测数据，起应用（准备 10 万用户和 token）；
#   2. 冒烟：1000 人、并发 50，要求全部 200、库里正好 1000 行；
#   3. 预热：2 万人、并发 200（JIT 预热，不计入结果）；
#   4. 正式：10 万人各登记一次，默认并发 200 和 500 各一轮，每轮一场新发售。
#   bench/run-load-suite.sh BROKER_CONFIRM|REDIS_STREAM|SYNC_DB [并发列表，默认 "200 500"] [结果目录名前缀，默认按模式]
# 结果目录：<前缀>-smoke、<前缀>-warmup、<前缀>-c<并发>。已有 DONE 的轮次会跳过。
source "$(dirname "$0")/lib.sh"
if bench_smoke_option "${1:-}"; then shift; fi
compose_lock_hold "bench/run-load-suite.sh $*"

mode="${1:?BROKER_CONFIRM、REDIS_STREAM 或 SYNC_DB}"
levels="${2:-200 500}"
tag="${3:-$(echo "$mode" | tr 'A-Z_' 'a-z-')}"

users="${BENCH_USERS:-100000}"
warmup="${BENCH_WARMUP_USERS:-20000}"
seed=$(( users > warmup ? users : warmup ))
(( seed >= 1000 )) || seed=1000
export BENCH_ROOT_PID="${BENCH_ROOT_PID:-$$}"
complete=true
names=("$tag-smoke" "$tag-warmup")
for c in $levels; do names+=("$tag-c$c"); done
for name in "${names[@]}"; do
  target="$(bench_path modes "$name")"
  [[ ! -e "$target" || -f "$target/DONE" ]] || { log "保留历史目录 ${target}，请换结果名"; exit 1; }
  [[ -f "$target/DONE" ]] || complete=false
done
if $complete; then log "整套已完成 $tag"; exit 0; fi
bench_require_unlimited_mysql "$(docker exec "$MYSQL" cat /sys/fs/cgroup/cpu.max)"
cleanup() {
  local failed=0
  "$BENCH_DIR/app.sh" stop || failed=1
  if [[ -n "${scratch:-}" ]]; then rm -rf "$scratch"; fi
  compose_lock_release
  if (( failed )); then exit 1; fi
}
trap cleanup EXIT
trap 'exit 129' HUP
trap 'exit 130' INT
trap 'exit 143' TERM
"$BENCH_DIR/prepare.sh"
"$BENCH_DIR/app.sh" start "$mode" "$seed"

BENCH_EXPECT_ALL_200=1 "$BENCH_DIR/load.sh" ${smoke_args[@]+"${smoke_args[@]}"} "$tag-smoke" 50 1000

if [[ -f "$(bench_path modes "$tag-warmup")/DONE" ]]; then
  # 续跑时 JVM 是新起的，仍须预热。已发布的预热结果保留。
  scratch="$(mktemp -d "$OUT_DIR/warmup.XXXXXX")"
  BENCH_LOAD_DIR="$scratch" "$BENCH_DIR/load.sh" ${smoke_args[@]+"${smoke_args[@]}"} "$tag-warmup" 200 "$warmup"
else
  "$BENCH_DIR/load.sh" ${smoke_args[@]+"${smoke_args[@]}"} "$tag-warmup" 200 "$warmup"
fi
for c in $levels; do
  "$BENCH_DIR/load.sh" ${smoke_args[@]+"${smoke_args[@]}"} "$tag-c$c" "$c" "$users"
done
