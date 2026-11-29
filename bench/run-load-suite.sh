#!/usr/bin/env bash
# 一种确认模式的整套登记压测：
#   1. prepare.sh 清出一份干净的压测数据，起应用（准备 10 万用户和 token）；
#   2. 冒烟：1000 人、并发 50，要求全部 200、库里正好 1000 行；
#   3. 预热：2 万人、并发 200（JIT 预热，不计入结果）；
#   4. 正式：10 万人各登记一次，默认并发 200 和 500 各一轮，每轮一场新发售。
#   bench/run-load-suite.sh BROKER_CONFIRM|REDIS_STREAM|SYNC_DB [并发列表，默认 "200 500"] [结果目录名前缀，默认按模式]
# 结果目录：<前缀>-smoke、<前缀>-warmup、<前缀>-c<并发>。已经存在的会被覆盖，换并发档位时记得换前缀。
source "$(dirname "$0")/lib.sh"
compose_lock_hold "bench/run-load-suite.sh $*"

mode="${1:?BROKER_CONFIRM、REDIS_STREAM 或 SYNC_DB}"
levels="${2:-200 500}"
tag="${3:-$(echo "$mode" | tr 'A-Z_' 'a-z-')}"

"$BENCH_DIR/prepare.sh"
"$BENCH_DIR/app.sh" start "$mode" 100000
trap '"$BENCH_DIR/app.sh" stop; compose_lock_release' EXIT

"$BENCH_DIR/load.sh" "$tag-smoke" 50 1000
python3 - "$RESULTS_DIR/$tag-smoke/summary.json" <<'EOF'
import json, sys
d = json.load(open(sys.argv[1]))
ok = d["main"]["http200"] == 1000 and d["reconcile"]["dbRows"] == 1000
print("冒烟", "通过" if ok else "没通过", d["main"]["byStatus"], "库里", d["reconcile"]["dbRows"], "行", file=sys.stderr)
sys.exit(0 if ok else 1)
EOF

"$BENCH_DIR/load.sh" "$tag-warmup" 200 20000
for c in $levels; do
  "$BENCH_DIR/load.sh" "$tag-c$c" "$c" 100000
done
