#!/usr/bin/env bash
# 数据库迁移：按文件名顺序，对每个库执行 db/migrations/ 下的全部 .sql。make db-migrate 调的就是它。
#   db/migrate.sh                 # 默认迁移开发库 fairdrop 和压测库 fairdrop_bench
#   db/migrate.sh 库名 [库名...]  # 只迁移指定的库（bench/check-migrations.sh 用）
#
# 约定（详见 docs/database.md 第 1 节）：
#   - 文件名 NNNN-<模块 id>.sql，四位序号决定执行顺序；0000-helpers.sql 建辅助存储过程。
#   - 每个文件都能重复执行：建表用 CREATE TABLE IF NOT EXISTS，加列、加索引、改 CHECK 用 0000 里的过程（先查 information_schema）。
#   - 不记「执行过哪些」，每次全部重新执行一遍，已经做过的都是空操作。
#   - schema.sql 始终是最终形态。新数据卷由容器的初始化脚本按 schema.sql 建好，迁移全部是空操作。
# 库不存在就跳过（fairdrop_bench 由 bench/prepare.sh 建，表在应用启动时按 schema.sql 建）。
# 用 docker-compose.yml 里 MySQL 的 root 账号（dev 值）经 docker exec 执行，只用于本机开发环境。
set -euo pipefail

DIR="$(cd "$(dirname "$0")" && pwd)"
MYSQL_CONTAINER="${FAIRDROP_MYSQL_CONTAINER:-fairdrop-mysql-1}"
ROOT_PASSWORD="${FAIRDROP_MYSQL_ROOT_PASSWORD:-fairdrop-root}"

mysql_root() {
  docker exec -i -e MYSQL_PWD="$ROOT_PASSWORD" "$MYSQL_CONTAINER" \
    mysql -uroot --default-character-set=utf8mb4 -N -B "$@"
}

dbs=("$@")
[[ ${#dbs[@]} -gt 0 ]] || dbs=(fairdrop fairdrop_bench)

files=()
while IFS= read -r f; do files+=("$f"); done < <(find "$DIR/migrations" -maxdepth 1 -name '[0-9][0-9][0-9][0-9]-*.sql' | sort)
[[ ${#files[@]} -gt 0 ]] || { echo "db/migrations/ 下没有迁移文件" >&2; exit 1; }

for db in "${dbs[@]}"; do
  exists="$(mysql_root -e "SELECT COUNT(*) FROM information_schema.SCHEMATA WHERE SCHEMA_NAME = '$db'")"
  if [[ "$exists" != "1" ]]; then
    echo "[migrate] 库 $db 不存在，跳过" >&2
    continue
  fi
  for f in "${files[@]}"; do
    echo "[migrate] $db ← $(basename "$f")" >&2
    mysql_root "$db" <"$f"
  done
done
