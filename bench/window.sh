#!/usr/bin/env bash
set +x
set +a
set -eu
# 仅调度进程从管道读凭据，其他块和主机采样命令的环境里都没有它。
unset window_model_key
window_model_key=${DEEPSEEK_API_KEY:-}
unset DEEPSEEK_API_KEY
dir="$(cd "$(dirname "$0")" && pwd)"
for arg in "$@"; do
  if [[ "$arg" == --dry-run ]]; then
    unset window_model_key BENCH_AI_KEY_PRESENT
    exec python3 -BI "$dir/schedule.py" window "$@"
  fi
done
export BENCH_AI_KEY_PRESENT="${window_model_key:+1}" BENCH_ROOT_PID=$$
exec caffeinate -dimsu "$dir/with-compose-lock.sh" python3 -BI "$dir/schedule.py" window "$@" < <(printf '%s' "$window_model_key")
