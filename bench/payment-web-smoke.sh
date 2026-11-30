#!/usr/bin/env bash
# 本地浏览器走查。支付定时器会扫描全库，使用本走查自己的库、Redis db 和队列。
set -euo pipefail
root=$(cd "$(dirname "$0")/.." && pwd)
source "$root/bench/lib.sh"
compose_lock_hold "bench/payment-web-smoke.sh"
cd "$root"
unset DEEPSEEK_API_KEY
umask 077
work=$(mktemp -d)
app=
vite=
preview=
cleanup() {
  if [[ -n "$preview" ]]; then kill "$preview" 2>/dev/null || true; wait "$preview" 2>/dev/null || true; fi
  if [[ -n "$vite" ]]; then kill "$vite" 2>/dev/null || true; wait "$vite" 2>/dev/null || true; fi
  if [[ -n "$app" ]]; then kill "$app" 2>/dev/null || true; wait "$app" 2>/dev/null || true; fi
  rm -rf "$work"
  compose_lock_release
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
make web-build
make package MVN_ARGS="-s $HOME/.cache/fairdrop-maven/settings.xml"
db=fairdrop_payment_web
mysql_root -e "CREATE DATABASE IF NOT EXISTS $db CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci; GRANT ALL PRIVILEGES ON $db.* TO 'fairdrop'@'%';"
# 新库由 bench 的 schema.sql 初始化；重跑已有库时先升级到当前分支的表结构。
if [[ "$(mysql_root -e "SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA='$db' AND TABLE_NAME='fd_drop'")" == 1 ]]; then
  db/migrate.sh "$db"
fi
api_port=${PAYMENT_WEB_API_PORT:-18193}
web_port=${PAYMENT_WEB_PORT:-15193}
preview_port=${PAYMENT_PREVIEW_PORT:-15194}
export FAIRDROP_REAL_NAME_PEPPER="${FAIRDROP_REAL_NAME_PEPPER:-$(sed -n 's/^FAIRDROP_REAL_NAME_PEPPER=//p' .env.example)}"
java -jar target/fairdrop-0.1.0-SNAPSHOT.jar --spring.profiles.active=dev,bench \
  --spring.datasource.url="jdbc:mysql://127.0.0.1:13306/$db?characterEncoding=UTF-8" --spring.data.redis.database=13 \
  --fairdrop.payment.rabbit.queue=fairdrop.backfill.payment-web \
  --fairdrop.registration.rabbit.exchange=fairdrop.registration.payment-web \
  --fairdrop.registration.rabbit.queue=fairdrop.registration.payment-web \
  --fairdrop.registration.rabbit.dead-letter-exchange=fairdrop.registration.payment-web.dlx \
  --fairdrop.registration.rabbit.dead-letter-queue=fairdrop.registration.payment-web.dlq \
  --server.address=127.0.0.1 --server.port="$api_port" --fairdrop.bench.seed-users=3 \
  --fairdrop.bench.token-file="$work/users.csv" --fairdrop.bench.admin-token-file="$work/admin.token" \
  --fairdrop.ai.deepseek.base-url=http://127.0.0.1:9 --fairdrop.registration.ack-mode=SYNC_DB >"$work/app.log" 2>&1 &
app=$!
export FAIRDROP_API="http://127.0.0.1:$api_port" FAIRDROP_WEB="http://127.0.0.1:$web_port" FAIRDROP_PAYMENT_E2E_ACCOUNTS="$work"
export FAIRDROP_PAYMENT_PREVIEW="http://127.0.0.1:$preview_port"
cd web
node node_modules/vite/bin/vite.js preview --port "$preview_port" --strictPort >"$work/preview.log" 2>&1 &
preview=$!
node node_modules/vite/bin/vite.js --port "$web_port" --strictPort >"$work/vite.log" 2>&1 &
vite=$!
for _ in $(seq 1 180); do
  kill -0 "$app" && kill -0 "$vite" && kill -0 "$preview" || { echo "本地后端或 Vite 未能启动，请检查端口和走查库"; exit 1; }
  [[ -s "$work/admin.token" ]] && curl -fsS "$FAIRDROP_WEB" >/dev/null && break
  sleep 1
done
[[ -s "$work/admin.token" ]] || { echo "本地 bench 账号准备超时"; exit 1; }
npm run e2e -- e2e/payment.spec.ts --output="$work/playwright"
