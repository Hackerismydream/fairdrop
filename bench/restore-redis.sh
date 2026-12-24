#!/usr/bin/env bash
# 切主演练之后把 Redis 拓扑恢复原状：旧主重新起来（读自己的 AOF），Toxiproxy 重建（重新读配置文件，
# 所有代理指回 redis-master、毒性清空），从节点重建并重新从主节点全量同步。最后确认从节点在复制。
#   bench/restore-redis.sh
# compose 在正在跑的容器起的那个目录里执行（见 lib.sh 的 compose_dir），从 git worktree 里调也不会换掉挂载路径。
source "$(dirname "$0")/lib.sh"
compose_lock_hold "bench/restore-redis.sh"

log "恢复 Redis 主从和 Toxiproxy"
compose up -d --wait redis-master >/dev/null 2>&1
compose up -d --wait --force-recreate toxiproxy redis-replica >/dev/null 2>&1
for _ in $(seq 1 60); do
  if assert_replica_linked 2>/dev/null; then
    log "从节点已经在复制：$(docker exec "$REPLICA" redis-cli INFO replication | tr -d '\r' | grep -E '^(role|master_host|master_link_status):' | tr '\n' ' ')"
    exit 0
  fi
  sleep 1
done
assert_replica_linked
