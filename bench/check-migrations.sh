#!/usr/bin/env bash
# 检查迁移：旧版 schema.sql 建的库跑完迁移以后，和按当前 schema.sql 新建的库是不是一模一样。不出数字，退出码 0 才算过。
#   bench/check-migrations.sh            # 旧版取「每个迁移文件加进 git 之前的那一版 schema.sql」，逐个检查
#   bench/check-migrations.sh <提交>...  # 指定拿哪些提交里的 schema.sql 当旧版
#
# 每个旧版做一遍：在同一个 MySQL 里建三个临时库
#   old   按旧版 schema.sql 建表，再跑两遍迁移（第二遍检查能重复执行）
#   fresh 按当前 schema.sql 建表，不跑迁移
#   new   按当前 schema.sql 建表，再跑一遍迁移（检查新卷上迁移全是空操作）
# 然后逐表比 SHOW CREATE TABLE：old 和 fresh、new 和 fresh 的表一样、每张表的定义一样才算过。最后删掉临时库。
# 只建删 fd_migcheck_ 开头的临时库，不碰 fairdrop、fairdrop_bench、fairdrop_test。
source "$(dirname "$0")/lib.sh"

SCHEMA=src/main/resources/db/schema.sql
prefix="fd_migcheck_$$"
created=()
cleanup() {
  for db in "${created[@]-}"; do
    [[ -n "$db" ]] && mysql_root -e "DROP DATABASE IF EXISTS \`$db\`" || true
  done
}
trap cleanup EXIT

mysql_exec() { docker exec -i -e MYSQL_PWD=fairdrop-root "$MYSQL" mysql -uroot --default-character-set=utf8mb4 -N -B "$@"; }

new_db() {
  mysql_exec -e "DROP DATABASE IF EXISTS \`$1\`; CREATE DATABASE \`$1\` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci"
  created+=("$1")
}

# 一个库里每张表的 SHOW CREATE TABLE，按表名排序
dump_tables() {
  local t
  for t in $(mysql_exec "$1" -e "SHOW TABLES" | sort); do
    echo "== $t"
    mysql_exec "$1" -e "SHOW CREATE TABLE \`$t\`" | cut -f2- | sed 's/\\n/\n/g'
  done
}

revs=("$@")
if [[ ${#revs[@]} -eq 0 ]]; then
  while IFS= read -r c; do
    revs+=("$c^")
  done < <(git -C "$REPO_DIR" log --diff-filter=A --format=%H -- db/migrations/ | sort -u)
fi
if [[ ${#revs[@]} -eq 0 ]]; then
  log "git 里还没有迁移文件，拿 HEAD 的 schema.sql 当旧版"
  revs=(HEAD)
fi

fail=0
fresh="${prefix}_fresh"
new_db "$fresh"
mysql_exec "$fresh" <"$REPO_DIR/$SCHEMA"
expected="$(dump_tables "$fresh")"

new="${prefix}_new"
new_db "$new"
mysql_exec "$new" <"$REPO_DIR/$SCHEMA"
"$REPO_DIR/db/migrate.sh" "$new" 2>/dev/null
if ! diff <(echo "$expected") <(dump_tables "$new") >"$OUT_DIR/check-migrations.diff"; then
  log "没通过：新建的库跑完迁移以后变了（迁移在新卷上应该是空操作，schema.sql 可能不是最终形态）"
  cat "$OUT_DIR/check-migrations.diff" >&2
  fail=1
else
  log "通过：按当前 schema.sql 新建的库，跑迁移是空操作"
fi

for rev in "${revs[@]}"; do
  short="$(git -C "$REPO_DIR" rev-parse --short "$rev" 2>/dev/null || echo "$rev")"
  if ! git -C "$REPO_DIR" cat-file -e "$rev:$SCHEMA" 2>/dev/null; then
    log "跳过 $short：这个提交里没有 $SCHEMA"
    continue
  fi
  old="${prefix}_old_${short}"
  new_db "$old"
  git -C "$REPO_DIR" show "$rev:$SCHEMA" | mysql_exec "$old"
  "$REPO_DIR/db/migrate.sh" "$old" 2>/dev/null
  "$REPO_DIR/db/migrate.sh" "$old" 2>/dev/null
  if diff <(echo "$expected") <(dump_tables "$old") >"$OUT_DIR/check-migrations.diff"; then
    log "通过：$short 的 schema.sql 跑两遍迁移以后，和当前 schema.sql 新建的库一样"
  else
    log "没通过：$short 的 schema.sql 跑两遍迁移以后，和当前 schema.sql 新建的库不一样（< 当前，> 迁移后）"
    cat "$OUT_DIR/check-migrations.diff" >&2
    fail=1
  fi
done
exit "$fail"
