# bench/ 下各脚本共用的变量和函数。被 source，不单独执行。
# 只给压测和切主演练用：会建删 fairdrop_bench 库、清 Redis db 2、改 Toxiproxy、kill Redis 主节点。

set -euo pipefail

BENCH_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_DIR="$(cd "$BENCH_DIR/.." && pwd)"
OUT_DIR="$BENCH_DIR/out"          # token、应用日志等，不进 git
RESULTS_DIR="$BENCH_DIR/results"  # 每次压测的结果
JAR="$REPO_DIR/target/fairdrop-0.1.0-SNAPSHOT.jar"
BENCH_JVM_ARGS=(-Xms2g -Xmx2g -XX:ActiveProcessorCount=4)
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

# 挂断后终端写入可能返回 EIO，退出清理仍需继续。
log() { echo "[$(date +%H:%M:%S)] $*" >&2 || true; }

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
# macOS 没有 flock。锁是一个目录，里面记下持有进程（owner：pid 和它的启动时刻 ps -o lstart，防 pid 被复用）、
# pid、命令和拿锁时间。拿锁时先在旁边建一个只有自己知道名字的临时目录、写好这几样，再用 rename(2) 把它改名成锁目录：
# 锁目录已经在（里面有文件）时改名失败，同一时刻只有一个进程能改名成功，锁也就不会有「建出来了、还没写持有进程」的时候。
# mv 命令遇到已经存在的目录会把源目录挪进去，不会失败，所以改名用 perl 的 rename（直接调 rename(2)）。
# 拿不到每 FAIRDROP_LOCK_INTERVAL 秒（默认 10）再试，最多等 FAIRDROP_LOCK_TIMEOUT 秒（默认 1800）。
# 持有进程已经不在了，就当残留清掉。
# 拿到锁的进程导出 FAIRDROP_COMPOSE_LOCK_HELD，它的子进程（drill.sh 调 app.sh、lock-shell 里跑 make test）不再重复拿。
COMPOSE_LOCK="${FAIRDROP_COMPOSE_LOCK:-$HOME/.cache/fairdrop-compose.lock}"
LOCK_INTERVAL="${FAIRDROP_LOCK_INTERVAL:-10}"
LOCK_TIMEOUT="${FAIRDROP_LOCK_TIMEOUT:-1800}"
COMPOSE_LOCK_MINE=""

_lock_started() { ps -o lstart= -p "$1" 2>/dev/null | sed 's/^ *//;s/ *$//'; }
_lock_age() {
  local m
  m="$(stat -f %m "$1" 2>/dev/null || stat -c %Y "$1" 2>/dev/null || date +%s)"
  echo $(( $(date +%s) - m ))
}
# rename(2)：目标是非空目录时失败（目标不存在或是空目录时成功）
_lock_rename() { perl -e 'rename($ARGV[0], $ARGV[1]) or exit 1' "$1" "$2" 2>/dev/null; }
# 把锁目录 $1 改名挪开再删，别的进程不会看到删了一半的锁
_lock_remove() {
  local gone="$COMPOSE_LOCK.gone.$$.$RANDOM"
  if _lock_rename "$1" "$gone"; then rm -rf "$gone"; fi
}

# 锁目录 $1 记的持有进程，一行「pid<TAB>启动时刻」；没有就是空的。
# 没有 owner 文件、只有 pid 和 started 的是旧版脚本建的锁，照旧读
_lock_owner_of() {
  local line pid
  line="$(cat "$1/owner" 2>/dev/null || true)"
  if [[ -z "$line" ]]; then
    pid="$(cat "$1/pid" 2>/dev/null || true)"
    [[ -z "$pid" ]] || line="$pid"$'\t'"$(cat "$1/started" 2>/dev/null || true)"
  fi
  printf '%s' "$line"
}

# 「pid<TAB>启动时刻」这个进程还在不在。0 在，1 不在，2 没有持有进程（目录不是本脚本建的，或者旧版脚本写之前进程就没了）
_lock_line_alive() {
  local pid="${1%%$'\t'*}" recorded="${1#*$'\t'}" started
  [[ -n "$1" && -n "$pid" ]] || return 2
  started="$(_lock_started "$pid")"
  [[ -n "$started" ]] || return 1
  [[ -z "$recorded" || "$recorded" == "$started" ]]
}

_lock_owner_alive() { _lock_line_alive "$(_lock_owner_of "$1")"; }

compose_lock_describe() {
  printf 'pid %s，%s 开始，命令：%s' "$(cat "$COMPOSE_LOCK/pid" 2>/dev/null || echo '?')" \
    "$(cat "$COMPOSE_LOCK/since" 2>/dev/null || echo '?')" "$(cat "$COMPOSE_LOCK/command" 2>/dev/null || echo '?')"
}

# 清残留锁、按 pid 放锁，都先拿这把「清理锁」（mkdir 一个目录，只持有几十毫秒）。
# 锁目录只有两种删法：持有进程自己放锁，或者等待者把残留的清掉。清理排成一个一个来以后，判成残留到删掉之间，
# 锁目录不会被别人换掉：持有进程已经死了，不会再放锁；别的等待者要删得先拿清理锁。
# 否则两个等待者同时判成残留时，慢的那个删掉的可能是快的那个清完以后刚拿到的新锁。
# 清理锁的持有进程被 kill 了，目录留下来：30 秒以上的当残留挪走
COMPOSE_LOCK_CLEARING="$COMPOSE_LOCK.clearing"

_lock_clearing_enter() {
  if mkdir "$COMPOSE_LOCK_CLEARING" 2>/dev/null; then return 0; fi
  if (( $(_lock_age "$COMPOSE_LOCK_CLEARING") >= 30 )); then _lock_remove "$COMPOSE_LOCK_CLEARING"; fi
  return 1
}
_lock_clearing_leave() { rmdir "$COMPOSE_LOCK_CLEARING" 2>/dev/null || true; }

# 持有进程不在了就清掉锁目录，返回 0（调用方马上重试）；锁还有效，或者别人正在清，返回 1。
_lock_clear_stale() {
  local state=0 owner pid rc=1
  [[ -d "$COMPOSE_LOCK" ]] || return 0
  # 先不拿清理锁看一眼：锁有效是最常见的情况
  _lock_owner_alive "$COMPOSE_LOCK" && return 1
  _lock_clearing_enter || return 1
  # 拿到清理锁以后重新判一遍，只按这一次的结果删
  if [[ ! -d "$COMPOSE_LOCK" ]]; then
    rc=0
  else
    owner="$(_lock_owner_of "$COMPOSE_LOCK")"
    _lock_line_alive "$owner" || state=$?
    # state 2：目录里没有持有进程（不是本脚本建的，或者旧版脚本建完还没写）。60 秒内改过的先不动
    if (( state == 1 )) || { (( state == 2 )) && (( $(_lock_age "$COMPOSE_LOCK") >= 60 )); }; then
      pid="${owner%%$'\t'*}"
      log "清掉残留的 compose 锁（持有进程 ${pid:-?} 已经不在）"
      _lock_remove "$COMPOSE_LOCK"
      rc=0
    fi
  fi
  _lock_clearing_leave
  return "$rc"
}

# 锁记的 pid 是 $1 才删锁（bench/app.sh stop 用：那时 JVM 已经停了，锁看上去是残留，可能正被等待者清掉、换成新锁）。
# 拿清理锁做，最多等 10 秒；拿不到也照样按 pid 判了删
_lock_remove_if_pid() {
  local tries=0 got=0 rc=1
  while (( tries < 50 )); do
    if _lock_clearing_enter; then got=1; break; fi
    sleep 0.2
    tries=$(( tries + 1 ))
  done
  if [[ "$(cat "$COMPOSE_LOCK/pid" 2>/dev/null || true)" == "$1" ]]; then
    _lock_remove "$COMPOSE_LOCK"
    rc=0
  fi
  if (( got )); then _lock_clearing_leave; fi
  return "$rc"
}

# compose_lock_acquire [描述]：拿锁，持有进程记成当前 shell（$$）。上层已经拿着锁时直接返回
compose_lock_acquire() {
  local what="${1:-$0 $*}" waited=0 claim
  if [[ "${FAIRDROP_COMPOSE_LOCK_HELD:-}" == "$COMPOSE_LOCK" && -d "$COMPOSE_LOCK" ]]; then
    return 0
  fi
  mkdir -p "$(dirname "$COMPOSE_LOCK")"
  # 等锁时被 Ctrl-C 的进程会留下自己的临时目录，顺手清掉 pid 已经不在的
  for claim in "$COMPOSE_LOCK".new.*; do
    [[ -d "$claim" ]] && ! kill -0 "${claim##*.}" 2>/dev/null && rm -rf "$claim"
  done
  claim="$COMPOSE_LOCK.new.$$"
  rm -rf "$claim"
  mkdir "$claim"
  _lock_write_owner "$claim" "$$"
  echo "$what" >"$claim/command"
  until date '+%F %T' >"$claim/since" && _lock_rename "$claim" "$COMPOSE_LOCK"; do
    if _lock_clear_stale; then continue; fi
    if (( waited >= LOCK_TIMEOUT )); then
      rm -rf "$claim"
      log "等了 ${waited} 秒还没拿到 compose 锁（$(compose_lock_describe)），放弃"
      return 1
    fi
    log "compose 锁被占着（$(compose_lock_describe)），${LOCK_INTERVAL} 秒后再试，已等 ${waited} 秒"
    sleep "$LOCK_INTERVAL"
    waited=$(( waited + LOCK_INTERVAL ))
  done
  COMPOSE_LOCK_MINE=1
  export FAIRDROP_COMPOSE_LOCK_HELD="$COMPOSE_LOCK"
  log "拿到 compose 锁：$what"
}

# 在锁目录 $1 里把持有进程记成 $2。owner 先写临时文件再改名换上：读的人只会看到旧的一行或新的一行
_lock_write_owner() {
  printf '%s\t%s\n' "$2" "$(_lock_started "$2")" >"$1/owner.$$"
  mv -f "$1/owner.$$" "$1/owner"
  echo "$2" >"$1/pid"
}

# 把持有进程改成 $1（bench/app.sh 用：脚本返回了，锁跟着后台的 JVM 走）
_lock_set_owner() { _lock_write_owner "$COMPOSE_LOCK" "$1"; }

# 只放自己拿的锁（上层拿的、别人拿的都不动）
compose_lock_release() {
  [[ -n "$COMPOSE_LOCK_MINE" ]] || return 0
  if [[ "$(cat "$COMPOSE_LOCK/pid" 2>/dev/null || true)" == "$$" ]]; then
    _lock_remove "$COMPOSE_LOCK"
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

# 调用者只在读到显式 --smoke 时移除该参数，再将它传给各个探针。
smoke_args=()
bench_smoke_option() {
  [[ "$1" == --smoke ]] || return 1
  [[ "${BENCH_WINDOW:-}" == local-?* ]] || { log "--smoke 需要 local- 窗口"; exit 2; }
  smoke_args=(--smoke)
}

# 每个窗口、块和名字都只能占一层目录，清理残留时也遵守这个边界。
bench_name() {
  [[ "$1" =~ ^[a-zA-Z0-9][a-zA-Z0-9._-]*$ && "$1" != *.partial ]] || {
    log "无效的结果名：$1"; return 1;
  }
}

bench_path() {
  bench_name "$1" && bench_name "$2" || return 1
  if [[ -n "${BENCH_WINDOW:-}" ]]; then
    bench_name "$BENCH_WINDOW" || return 1
    echo "$RESULTS_DIR/$BENCH_WINDOW/$1/$2"
  else
    echo "$RESULTS_DIR/$2"
  fi
}

bench_stats() {
  local ids
  ids="$(docker ps -q --filter label=com.docker.compose.project=fairdrop)"
  [[ -n "$ids" ]] || { log "fairdrop 容器没有运行"; return 1; }
  docker stats --no-stream --format '{{.Name}},{{.CPUPerc}},{{.MemUsage}}' $ids
}

bench_snapshot() {
  uptime
  top -l 1 -n 0
  ps -Aco pcpu=,comm= | sort -rn | sed -n '1,10p'
  bench_stats
}

bench_require_unlimited_mysql() {
  local quota="$1"
  if [[ ! "$quota" =~ ^max[[:space:]][0-9]+$ ]]; then
    log "MySQL 已有限核 ${quota}，恢复预期配额后再测"
    return 1
  fi
}

bench_archive_partial() {
  local archive="$(dirname "$result")/$1" attempt
  mkdir -p "$archive"
  attempt="$(mktemp -d "$archive/$(date +%s).XXXXXX")"
  mv "$dir" "$attempt/${result##*/}"
}

bench_begin() {
  bench_block="$1"
  result="$(bench_path "$1" "$2")"
  shift 2
  dir="$result.partial"
  bench_skipped=0
  if [[ -f "$result/DONE" ]]; then bench_skipped=1; log "已完成 $result"; return; fi
  [[ ! -e "$result" ]] || { log "保留已有结果 ${result}，请换名字"; return 1; }
  if [[ -e "$dir" ]]; then
    bench_archive_partial .failed
  fi
  mkdir -p "$dir"
  mysql_cpu_before="$(docker exec "$MYSQL" cat /sys/fs/cgroup/cpu.max)"
  echo "mysql cpu.max before=$mysql_cpu_before" >"$dir/build.txt"
  bench_require_unlimited_mysql "$mysql_cpu_before" || return 1
  bench_started="$(date +%s)"
  bench_probe_flags=("$@")
  export BENCH_ROOT_PID="${BENCH_ROOT_PID:-$$}"
  if [[ -n "${BENCH_HOST_BEFORE:-}" ]]; then
    cp "$BENCH_HOST_BEFORE" "$dir/host-before.txt"
  else
    local rc=0
    "$BENCH_DIR/hostcheck.sh" --sample "$@" >"$dir/host-before.txt" || rc=$?
    [[ "$rc" == 0 || "$rc" == 2 ]] || return "$rc"
  fi
  bench_snapshot >>"$dir/host-before.txt"
  "$BENCH_DIR/hostcheck.sh" --env "$@" >"$dir/env.txt"
  {
    echo "commit $(git -C "$REPO_DIR" rev-parse HEAD)"
    echo "src 未提交的改动：$(git -C "$REPO_DIR" status --porcelain -- src | wc -l | tr -d ' ') 个文件"
    shasum -a 256 "$JAR" | awk '{print "jar " $1}'
    java -version 2>&1
  } >>"$dir/build.txt"
  "$BENCH_DIR/hostcheck.sh" --monitor >"$dir/host-cpu.csv" &
  bench_cpu_pid=$!
}

bench_stop_monitor() {
  if [[ -n "${bench_cpu_pid:-}" ]]; then
    kill "$bench_cpu_pid" 2>/dev/null || true
    wait "$bench_cpu_pid" 2>/dev/null || true
    bench_cpu_pid=""
  fi
}

bench_end() {
  bench_stop_monitor
  bench_snapshot >>"$dir/host-after.txt"
  local rc=0
  "$BENCH_DIR/hostcheck.sh" --clock ${bench_probe_flags[@]+"${bench_probe_flags[@]}"} >>"$dir/host-after.txt" || rc=$?
  [[ "$rc" == 0 || "$rc" == 3 ]] || return "$rc"
  local ended
  ended="$(date +%s)"
  python3 -I - "$dir" "$bench_started" "$ended" "$bench_block" <<'PY'
import csv, json, pathlib, sys
d = pathlib.Path(sys.argv[1])
start, end = map(int, sys.argv[2:4])
with (d / "host-cpu.csv").open() as f:
    cpu = [float(r["otherCpuPercent"]) for r in csv.DictReader(f)]
if not cpu:
    sys.exit("缺少运行中 CPU 样本")
(d / "DONE").write_text(json.dumps(dict(block=sys.argv[4], start=start, end=end, seconds=end-start,
                                        otherCpuMean=sum(cpu)/len(cpu),
                                        clockExceeded=any("时钟超限，不作数" in (d / f).read_text()
                                                          for f in ["host-before.txt", "env.txt", "host-after.txt"]))) + "\n")
PY
  if (( rc == 3 )); then
    bench_archive_partial .rejected
    return 3
  fi
  # DONE 随目录一起发布。即使进程恰好在 rename 前退出，也只有 .partial 可见。
  mv "$dir" "$result"
}

# 每次新 JVM 都实际预热。只把摘要放进本次结果，原始预热文件在 out 下复用。
bench_warmup() {
  local work="$OUT_DIR/warmup-current"
  rm -rf "$work"
  BENCH_LOAD_DIR="$work" "$BENCH_DIR/load.sh" "$1-warmup" 200 "$2"
  cp "$work/summary.json" "$dir/warmup.json"
}
