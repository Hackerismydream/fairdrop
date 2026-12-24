#!/usr/bin/env bash
# 核对模式让 register.lua 每次多调一次 INFO server。这里只测脚本本身在 Redis 上多花多少：
# 在主节点容器里用 redis-benchmark 跑两个最小的脚本，各 3 轮，一个只有 SETBIT，一个先 INFO server 再 SETBIT。
# 这不是端到端的数：不含网络、应用和库，只说明 Redis 执行这条脚本的开销变了多少。
#   bench/info-cost.sh [结果目录名，默认 info-cost]
# 用 Redis db 15 的一个 key，跑完删掉，不碰压测用的 db 2。
source "$(dirname "$0")/lib.sh"

label="${1:-info-cost}"
out="$RESULTS_DIR/$label"
mkdir -p "$out"
key="bench:info-cost"
plain="redis.call('SETBIT', KEYS[1], 1, 1) return 1"
with_info="local me = string.match(redis.call('INFO', 'server'), 'run_id:(%x+)') redis.call('SETBIT', KEYS[1], 1, 1) return 1"

{
  echo "日期 $(date '+%Y-%m-%d %H:%M:%S')"
  echo "$(docker exec "$MASTER" redis-server --version)"
  echo "redis-benchmark 在 $MASTER 容器里直连本机 6379，-n 200000 -c 50 -P 1，db 15"
  for round in 1 2 3; do
    for name in plain with_info; do
      script="${!name}"
      rps="$(docker exec "$MASTER" redis-benchmark -n 200000 -c 50 --dbnum 15 -q \
               EVAL "$script" 1 "$key" | tr '\r' '\n' | grep -o '[0-9.]* requests per second' | tail -1)"
      echo "第 ${round} 轮 ${name}：${rps}"
    done
  done
  echo "plain     = $plain"
  echo "with_info = $with_info"
} | tee "$out/result.txt"
docker exec "$MASTER" redis-cli -n 15 DEL "$key" >/dev/null
log "结果写到 $out/result.txt"
