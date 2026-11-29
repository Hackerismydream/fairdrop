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

# compose 命令在哪个目录执行。整台机器只有一套 compose（项目名 fairdrop、端口固定），从 git worktree 里执行的话，
# 项目名一样、挂载路径（./docker/...、./src/main/resources/db/schema.sql）却变了，compose 会把容器重建掉。
# 所以先看正在跑的容器是从哪个目录起的，用那个目录；没有在跑的，用主工作区（git common dir 所在的目录）；都不是就用本仓库
compose_dir() {
  local d c
  d="$(docker inspect -f '{{index .Config.Labels "com.docker.compose.project.working_dir"}}' "$MYSQL" 2>/dev/null || true)"
  if [[ -n "$d" && -f "$d/docker-compose.yml" ]]; then echo "$d"; return; fi
  c="$(git -C "$REPO_DIR" rev-parse --path-format=absolute --git-common-dir 2>/dev/null || true)"
  if [[ "${c##*/}" == ".git" && -f "$(dirname "$c")/docker-compose.yml" ]]; then dirname "$c"; return; fi
  echo "$REPO_DIR"
}

compose() { (cd "$(compose_dir)" && "${COMPOSE[@]}" "$@"); }

# ---------- compose 锁 ----------
# 跑测试、起应用、跑压测、重启 Redis、切主、kill 应用之前先拿这把锁，免得两边同时改同一套中间件。
# macOS 没有 flock：用 mkdir 建目录（原子操作，同一时刻只有一个进程能建成）当锁，目录里记下持有进程的 pid、
# 它的启动时刻（ps -o lstart，防 pid 被复用）、命令和拿锁时间。拿不到每 FAIRDROP_LOCK_INTERVAL 秒（默认 10）再试，
# 最多等 FAIRDROP_LOCK_TIMEOUT 秒（默认 1800）。持有进程已经不在了，就当残留清掉。
# 拿到锁的进程导出 FAIRDROP_COMPOSE_LOCK_HELD，它的子进程（drill.sh 调 app.sh、lock-shell 里跑 make test）不再重复拿。
COMPOSE_LOCK="${FAIRDROP_COMPOSE_LOCK:-$HOME/.cache/fairdrop-compose.lock}"
LOCK_INTERVAL="${FAIRDROP_LOCK_INTERVAL:-10}"
LOCK_TIMEOUT="${FAIRDROP_LOCK_TIMEOUT:-1800}"
COMPOSE_LOCK_MINE=""

_lock_started() { ps -o lstart= -p "$1" 2>/dev/null | sed 's/^ *//;s/ *$//'; }

# 锁目录 $1 的持有进程还在不在。0 在，1 不在，2 目录里还没有 pid（刚建出来，或者写 pid 之前进程就没了）
_lock_owner_alive() {
  local pid started
  pid="$(cat "$1/pid" 2>/dev/null || true)"
  [[ -n "$pid" ]] || return 2
  started="$(_lock_started "$pid")"
  [[ -n "$started" ]] || return 1
  [[ ! -f "$1/started" || "$(cat "$1/started")" == "$started" ]]
}

compose_lock_describe() {
  printf 'pid %s，%s 开始，命令：%s' "$(cat "$COMPOSE_LOCK/pid" 2>/dev/null || echo '?')" \
    "$(cat "$COMPOSE_LOCK/since" 2>/dev/null || echo '?')" "$(cat "$COMPOSE_LOCK/command" 2>/dev/null || echo '?')"
}

# 持有进程不在了就清掉锁目录，返回 0（调用方马上重试 mkdir）；锁还有效返回 1。
# 先 mv 到一个只有自己知道的名字再删：两个等待者同时判成残留时，只有一个 mv 得成，不会把对方刚建的新锁删掉
_lock_clear_stale() {
  local state=0 age grave
  [[ -d "$COMPOSE_LOCK" ]] || return 0
  _lock_owner_alive "$COMPOSE_LOCK" || state=$?
  if (( state == 0 )); then return 1; fi
  if (( state == 2 )); then
    age=$(( $(date +%s) - $(stat -f %m "$COMPOSE_LOCK" 2>/dev/null || stat -c %Y "$COMPOSE_LOCK" 2>/dev/null || date +%s) ))
    (( age >= 60 )) || return 1
  fi
  grave="$COMPOSE_LOCK.stale.$$.$RANDOM"
  mv "$COMPOSE_LOCK" "$grave" 2>/dev/null || return 0
  if _lock_owner_alive "$grave"; then
    # 判断和 mv 之间锁换了主人：挪走的是别人刚拿到的有效锁，放回去
    mv "$grave" "$COMPOSE_LOCK" 2>/dev/null || true
    return 1
  fi
  log "清掉残留的 compose 锁（持有进程 $(cat "$grave/pid" 2>/dev/null || echo '?') 已经不在）"
  rm -rf "$grave"
  return 0
}

# compose_lock_acquire [描述]：拿锁，持有进程记成当前 shell（$$）。上层已经拿着锁时直接返回
compose_lock_acquire() {
  local what="${1:-$0 $*}" waited=0
  if [[ "${FAIRDROP_COMPOSE_LOCK_HELD:-}" == "$COMPOSE_LOCK" && -d "$COMPOSE_LOCK" ]]; then
    return 0
  fi
  mkdir -p "$(dirname "$COMPOSE_LOCK")"
  until mkdir "$COMPOSE_LOCK" 2>/dev/null; do
    if _lock_clear_stale; then continue; fi
    if (( waited >= LOCK_TIMEOUT )); then
      log "等了 ${waited} 秒还没拿到 compose 锁（$(compose_lock_describe)），放弃"
      return 1
    fi
    log "compose 锁被占着（$(compose_lock_describe)），${LOCK_INTERVAL} 秒后再试，已等 ${waited} 秒"
    sleep "$LOCK_INTERVAL"
    waited=$(( waited + LOCK_INTERVAL ))
  done
  _lock_set_owner "$$"
  echo "$what" >"$COMPOSE_LOCK/command"
  date '+%F %T' >"$COMPOSE_LOCK/since"
  COMPOSE_LOCK_MINE=1
  export FAIRDROP_COMPOSE_LOCK_HELD="$COMPOSE_LOCK"
  log "拿到 compose 锁：$what"
}

# 把持有进程改成 $1（bench/app.sh 用：脚本返回了，锁跟着后台的 JVM 走）
_lock_set_owner() {
  _lock_started "$1" >"$COMPOSE_LOCK/started"
  echo "$1" >"$COMPOSE_LOCK/pid"
}

# 只放自己拿的锁（上层拿的、别人拿的都不动）
compose_lock_release() {
  [[ -n "$COMPOSE_LOCK_MINE" ]] || return 0
  if [[ "$(cat "$COMPOSE_LOCK/pid" 2>/dev/null || true)" == "$$" ]]; then
    rm -rf "$COMPOSE_LOCK"
    log "放开 compose 锁"
  fi
  COMPOSE_LOCK_MINE=""
}

# 拿锁，脚本退出时放锁。脚本自己还要设 EXIT trap 的，在自己的 trap 里调 compose_lock_release
compose_lock_hold() {
  compose_lock_acquire "$@"
  trap compose_lock_release EXIT
}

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
