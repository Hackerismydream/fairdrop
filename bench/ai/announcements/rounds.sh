# Sourced by bench/ai/eval.sh after taking the Compose lock.
round_names=()
need_calls=0
for ((n=1;n<=runs;n++)); do
  name="$suite-$split-$n"
  if (( runs == 1 )); then name=${BENCH_RUN_NAME:-$name}; fi
  round_names+=("$name")
  result=$(bench_path ai "$name")
  if (( verify_only )) && [[ ! -f "$result/DONE" ]]; then log "缺少待核对的 DONE"; exit 2; fi
  if [[ -s "$result.partial/attempts.jsonl" ]]; then
    log "已有派发记录且缺少 DONE，保留 $result.partial；请先按调用键核对"
    exit 2
  fi
  if [[ ! -f "$result/DONE" ]]; then need_calls=1; fi
done
# The read-only gateway still supplies the active prompt/model identity for DONE.
if (( ! need_calls )); then verify_only=1; fi
start_eval
failed=0
n=0
for name in "${round_names[@]}"; do
  n=$((n+1))
  result=$(bench_path ai "$name")
  bench_begin ai "$name" ${smoke_args[@]+"${smoke_args[@]}"}
  expected_id=$run_id
  if [[ -n "$expected_id" && "$runs" != 1 ]]; then expected_id="$expected_id-$n"; fi
  if (( ! bench_skipped )); then
    id=${run_id:-"eval-$(date +%s)-$$"}
    (( runs == 1 )) || id="$id-$n"
    rc=0
    python3 -I "bench/ai/$suite/run_eval.py" "$split" "$id" "$concurrency" "$max_calls" "$prompt" "$port" "$work/admin.token" "$dir" "$stub" || rc=$?
    if (( rc > 1 )) || [[ ! -s "$dir/score.json" ]]; then
      bench_stop_monitor
      if [[ ! -e "$dir/FAILED" ]]; then
        echo '{"invariant":[],"validity":["评测未完成，请核对本轮元数据及派发记录"]}' >"$dir/FAILED"
      fi
      exit 2
    fi
    if (( rc != 0 )); then
      bench_stop_monitor
      echo '{"invariant":[],"validity":["评测含 skipped 或复用调用，详见 score.json"]}' >"$dir/FAILED"
      bench_archive_partial .failed
      log "本轮无效，结果保留在 $(dirname "$result")/.failed；可在同一窗口使用新 runId 补跑"
      failed=1
      continue
    fi
    bench_end
    log "结果 $result"
  else
    python3 -I "bench/ai/$suite/run_eval.py" "$split" "$expected_id" "$concurrency" "$max_calls" "$prompt" "$port" "$work/admin.token" "$result" "$stub" verify
  fi
  python3 -I -c 'import json,sys;sys.exit(0 if json.load(open(sys.argv[1]))["valid"] else 1)' "$result/score.json" || failed=1
done
exit "$failed"
