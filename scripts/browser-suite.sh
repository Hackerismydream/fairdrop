#!/usr/bin/env bash
# Run inside a disposable VM with its own Docker daemon and clean checkout.
# CI and local reviewers use exactly this entry point; see docs/testing.md.
set -euo pipefail
cd "$(dirname "$0")/.."
root=$PWD
export TZ=Asia/Shanghai
umask 077
work=$(mktemp -d "${TMPDIR:-/tmp}/fairdrop-browser.XXXXXXXX")
export FAIRDROP_COMPOSE_LOCK="$work/compose.lock"
export FAIRDROP_PAYMENT_SCREENSHOTS="$work/screenshots" FAIRDROP_WALKTHROUGH_SCREENSHOTS="$work/screenshots"
mkdir -p "$work/screenshots" "$work/ran"
echo "Browser suite receipts: $work"
git rev-parse HEAD | tee "$work/head"

# The legacy walkthrough intentionally restarts fairdrop-redis-master-1. Its fixed
# names and ports require an exclusive guest. Refuse even stopped containers/old volumes.
containers=$(docker ps -aq)
volumes=$(docker volume ls -q)
networks=$(docker network ls --filter type=custom -q)
if [[ -n "$containers$volumes$networks" ]]; then
  echo 'Run this command inside an empty disposable VM with its own Docker daemon.' >&2
  exit 2
fi
unset COMPOSE_FILE COMPOSE_PROJECT_NAME COMPOSE_PROFILES FAIRDROP_WEB FAIRDROP_API FCFS_WEB_DIR
unset FAIRDROP_COMPOSE_LOCK_HELD FAIRDROP_BROWSER_INVENTORY DEEPSEEK_API_KEY
export FAIRDROP_E2E_VERIFY=1 FAIRDROP_E2E_SLOW_CONSUMER=1
make web-install
(cd web && npx --no-install playwright install chromium)
make package
pw() { (cd web && node_modules/.bin/playwright test "$@"); }
FAIRDROP_BROWSER_INVENTORY=1 FAIRDROP_BROWSER_RECEIPT="$work/discovered" pw --list
printf '%s\n' payment.spec.ts payment-recovery.spec.ts fcfs.spec.ts pickup.spec.ts cs-live.spec.ts > "$work/specialized"

compose=(docker compose -f "$root/docker-compose.yml" -p fairdrop)
app=
cleanup() {
  if [[ -n "$app" ]]; then kill "$app" 2>/dev/null || true; wait "$app" 2>/dev/null || true; fi
  "${compose[@]}" down --volumes
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
"${compose[@]}" up -d --wait
# fcfs-web-smoke expects the bench schema to exist before replaying migrations.
docker exec fairdrop-mysql-1 mysql -uroot -pfairdrop-root -e \
  "CREATE DATABASE fairdrop_bench CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci; GRANT ALL ON fairdrop_bench.* TO 'fairdrop'@'%';"
docker exec -i fairdrop-mysql-1 mysql --default-character-set=utf8mb4 -uroot -pfairdrop-root fairdrop_bench < src/main/resources/db/schema.sql

export FAIRDROP_REAL_NAME_PEPPER="$(sed -n 's/^FAIRDROP_REAL_NAME_PEPPER=//p' .env.example)"
FAIRDROP_DRAW_BEACON=fixed FAIRDROP_DRAW_COMMIT_LEAD=5s FAIRDROP_DRAW_FREEZE_MARGIN=2s FAIRDROP_DRAW_CANCEL_GUARD=1s \
  java -jar target/fairdrop-0.1.0-SNAPSHOT.jar --spring.profiles.active=dev --server.address=127.0.0.1 > "$work/walkthrough-app.log" 2>&1 &
app=$!
for _ in $(seq 1 180); do
  kill -0 "$app" || { tail -80 "$work/walkthrough-app.log"; exit 1; }
  if curl -fsS http://127.0.0.1:8080/actuator/health >/dev/null 2>&1; then break; fi
  sleep 1
done
curl -fsS http://127.0.0.1:8080/actuator/health >/dev/null
FAIRDROP_BROWSER_RECEIPT="$work/ran/general" pw --test-list-invert "$work/specialized"
kill "$app"; wait "$app" || true; app=
FAIRDROP_BROWSER_RECEIPT="$work/ran/payment" bench/payment-web-smoke.sh
FAIRDROP_BROWSER_RECEIPT="$work/ran/fcfs" bench/fcfs-web-smoke.sh
cleanup
trap - EXIT

FAIRDROP_BROWSER_RECEIPT="$work/ran/pickup" scripts/test-instance.py mvn ${MVN_ARGS:-} test -Dtest=PickupIntegrationTest -Dpickup.browser=true
make cs-agent
FAIRDROP_BROWSER_RECEIPT="$work/ran/cs" scripts/test-instance.py mvn ${MVN_ARGS:-} test -Dtest=CsE2eTest -Dgroups=cs-e2e -DexcludedGroups=
LC_ALL=C sort "$work/discovered" > "$work/expected"
LC_ALL=C sort "$work"/ran/* > "$work/executed"
diff -u "$work/expected" "$work/executed"
echo "All $(wc -l < "$work/expected") discovered browser cases passed."
