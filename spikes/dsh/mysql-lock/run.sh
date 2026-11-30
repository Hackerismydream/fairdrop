#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
source ../../../bench/lib.sh
compose_lock_hold "dsh MySQL session ownership smoke"
binding="$(docker port fairdrop-mysql-1 3306/tcp)"
[[ "$binding" == 127.0.0.1:* ]] || { echo 'Expected the FairDrop MySQL loopback binding' >&2; exit 1; }
export SPIKE_DB_PORT="${binding##*:}"
SPIKE_DB_PASSWORD="$(docker exec fairdrop-mysql-1 printenv MYSQL_ROOT_PASSWORD)" node smoke.mjs
