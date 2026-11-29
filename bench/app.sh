#!/usr/bin/env bash
# 起停压测用的应用（宿主机上的 JVM，profile dev,bench）。
#   bench/app.sh start BROKER_CONFIRM|REDIS_STREAM|SYNC_DB [压测用户数，默认 100000]
#   bench/app.sh stop
# 启动后等压测初始化写完 token 文件才返回。JVM 参数和应用配置都用默认值，只固定了堆大小。
source "$(dirname "$0")/lib.sh"

PID_FILE="$OUT_DIR/app.pid"

stop_app() {
  if [[ -f "$PID_FILE" ]]; then
    local pid
    pid="$(cat "$PID_FILE")"
    if kill -0 "$pid" 2>/dev/null; then
      log "停应用 pid=$pid"
      kill "$pid"
      for _ in $(seq 1 60); do kill -0 "$pid" 2>/dev/null || break; sleep 0.5; done
      kill -9 "$pid" 2>/dev/null || true
    fi
    rm -f "$PID_FILE"
  fi
}

case "${1:-}" in
  start)
    mode="${2:?要指定 BROKER_CONFIRM、REDIS_STREAM 或 SYNC_DB}"
    users="${3:-100000}"
    stop_app
    [[ -f "$JAR" ]] || (cd "$REPO_DIR" && mvn -q -DskipTests package)
    rm -f "$OUT_DIR/tokens.csv" "$OUT_DIR/admin.token"
    log_file="$OUT_DIR/app-$mode-$(date +%H%M%S).log"
    log "启动应用：模式 ${mode}，准备 $users 个压测用户，日志 $log_file"
    # 不能写成 cd && java &：那样 $! 是子 shell 的 pid，不是 java 的
    cd "$REPO_DIR"
    nohup java -Xms2g -Xmx2g -jar "$JAR" \
        --spring.profiles.active=dev,bench \
        --fairdrop.registration.ack-mode="$mode" \
        --fairdrop.bench.seed-users="$users" \
        >"$log_file" 2>&1 &
    echo $! >"$PID_FILE"
    for _ in $(seq 1 240); do
      if [[ -f "$OUT_DIR/tokens.csv" && -f "$OUT_DIR/admin.token" ]]; then
        log "应用就绪，pid=$(cat "$PID_FILE")：$(grep -m1 '压测初始化完成' "$log_file" | sed 's/.*压测初始化完成/压测初始化完成/')"
        echo "$log_file" >"$OUT_DIR/app.log.path"
        exit 0
      fi
      if ! kill -0 "$(cat "$PID_FILE")" 2>/dev/null; then
        log "应用退出了，看日志 $log_file"; tail -40 "$log_file" >&2; exit 1
      fi
      sleep 0.5
    done
    log "等了 120 秒还没准备好，看日志 $log_file"; exit 1
    ;;
  stop)
    stop_app
    ;;
  *)
    echo "用法：$0 start BROKER_CONFIRM|REDIS_STREAM|SYNC_DB [用户数] | stop" >&2; exit 2
    ;;
esac
