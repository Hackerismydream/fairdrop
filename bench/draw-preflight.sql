-- @run_end 按发售时区（UTC+8）传入，draw_freeze_at 是最晚承诺时刻。
SELECT d.id, d.closes_at, d.draw_freeze_at, d.draw_at
FROM fd_drop AS d
WHERE d.skin = @active_skin
  AND d.status = 'PUBLISHED'
  AND d.closes_at <= @run_end
  AND (d.draw_freeze_at IS NULL
       OR d.draw_freeze_at <= TIMESTAMPADD(SECOND, @freeze_margin_seconds, @run_end))
  AND NOT EXISTS (SELECT 1 FROM fd_draw AS x WHERE x.drop_id = d.id AND x.round_no = 1)
ORDER BY d.id;
