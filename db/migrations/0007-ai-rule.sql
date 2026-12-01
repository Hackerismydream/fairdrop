CREATE TABLE IF NOT EXISTS fd_drop_announcement (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  drop_id BIGINT NOT NULL,
  version INT NOT NULL CHECK (version >= 1),
  title VARCHAR(128) NOT NULL,
  body TEXT NOT NULL,
  body_sha256 CHAR(64) NOT NULL,
  status VARCHAR(16) NOT NULL CHECK (status IN ('DRAFT','PUBLISHED')),
  published_drop_id BIGINT GENERATED ALWAYS AS (CASE WHEN status = 'PUBLISHED' THEN drop_id END) STORED,
  created_by BIGINT NOT NULL,
  created_at DATETIME(3) NOT NULL,
  published_at DATETIME(3),
  anchor_json TEXT,
  override_record_json TEXT,
  UNIQUE KEY uk_announcement_version (drop_id, version),
  UNIQUE KEY uk_announcement_published (published_drop_id),
  CONSTRAINT chk_announcement_anchor CHECK (
    ((status = 'PUBLISHED') = (anchor_json IS NOT NULL)) AND
    (override_record_json IS NULL OR anchor_json IS NOT NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS fd_announcement_check (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  announcement_id BIGINT NOT NULL,
  drop_id BIGINT NOT NULL,
  attempt INT NOT NULL,
  status VARCHAR(16) NOT NULL CHECK (status IN ('RUNNING','DONE','ABORTED')),
  running_announcement_id BIGINT GENERATED ALWAYS AS (CASE WHEN status = 'RUNNING' THEN announcement_id END) STORED,
  config_hash CHAR(64) NOT NULL,
  config_snapshot MEDIUMTEXT NOT NULL,
  verdict VARCHAR(16) CHECK (verdict IN ('CONSISTENT','INCONSISTENT','UNDETERMINED')),
  reason_code VARCHAR(32),
  fields JSON,
  ai_call_id BIGINT,
  prompt_version VARCHAR(32),
  requested_by BIGINT NOT NULL,
  started_at DATETIME(3) NOT NULL,
  finished_at DATETIME(3),
  UNIQUE KEY uk_ann_check_attempt (announcement_id, attempt),
  UNIQUE KEY uk_ann_check_running (running_announcement_id),
  KEY idx_ann_check_drop (drop_id, started_at),
  CONSTRAINT chk_ann_check_done CHECK ((status = 'DONE') = (verdict IS NOT NULL)),
  CONSTRAINT chk_ann_check_finished CHECK ((status = 'RUNNING') = (finished_at IS NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS fd_announcement_override (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  check_id BIGINT NOT NULL,
  announcement_id BIGINT NOT NULL,
  drop_id BIGINT NOT NULL,
  status VARCHAR(16) NOT NULL CHECK (status IN ('REQUESTED','APPROVED')),
  reason VARCHAR(500) NOT NULL,
  requested_by BIGINT NOT NULL,
  approved_by BIGINT,
  requested_at DATETIME(3) NOT NULL,
  approved_at DATETIME(3),
  UNIQUE KEY uk_override_check (check_id),
  KEY idx_override_drop (drop_id),
  CONSTRAINT chk_override_approved CHECK ((status = 'APPROVED') = (approved_by IS NOT NULL AND approved_at IS NOT NULL)),
  CONSTRAINT chk_override_two_admins CHECK (approved_by IS NULL OR approved_by <> requested_by)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
