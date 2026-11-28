# bench/ 下各脚本共用的变量和函数。被 source，不单独执行。
# 只给压测和切主演练用：会建删 fairdrop_bench 库、清 Redis db 2、改 Toxiproxy、kill Redis 主节点。

set -euo pipefail

BENCH_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_DIR="$(cd "$BENCH_DIR/.." && pwd)"
OUT_DIR="$BENCH_DIR/out"          # token、应用日志等，不进 git
RESULTS_DIR="$BENCH_DIR/results"  # 每次压测的结果
JAR="$REPO_DIR/target/fairdrop-0.1.0-SNAPSHOT.jar"
REDIS_DB=2
BENCH_DB=fairdrop_bench
APP_URL=http://127.0.0.1:8080
TOXI=http://127.0.0.1:8474
RABBIT_MGMT=http://127.0.0.1:15674
MASTER=fairdrop-redis-master-1
REPLICA=fairdrop-redis-replica-1
MYSQL=fairdrop-mysql-1

# 本机只有独立的 docker-compose（没有 docker compose 插件）时用它
if docker compose version >/dev/null 2>&1; then
  COMPOSE=(docker compose)
else
  COMPOSE=(docker-compose)
fi

mkdir -p "$OUT_DIR" "$RESULTS_DIR"

log() { echo "[$(date +%H:%M:%S)] $*" >&2; }

compose() { (cd "$REPO_DIR" && "${COMPOSE[@]}" "$@"); }

redis_master() { docker exec "$MASTER" redis-cli -n "$REDIS_DB" "$@"; }
redis_replica() { docker exec "$REPLICA" redis-cli -n "$REDIS_DB" "$@"; }

mysql_root() { docker exec "$MYSQL" mysql -uroot -pfairdrop-root -N -B "$@" 2>/dev/null; }
mysql_bench() { docker exec "$MYSQL" mysql -ufairdrop -pfairdrop -N -B "$BENCH_DB" "$@" 2>/dev/null; }

loadgen() { java --source 17 -Xmx1g "$BENCH_DIR/LoadGen.java" "$@"; }

# 把 Toxiproxy 恢复成配置文件里的样子：所有代理启用、毒性去掉、upstream 回到 redis-master
toxi_reset() { curl -sf -X POST "$TOXI/reset" >/dev/null; }

# 从节点在复制、链路是通的
assert_replica_linked() {
  local info
  info="$(docker exec "$REPLICA" redis-cli INFO replication | tr -d '\r')"
  if ! grep -q '^role:slave' <<<"$info" || ! grep -q '^master_link_status:up' <<<"$info"; then
    log "从节点没在复制：$info"
    return 1
  fi
}
