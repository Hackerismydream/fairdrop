#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
test_db="fd_cs_contract_$$"
mysql_id="$(scripts/test-instance.py --cs-contract "$test_db")"
db_sql() { docker exec -i "$mysql_id" sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot --default-character-set=utf8mb4 "$@"' sh "$@"; }
db_sql -e "CREATE DATABASE $test_db; GRANT ALL ON $test_db.* TO 'fairdrop'@'%'"
trap 'db_sql -e "DROP DATABASE $test_db"' EXIT
db_sql "$test_db" < db/migrations/0009-ai-cs.sql
export FAIRDROP_CS_DB_NAME="$test_db" FAIRDROP_CS_DB_HOST=127.0.0.1 FAIRDROP_CS_DB_PORT="$FAIRDROP_TEST_MYSQL_PORT" FAIRDROP_CS_DB_USER=fairdrop
export FAIRDROP_CS_DB_PASSWORD="$(docker exec "$mysql_id" printenv MYSQL_PASSWORD)"
export FAIRDROP_CS_LEASE_MS=10000 FAIRDROP_CS_LEASE_WAIT_MS=12000 FAIRDROP_CS_PROCESS_ID=contract
cd cs-agent
npm run build
status=0
node --test test/*.test.mjs || status=1
node_modules/.bin/vitest run test/backend.spec.ts || status=1
exit "$status"
