#!/usr/bin/env bash
# 切主演练之前的一个小实验：Toxiproxy 的延迟毒性里压着的复制数据，主节点死了之后还会不会送到从节点？
#   A. 加 3000ms 复制延迟，往主节点写一个标记，立刻 docker kill 主节点，等 6 秒看从节点上有没有；
#   B. 同样加延迟、写标记，立刻禁用 redis-replication 代理（主节点不动），等 6 秒看从节点上有没有。
# 结果决定演练怎么切：如果 A 会送到，说明光 kill 主节点并不会丢掉延迟窗口里的写入，要在 kill 的同时断开复制链路。
#   bench/leak-check.sh   结果写到 bench/results/leak-check/result.txt
source "$(dirname "$0")/lib.sh"
compose_lock_hold "bench/leak-check.sh"

dir="$RESULTS_DIR/leak-check"
mkdir -p "$dir"
result="$dir/result.txt"
: >"$result"
say() { echo "$*" | tee -a "$result" >&2; }

"$BENCH_DIR/restore-redis.sh"
toxi_reset

latency=3000
add_latency() {
  curl -sf -X POST "$TOXI/proxies/redis-replication/toxics" -H 'Content-Type: application/json' \
    -d "{\"name\":\"repl_latency\",\"type\":\"latency\",\"stream\":\"downstream\",\"attributes\":{\"latency\":$latency}}" >/dev/null
}

say "测试时间：$(date '+%F %T')，复制延迟 ${latency}ms（Toxiproxy latency 毒性，redis-replication 下行）"

# ---------- A：只 kill 主节点
add_latency
marker="leak-a-$(date +%s)"
t0=$(python3 -c 'import time;print(int(time.time()*1000))')
redis_master SET bench:leak "$marker" >/dev/null
docker kill "$MASTER" >/dev/null
t1=$(python3 -c 'import time;print(int(time.time()*1000))')
sleep 6
got="$(redis_replica GET bench:leak)"
say "A. 写标记后 $((t1 - t0))ms 内 kill 主节点，6 秒后从节点上 bench:leak = '${got}'，$([[ "$got" == "$marker" ]] && echo '送到了（延迟毒性里的数据在主节点死后照样送达）' || echo '没送到')"
"$BENCH_DIR/restore-redis.sh"
toxi_reset

# ---------- B：只断开复制链路
add_latency
marker="leak-b-$(date +%s)"
t0=$(python3 -c 'import time;print(int(time.time()*1000))')
redis_master SET bench:leak "$marker" >/dev/null
curl -sf -X POST "$TOXI/proxies/redis-replication" -H 'Content-Type: application/json' -d '{"enabled":false}' >/dev/null
t1=$(python3 -c 'import time;print(int(time.time()*1000))')
sleep 6
got="$(redis_replica GET bench:leak)"
say "B. 写标记后 $((t1 - t0))ms 内禁用 redis-replication，6 秒后从节点上 bench:leak = '${got}'，$([[ "$got" == "$marker" ]] && echo '送到了' || echo '没送到（禁用代理会丢掉延迟毒性里的数据）')"
toxi_reset
"$BENCH_DIR/restore-redis.sh"
redis_master DEL bench:leak >/dev/null
