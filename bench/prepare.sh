#!/usr/bin/env bash
# 准备一份干净的压测数据：重建 fairdrop_bench 库、清空 Redis db 2、删掉 .bench 队列。
# 不碰开发库 fairdrop、测试库 fairdrop_test、Redis db 0/1。
# 先对已有的库执行一遍迁移（make db-migrate）：fairdrop_bench 马上要删掉重建，迁移主要是给开发库 fairdrop 补上新的列和索引。
#   bench/prepare.sh
source "$(dirname "$0")/lib.sh"
compose_lock_hold "bench/prepare.sh"

make -C "$REPO_DIR" --no-print-directory db-migrate
compose up -d --wait >/dev/null 2>&1
assert_replica_linked

log "重建 $BENCH_DB 库（表由应用启动时按 schema.sql 建）"
mysql_root -e "DROP DATABASE IF EXISTS $BENCH_DB;
  CREATE DATABASE $BENCH_DB DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
  GRANT ALL PRIVILEGES ON $BENCH_DB.* TO 'fairdrop'@'%';"

log "清空 Redis db ${REDIS_DB}（主节点，会复制到从节点）"
redis_master FLUSHDB >/dev/null

log "删掉 .bench 队列（应用启动时重新声明）"
for q in fairdrop.registration.bench fairdrop.registration.bench.dlq; do
  curl -s -o /dev/null -u fairdrop:fairdrop -X DELETE "$RABBIT_MGMT/api/queues/%2F/$q" || true
done
