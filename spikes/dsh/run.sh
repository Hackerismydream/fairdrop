#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
: "${DEEPSEEK_API_KEY:?pass the key in the environment}"
SPIKE_TMP="$(mktemp -d)"
export SPIKE_TMP
trap 'rm -rf -- "$SPIKE_TMP"' EXIT
mkdir -p "$SPIKE_TMP/dsh"
cp cordis.patch.yml policy.mjs "$SPIKE_TMP/dsh/"
java -jar target/dsh-spike-0.1.0.jar
cat "$SPIKE_TMP/dsh/spike-audit.jsonl"
