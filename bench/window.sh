#!/usr/bin/env bash
set +x
set +a
set -eu
unset window_credential
window_credential=${DEEPSEEK_API_KEY:-}
unset DEEPSEEK_API_KEY
dir="$(cd "$(dirname "$0")" && pwd)"
for arg in "$@"; do
  if [[ "$arg" == --dry-run ]]; then exec python3 -BI "$dir/schedule.py" window "$@"; fi
done
source "$dir/lib.sh"
export BENCH_ROOT_PID=$$
compose_lock_hold 'bench/window.sh'
trap 'exit 129' HUP
caffeinate -dimsu -w "$$" &
# 仅调度进程读取匿名管道。锁、空闲探针及非模型块均不继承凭据。
python3 -BI "$dir/schedule.py" window "$@" --credential-fd 3 3< <(printf '%s' "$window_credential")
