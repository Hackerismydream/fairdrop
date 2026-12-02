#!/usr/bin/env bash
# 用两份可执行 jar 跑相同工作负载。第一个须由变更前的主线构建。
set -eu
cd "$(dirname "$0")/../.."
: "${BASELINE_JAR:?set BASELINE_JAR to a locally built original jar}"
export BASELINE_JAR
exec bench/with-compose-lock.sh python3 bench/cache/smoke.py "$@"
