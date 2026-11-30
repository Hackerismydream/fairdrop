#!/usr/bin/env bash
# 在已经包含 payment-web 路由的前端上走真实模拟付款；使用独立的端口、账号文件和 JVM。
source "$(dirname "$0")/lib.sh"
compose_lock_hold "fcfs browser smoke"
unset DEEPSEEK_API_KEY
umask 077
work=$(mktemp -d)
receipt="$BENCH_DIR/results/local-fcfs-web-$(date +%Y%m%d-%H%M%S)-$$/fcfs-web/run-1"
mkdir -p "$receipt"
export FAIRDROP_FCFS_BROWSER_RECEIPT="$receipt"
export FAIRDROP_FCFS_REVISION="$(git -C "$REPO_DIR" rev-parse HEAD)"
log "购付走查原件：$receipt"
app= vite=
cleanup() {
  for pid in "$vite" "$app"; do
    if [[ -n "$pid" ]]; then kill "$pid" 2>/dev/null || true; wait "$pid" 2>/dev/null || true; fi
  done
  rm -rf "$work"
  compose_lock_release
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
cd "$REPO_DIR"
web="${FCFS_WEB_DIR:-$REPO_DIR/web}"
if [[ -z "${FCFS_PAYMENT_WEB_SHA:-}" ]]; then
  FCFS_PAYMENT_WEB_SHA="$(git -C "$web" rev-parse HEAD 2>/dev/null || true)"
fi
export FCFS_PAYMENT_WEB_SHA
[[ -f "$web/src/payment/interfaces/OrderPages.tsx" ]] || { log "走查需要 payment-web 的 /orders/:orderNo 详情及模拟收银台"; exit 1; }
db/migrate.sh fairdrop_bench
export FAIRDROP_REAL_NAME_PEPPER="$(sed -n 's/^FAIRDROP_REAL_NAME_PEPPER=//p' .env.example)"
export FAIRDROP_API=http://127.0.0.1:18224 FAIRDROP_WEB=http://127.0.0.1:15224 FAIRDROP_FCFS_ACCOUNTS="$work"
java -jar "$JAR" --spring.profiles.active=dev,bench --server.address=127.0.0.1 --server.port=18224 \
  --fairdrop.ai.deepseek.base-url=http://127.0.0.1:9 --fairdrop.registration.ack-mode=SYNC_DB \
  --fairdrop.fcfs.listener.enabled=false --fairdrop.bench.fcfs-web-gate=true \
  --fairdrop.bench.seed-users=3 --fairdrop.bench.token-file="$work/users.csv" --fairdrop.bench.admin-token-file="$work/admin.token" >"$receipt/app.log" 2>&1 &
app=$!
cd "$web"
node node_modules/vite/bin/vite.js --host 127.0.0.1 --port 15224 --strictPort >"$work/vite.log" 2>&1 &
vite=$!
for _ in $(seq 1 180); do
  kill -0 "$app" && kill -0 "$vite" || { log "走查应用退出"; exit 1; }
  [[ -s "$work/admin.token" ]] && curl -fsS "$FAIRDROP_WEB" >/dev/null && break
  sleep 1
done
npm run e2e -- e2e/fcfs.spec.ts --output="$work/playwright" | tee "$receipt/playwright.log"
