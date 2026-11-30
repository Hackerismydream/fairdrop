#!/usr/bin/env bash
set +x
set -euo pipefail
cd "${0%/*}/../.."
case "${1:-}" in
  cs) shift; exec bench/ai/cs/run.sh "$@" ;;
  *) echo '用法：bench/ai/eval.sh cs --split dev|frozen --prompt cs-agent@v1 --max-calls N [--stub]' >&2; exit 2 ;;
esac
