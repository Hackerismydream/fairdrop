#!/usr/bin/env bash
set +x
set -euo pipefail
cd "$(dirname "$0")/../.."
case "${1:-}" in
  cs) shift; exec bench/with-compose-lock.sh python3 bench/ai/cs/eval.py "$@" ;;
  *) echo '用法：bench/ai/eval.sh cs --split dev|frozen --prompt cs-agent@v1 --max-calls N [--stub]' >&2; exit 2 ;;
esac
