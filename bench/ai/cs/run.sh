#!/usr/bin/env bash
set +x
set +a
set -euo pipefail
unset cs_provider_key
cs_provider_key=${DEEPSEEK_API_KEY:-}
unset DEEPSEEK_API_KEY
source bench/lib.sh
plans=$(python3 bench/ai/cs/eval.py --print-runs "$@")
compose_lock_hold "bench/ai/eval.sh cs"
trap 'bench_stop_monitor; compose_lock_release' EXIT
window=${BENCH_WINDOW:-}
while read -r run_id mode; do
  BENCH_WINDOW=$window
  probes=()
  if [[ "$mode" == stub ]]; then
    cs_provider_key=''
    export BENCH_WINDOW=${BENCH_WINDOW:-local-ai-cs}
    bench_smoke_option --smoke
    probes=(--smoke)
  fi
  bench_begin ai "$run_id" ${probes[@]+"${probes[@]}"}
  if (( bench_skipped )); then
    log "结果目录已经完成，请另选 run id"
    exit 2
  fi
  rc=0
  FAIRDROP_CS_RESULT_DIR="$dir" DEEPSEEK_API_KEY="$cs_provider_key" \
    python3 bench/ai/cs/eval.py "$@" --runs 1 --run-id "$run_id" || rc=$?
  if (( rc )); then
    bench_stop_monitor
    bench_archive_partial .failed
    exit "$rc"
  fi
  bench_end
done <<< "$plans"
