#!/usr/bin/env bash
set -eu
unset DEEPSEEK_API_KEY
dir="$(cd "$(dirname "$0")" && pwd)"
export BENCH_ROOT_PID=$$
exec "$dir/with-compose-lock.sh" python3 -BI "$dir/schedule.py" matrix "$@"
