CALL fd_mig_add_column('fd_drop', 'config_hash', 'CHAR(64) NULL');
CALL fd_mig_add_column('fd_drop', 'config_snapshot', 'MEDIUMTEXT NULL');
CALL fd_mig_add_column('fd_drop', 'draw_freeze_at', 'DATETIME(3) NULL');

CREATE TABLE IF NOT EXISTS fd_draw (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    drop_id BIGINT NOT NULL,
    round_no INT NOT NULL DEFAULT 1,
    status VARCHAR(16) NOT NULL,
    algorithm_version VARCHAR(16) NOT NULL DEFAULT 'v1',
    entry_count INT NOT NULL,
    excluded_count INT NOT NULL,
    list_hash CHAR(64) NOT NULL,
    exclusion_hash CHAR(64) NOT NULL,
    config_hash CHAR(64) NOT NULL,
    beacon VARCHAR(32) NOT NULL,
    beacon_chain CHAR(64) NOT NULL,
    beacon_genesis BIGINT NOT NULL,
    beacon_period_s INT NOT NULL,
    beacon_round BIGINT NOT NULL,
    late_commit BOOLEAN NOT NULL,
    beacon_value CHAR(64) NULL,
    beacon_signature TEXT NULL,
    seed CHAR(64) NULL,
    frozen_at DATETIME(3) NOT NULL,
    committed_at DATETIME(3) NOT NULL,
    seeded_at DATETIME(3) NULL,
    drawn_at DATETIME(3) NULL,
    published_at DATETIME(3) NULL,
    notified_at DATETIME(3) NULL COMMENT '公布后的通知已送达',
    runner_id VARCHAR(36) NULL,
    lease_until DATETIME(3) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_draw_drop (drop_id, round_no),
    KEY idx_draw_status_lease (status, lease_until),
    CONSTRAINT chk_draw_status CHECK (status IN ('FROZEN','COMMITTED','SEEDED','DRAWN','PUBLISHED')),
    CONSTRAINT chk_draw_seed CHECK (status IN ('FROZEN','COMMITTED') OR seed IS NOT NULL)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS fd_draw_exclusion (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    drop_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    entry_ref CHAR(16) NULL COMMENT '冻结时定稿，避免以后更换 pepper 影响公示',
    reason_code VARCHAR(32) NOT NULL,
    note VARCHAR(255) NULL,
    decided_by BIGINT NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_draw_exclusion (drop_id, user_id),
    CONSTRAINT chk_exclusion_reason CHECK (reason_code IN ('MULTI_ACCOUNT','RATE_ABUSE','MANUAL'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS fd_draw_entry (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    drop_id BIGINT NOT NULL,
    round_no INT NOT NULL DEFAULT 1,
    entry_ref CHAR(16) NOT NULL,
    user_id BIGINT NOT NULL,
    bucket_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    seats INT NOT NULL DEFAULT 1,
    weight DECIMAL(12,6) NULL,
    UNIQUE KEY uk_draw_entry_ref (drop_id, round_no, entry_ref),
    UNIQUE KEY uk_draw_entry_user (drop_id, round_no, user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS fd_draw_result (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    drop_id BIGINT NOT NULL,
    round_no INT NOT NULL DEFAULT 1,
    entry_ref CHAR(16) NOT NULL,
    user_id BIGINT NOT NULL,
    bucket_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    seats INT NOT NULL DEFAULT 1,
    weight DECIMAL(12,6) NULL,
    score CHAR(64) NOT NULL,
    bucket_rank INT NOT NULL,
    won BOOLEAN NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_draw_result_user (drop_id, round_no, user_id),
    UNIQUE KEY uk_draw_result_rank (drop_id, round_no, bucket_key, bucket_rank),
    CONSTRAINT chk_draw_result_rank CHECK (bucket_rank > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 日志按外壳成链。锁链头行让不同发售同时承诺时也只会有一个后继。
CREATE TABLE IF NOT EXISTS fd_draw_log_head (
    skin VARCHAR(32) NOT NULL PRIMARY KEY,
    last_seq BIGINT NOT NULL DEFAULT 0,
    last_hash CHAR(64) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS fd_draw_commit_log (
    skin VARCHAR(32) NOT NULL,
    seq BIGINT NOT NULL,
    drop_id BIGINT NOT NULL,
    round_no INT NOT NULL,
    draw_json_sha256 CHAR(64) NOT NULL,
    prev_hash CHAR(64) NOT NULL,
    entry_hash CHAR(64) NOT NULL,
    created_at DATETIME(3) NOT NULL,
    PRIMARY KEY (skin, seq),
    UNIQUE KEY uk_log_draw (drop_id, round_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
