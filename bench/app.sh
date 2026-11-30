#!/usr/bin/env bash
# 起停压测用的应用（宿主机上的 JVM，profile dev,bench）。
#   bench/app.sh start BROKER_CONFIRM|REDIS_STREAM|SYNC_DB [压测用户数，默认 100000]
#   bench/app.sh stop
# 启动后等压测初始化写完 token 文件才返回。登记与抽签压测统一使用 2 GB 堆、4 个可见 CPU。
# 启动前拿 compose 锁，锁的持有进程记成后台的 JVM：应用一直开着，锁就一直在；stop 时放锁，JVM 自己退出了锁也算残留，
# 下一个拿锁的会清掉。上层脚本（drill.sh、run-load-suite.sh）已经拿着锁时不再拿。
# 实名 HMAC 密钥没设时用 .env.example 里的演示值（dev profile 里没有写死的默认值）。
source "$(dirname "$0")/lib.sh"

PID_FILE="$OUT_DIR/app.pid"

stop_app() {
  if [[ -f "$PID_FILE" ]]; then
    local pid
    pid="$(cat "$PID_FILE")"
    if kill -0 "$pid" 2>/dev/null; then
      if [[ "$(ps -p "$pid" -o args=)" != *"-jar $JAR --spring.profiles.active=dev,bench "* ]]; then
        log "pid 文件已过期，保留其他进程"; rm -f "$PID_FILE"; return
      fi
      log "停应用 pid=$pid"
      kill "$pid"
      for _ in $(seq 1 60); do kill -0 "$pid" 2>/dev/null || break; sleep 0.5; done
      kill -9 "$pid" 2>/dev/null || true
    fi
    rm -f "$PID_FILE"
    # 锁是 start 时记在这个 JVM 名下的才放（上层脚本拿的锁不动）
    if _lock_remove_if_pid "$pid"; then
      log "放开 compose 锁"
    fi
  fi
}

case "${1:-}" in
  start)
    mode="${2:?要指定 BROKER_CONFIRM、REDIS_STREAM 或 SYNC_DB}"
    users="${3:-100000}"
    stop_app
    compose_lock_acquire "bench/app.sh start $mode $users"
    [[ -f "$JAR" ]] || make -C "$REPO_DIR" --no-print-directory package
    if [[ -z "${FAIRDROP_REAL_NAME_PEPPER:-}" ]]; then
      FAIRDROP_REAL_NAME_PEPPER="$(sed -n 's/^FAIRDROP_REAL_NAME_PEPPER=//p' "$REPO_DIR/.env.example")"
      export FAIRDROP_REAL_NAME_PEPPER
    fi
    rm -f "$OUT_DIR/tokens.csv" "$OUT_DIR/admin.token"
    log_file="$OUT_DIR/app-$mode-$(date +%H%M%S).log"
    log "启动应用：模式 ${mode}，准备 $users 个压测用户，日志 $log_file"
    # 不能写成 cd && java &：那样 $! 是子 shell 的 pid，不是 java 的
    cd "$REPO_DIR"
    printf 'registration JVM: %s\n' "${BENCH_JVM_ARGS[*]}" >"$log_file"
    nohup env -u DEEPSEEK_API_KEY java "${BENCH_JVM_ARGS[@]}" -jar "$JAR" \
        --spring.profiles.active=dev,bench \
        --fairdrop.draw.scheduled=false \
        --fairdrop.registration.ack-mode="$mode" \
        --fairdrop.cache.enabled=false \
        --fairdrop.ratelimit.registration-enabled=false \
        --fairdrop.bench.seed-users="$users" \
        >>"$log_file" 2>&1 &
    echo $! >"$PID_FILE"
    # 自己拿的锁改记在 JVM 名下：这个脚本马上就返回了
    if [[ -n "$COMPOSE_LOCK_MINE" ]]; then _lock_set_owner "$(cat "$PID_FILE")"; fi
    for _ in $(seq 1 240); do
      if [[ -f "$OUT_DIR/tokens.csv" && -f "$OUT_DIR/admin.token" ]]; then
        log "应用就绪，pid=$(cat "$PID_FILE")：$(grep -m1 '压测初始化完成' "$log_file" | sed 's/.*压测初始化完成/压测初始化完成/')"
        echo "$log_file" >"$OUT_DIR/app.log.path"
        exit 0
      fi
      if ! kill -0 "$(cat "$PID_FILE")" 2>/dev/null; then
        log "应用退出了，看日志 $log_file"; tail -40 "$log_file" >&2; stop_app; exit 1
      fi
      sleep 0.5
    done
    log "等了 120 秒还没准备好，看日志 $log_file"; stop_app; exit 1
    ;;
  stop)
    stop_app
    ;;
  *)
    echo "用法：$0 start BROKER_CONFIRM|REDIS_STREAM|SYNC_DB [用户数] | stop" >&2; exit 2
    ;;
esac
