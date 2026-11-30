#!/usr/bin/env bash
# 用连接级临时表覆盖真实表名，只核对启动前检查的候选集合。
source "$(dirname "$0")/lib.sh"
compose_lock_hold "bench/test-draw-preflight.sh"
query=$(cat "$BENCH_DIR/draw-preflight.sql")
rows=$(mysql_bench -e "
  CREATE TEMPORARY TABLE fd_drop (
    id INT, skin VARCHAR(32), status VARCHAR(20), closes_at DATETIME(3), draw_freeze_at DATETIME(3), draw_at DATETIME(3));
  CREATE TEMPORARY TABLE fd_draw (drop_id INT, round_no INT);
  SET @active_skin='trendy-toy', @run_end='2026-01-01 12:00:00.000', @freeze_margin_seconds=120;
  SET @edge='2026-01-01 12:02:00.000', @after='2026-01-01 12:02:00.001';
  INSERT INTO fd_drop VALUES
    (1,@active_skin,'PUBLISHED',@run_end,@edge,@edge),
    (2,@active_skin,'PUBLISHED',@run_end,@after,@after),
    (3,@active_skin,'PUBLISHED',@after,@edge,@edge),
    (4,@active_skin,'CANCELLED',@run_end,@edge,@edge),
    (5,@active_skin,'PUBLISHED',@run_end,@edge,@edge),
    (6,@active_skin,'PUBLISHED',@run_end,NULL,@edge),
    (7,@active_skin,'PUBLISHED',@run_end,'2025-01-01',@edge),
    (8,'another-skin','PUBLISHED',@run_end,@edge,@edge);
  INSERT INTO fd_draw VALUES (5,1);
  $query")
ids=$(cut -f1 <<<"$rows")
[[ "$ids" == $'1\n6\n7' ]] || { log "启动前检查选错了发售，实际编号：$ids"; exit 1; }
log "启动前检查通过：包含到期、余量边界和旧发售，排除尚未到期、未截止、已取消、已冻结和其他外壳的场次"
