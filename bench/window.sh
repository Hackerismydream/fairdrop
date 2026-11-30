#!/usr/bin/env bash
set -eu
# 后续 ai 块单独在调 eval 时传入。其他子进程只看到变量是否存在。
export BENCH_AI_KEY_PRESENT="${DEEPSEEK_API_KEY:+1}"
unset DEEPSEEK_API_KEY
dir="$(cd "$(dirname "$0")" && pwd)"
for arg in "$@"; do
  if [[ "$arg" == --dry-run ]]; then exec python3 -BI "$dir/schedule.py" window "$@"; fi
done
export BENCH_ROOT_PID=$$
exec caffeinate -dimsu "$dir/with-compose-lock.sh" python3 -BI "$dir/schedule.py" window "$@"
