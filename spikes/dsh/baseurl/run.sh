#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
export BASEURL_RESULTS="$(mktemp -d ../../bench/results/local-dsh-baseurl-XXXXXXXX)"
echo "captures=$BASEURL_RESULTS"
mvn "$@" -Dspike.buildDirectory=target/baseurl -Dspike.testSources=baseurl -Dtest=GatewayTest test
