#!/usr/bin/env bash
# 通过标准锁运行双实例对照，或单独检查 Redis 离线启动和恢复。
set -eu
cd "$(dirname "$0")/../.."
if [[ "${1:-}" == --cold-start ]]; then
  shift
  exec bench/with-compose-lock.sh python3 bench/cache/cold_start.py "$@"
fi
: "${BASELINE_JAR:?set BASELINE_JAR to a locally built original jar}"
export BASELINE_JAR
exec bench/with-compose-lock.sh python3 bench/cache/smoke.py "$@"
