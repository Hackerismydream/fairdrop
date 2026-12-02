#!/usr/bin/env bash
# 使用集成测试的隔离库和 Redis db。传 --browser 额外走查真实页面。
set -euo pipefail
cd "$(dirname "$0")/../.."
case "${1:-}" in
  --browser) set -- -Dpickup.browser=true;;
  "") ;;
  *) echo 'usage: smoke.sh [--browser]' >&2; exit 2;;
esac
exec bench/with-compose-lock.sh mvn ${MVN_ARGS:-} -Dtest=PickupIntegrationTest "$@" test
