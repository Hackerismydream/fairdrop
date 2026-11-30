# Sourced by bench/ai/eval.sh after taking the Compose lock.
cp "bench/ai/posts/$split.jsonl" "$work/data.jsonl"
python3 -I bench/ai/posts/receipt.py identity "$work/data.jsonl" "$JAR" "$split" "$prompt" "$timeouts" \
  "$model" "$stub" "$timeout_rate" "$max_calls" "$concurrency" >"$work/base.json"
all_valid=true
for ((n=first_round;n<first_round+runs;n++)); do
  name="posts-$split-$n"
  [[ $timeouts == eval ]] || name="posts-prodtimeout-$split-$n"
  id=${run_id:-"eval-$(date +%s)-$$"}
  (( runs == 1 )) || id="$id-$n"
  result=$(bench_path ai "$name")
  if (( verify_only )); then
    [[ -f "$result/DONE" ]] || { log "缺少待核对的 DONE"; exit 2; }
    if [[ $timeouts == eval ]]; then
      python3 -I -c 'import json,sys; sys.exit(0 if json.load(open(sys.argv[1]))["valid"] is True else 1)' "$result/score.json"
    fi
  fi
  python3 -I bench/ai/posts/receipt.py prepare "$result" "$work/base.json" \
    "$id" "$run_id" "$work/request.json"
  if [[ ! -f "$result/DONE" && -z "$app_pid" ]]; then start_eval; fi
  bench_begin ai "$name" ${smoke_args[@]+"${smoke_args[@]}"}
  if (( bench_skipped == 0 )); then
    rc=0
    python3 -I bench/ai/posts/run_eval.py "$work/request.json" "$work/data.jsonl" "$port" "$work/admin.token" "$dir" || rc=$?
    (( rc < 2 )) || exit "$rc"
    bench_end
  fi
  valid=$(python3 -I -c 'import json, sys; print(str(json.load(open(sys.argv[1]))["valid"]).lower())' "$result/score.json")
  if [[ $valid == false ]]; then all_valid=false; fi
  log "结果 $result"
done
verdict="valid=$all_valid"
if [[ $all_valid == false ]]; then
  [[ $timeouts == prod ]] || exit 1
  verdict+='（照生产超时，预期）'
fi
