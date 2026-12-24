#!/usr/bin/env bash
# 实测：Redis 正常重启、崩溃重启、从节点 REPLICAOF NO ONE 之后，INFO 里哪些字段能把三种情况分开。
# register.lua 的「重启后才开放的发售不进核对模式」（开关 fairdrop.registration.verify.restart-exemption）靠这个结论。
#   bench/redis-identity.sh   结果写到 bench/results/redis-identity/result.txt（命令和输出原样记下）
#
# 三种情况：
#   A. docker restart 主节点（SIGTERM，正常关机，AOF 和 RDB 都会落盘）
#   B. docker kill 主节点，再 docker start（SIGKILL，崩溃；AOF 是 everysec，最后一秒的写入可能丢）
#   C. 从节点 REPLICAOF NO ONE（切主时新主的样子）
# 每种情况记两次：事件刚发生之后，以及从节点重新连上（A、B）或过了 10 秒（C）之后。脚本可能在之后任意时刻读 INFO。
# 会重启 Redis 主节点：所有开着的发售（开发库 db 0、压测 db 2）下一次登记都会进核对模式。拿着 compose 锁跑，最后恢复拓扑。
source "$(dirname "$0")/lib.sh"
compose_lock_hold "bench/redis-identity.sh"

dir="$RESULTS_DIR/redis-identity"
mkdir -p "$dir"
result="$dir/result.txt"
: >"$result"
say() { echo "$*" | tee -a "$result" >&2; }
FIELDS='^(run_id|uptime_in_seconds|role|connected_slaves|master_link_status|master_replid|master_replid2|master_repl_offset|second_repl_offset|total_net_repl_input_bytes):'

# 记一个节点的 INFO server、replication、stats 里关心的字段，命令原样写进结果
snap() {
  local container="$1" title="$2"
  say "--- $title"
  say "\$ docker exec $container redis-cli TIME"
  say "$(docker exec "$container" redis-cli TIME | tr '\n' ' ')"
  say "\$ docker exec $container redis-cli INFO server   （只列 run_id、uptime_in_seconds）"
  say "$(docker exec "$container" redis-cli INFO server | tr -d '\r' | grep -E "$FIELDS")"
  say "\$ docker exec $container redis-cli INFO replication"
  say "$(docker exec "$container" redis-cli INFO replication | tr -d '\r' | grep -E "$FIELDS")"
  say "\$ docker exec $container redis-cli INFO stats   （只列 total_net_repl_input_bytes）"
  say "$(docker exec "$container" redis-cli INFO stats | tr -d '\r' | grep -E "$FIELDS")"
}

wait_ping() {
  for _ in $(seq 1 60); do
    [[ "$(docker exec "$1" redis-cli PING 2>/dev/null)" == "PONG" ]] && return 0
    sleep 0.5
  done
  return 1
}

wait_linked() {
  for _ in $(seq 1 120); do
    assert_replica_linked 2>/dev/null && return 0
    sleep 1
  done
  assert_replica_linked
}

"$BENCH_DIR/restore-redis.sh"
toxi_reset
say "测试时间：$(date '+%F %T')，$(docker exec "$MASTER" redis-server --version)"
say "主节点参数：$(docker inspect -f '{{join .Config.Cmd " "}}' "$MASTER")"
say "appendfsync：$(docker exec "$MASTER" redis-cli CONFIG GET appendfsync | tail -1)，aof-use-rdb-preamble：$(docker exec "$MASTER" redis-cli CONFIG GET aof-use-rdb-preamble | tail -1)"
say ""
snap "$MASTER" "事件之前：主节点"
snap "$REPLICA" "事件之前：从节点"

say ""
say "=== A. 正常重启：\$ docker restart $MASTER"
docker restart "$MASTER" >/dev/null
wait_ping "$MASTER"
snap "$MASTER" "A 刚重启完：主节点"
wait_linked
snap "$MASTER" "A 从节点重新连上之后：主节点"

say ""
say "=== B. 崩溃重启：\$ docker kill $MASTER && docker start $MASTER"
docker kill "$MASTER" >/dev/null
docker start "$MASTER" >/dev/null
wait_ping "$MASTER"
snap "$MASTER" "B 刚启动完：主节点"
wait_linked
snap "$MASTER" "B 从节点重新连上之后：主节点"

say ""
say "=== C. 从节点提升：\$ docker exec $REPLICA redis-cli REPLICAOF NO ONE"
snap "$REPLICA" "C 提升之前：从节点"
docker exec "$REPLICA" redis-cli REPLICAOF NO ONE >/dev/null
snap "$REPLICA" "C 刚提升完：新主"
sleep 10
snap "$REPLICA" "C 提升 10 秒后：新主"

say ""
"$BENCH_DIR/restore-redis.sh"
say "恢复：bench/restore-redis.sh 之后从节点 $(docker exec "$REPLICA" redis-cli INFO replication | tr -d '\r' | grep -E '^(role|master_link_status):' | tr '\n' ' ')"
log "结果写到 $result"
