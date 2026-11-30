#!/usr/bin/env bash
set -eu
unset DEEPSEEK_API_KEY
dir="$(cd "$(dirname "$0")" && pwd)"
for arg in "$@"; do
  if [[ "$arg" == --dry-run ]]; then exec python3 -BI "$dir/schedule.py" matrix "$@"; fi
done
export BENCH_ROOT_PID=$$
exec "$dir/with-compose-lock.sh" python3 -BI "$dir/schedule.py" matrix "$@"
