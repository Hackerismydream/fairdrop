CREATE TABLE IF NOT EXISTS fd_draw_cancellation (
    drop_id     BIGINT      NOT NULL,
    record_json TEXT        NOT NULL COMMENT '取消记录的规范 JSON 原文；公示日志里这场 round_no = -1 那一行的 draw_json_sha256 是它的 SHA-256',
    created_at  DATETIME(3) NOT NULL COMMENT '等于记录里的 cancelledAt',
    PRIMARY KEY (drop_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '名单承诺以后取消的发售：取消记录原文';
