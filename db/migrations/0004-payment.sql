CALL fd_mig_add_column('fd_drop_sku', 'price_cents', 'INT NOT NULL DEFAULT 0');
CALL fd_mig_add_check('fd_drop_sku', 'chk_drop_sku_price', 'price_cents >= 0');

CREATE TABLE IF NOT EXISTS fd_order (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    order_no VARCHAR(32) NOT NULL,
    drop_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    sku_id BIGINT NOT NULL,
    source VARCHAR(16) NOT NULL,
    bucket_key VARCHAR(64) CHARACTER SET ascii,
    slot_no INT,
    slot_round INT,
    bucket_rank INT,
    amount_cents INT NOT NULL,
    status VARCHAR(16) NOT NULL,
    expire_at DATETIME(3) NOT NULL,
    paid_at DATETIME(3),
    paid_payment_id BIGINT,
    closed_at DATETIME(3),
    close_reason VARCHAR(16),
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_order_no (order_no),
    UNIQUE KEY uk_order_drop_user (drop_id,user_id),
    UNIQUE KEY uk_order_slot_round (drop_id,bucket_key,slot_no,slot_round),
    UNIQUE KEY uk_order_rank (drop_id,bucket_key,bucket_rank),
    KEY idx_order_status_expire (status,expire_at),
    KEY idx_order_user (user_id,created_at),
    CONSTRAINT chk_order_source CHECK (source IN ('DRAW','BACKFILL','FCFS')),
    CONSTRAINT chk_order_slot CHECK ((source='FCFS' AND bucket_key IS NULL AND slot_no IS NULL AND slot_round IS NULL AND bucket_rank IS NULL)
        OR (bucket_key IS NOT NULL AND slot_no IS NOT NULL AND slot_no>0 AND bucket_rank IS NOT NULL AND bucket_rank>0 AND slot_round IS NOT NULL
        AND ((source='DRAW' AND slot_round=0) OR (source='BACKFILL' AND slot_round>0)))),
    CONSTRAINT chk_order_status CHECK (status IN ('PENDING_PAYMENT','PAID','CLOSED')),
    CONSTRAINT chk_order_state_columns CHECK (
        (status='PENDING_PAYMENT' AND paid_at IS NULL AND paid_payment_id IS NULL AND closed_at IS NULL AND close_reason IS NULL)
        OR (status='PAID' AND paid_at IS NOT NULL AND closed_at IS NULL AND close_reason IS NULL)
        OR (status='CLOSED' AND closed_at IS NOT NULL AND close_reason IS NOT NULL AND paid_at IS NULL AND paid_payment_id IS NULL)),
    CONSTRAINT chk_order_paid_before_expire CHECK (paid_at IS NULL OR paid_at < expire_at),
    CONSTRAINT chk_order_close_reason CHECK (close_reason IN ('TIMEOUT','FORFEIT')),
    CONSTRAINT chk_order_amount CHECK (amount_cents >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS fd_payment (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    payment_no VARCHAR(32) NOT NULL,
    order_id BIGINT NOT NULL,
    channel VARCHAR(16) NOT NULL,
    channel_txn_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin,
    amount_cents INT NOT NULL,
    status VARCHAR(16) NOT NULL,
    succeeded_at DATETIME(3),
    notified_at DATETIME(3),
    notified_via VARCHAR(8),
    next_query_at DATETIME(3),
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_payment_no (payment_no),
    UNIQUE KEY uk_payment_channel_txn (channel,channel_txn_id),
    KEY idx_payment_order (order_id),
    KEY idx_payment_query (status,next_query_at),
    CHECK (status IN ('CREATED','SUCCEEDED')),
    CHECK ((status='SUCCEEDED') = (channel_txn_id IS NOT NULL AND notified_at IS NOT NULL)),
    CHECK (channel='MOCK')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS fd_refund (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    refund_no VARCHAR(32) NOT NULL,
    payment_id BIGINT NOT NULL,
    order_id BIGINT NOT NULL,
    reason VARCHAR(32) NOT NULL,
    amount_cents INT NOT NULL,
    status VARCHAR(16) NOT NULL,
    attempts INT NOT NULL DEFAULT 0,
    next_attempt_at DATETIME(3) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    finished_at DATETIME(3),
    UNIQUE KEY uk_refund_no (refund_no),
    UNIQUE KEY uk_refund_payment (payment_id),
    KEY idx_refund_pending (status,next_attempt_at),
    CHECK (reason IN ('PAID_AFTER_CLOSE','PAID_AFTER_EXPIRE','DUPLICATE_PAYMENT')),
    CHECK (status IN ('PENDING','SUCCEEDED')),
    CHECK ((status='SUCCEEDED') = (finished_at IS NOT NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS fd_outbox (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    event_type VARCHAR(32) NOT NULL,
    event_key VARCHAR(128) NOT NULL,
    payload JSON NOT NULL,
    status VARCHAR(16) NOT NULL,
    attempts INT NOT NULL DEFAULT 0,
    next_attempt_at DATETIME(3) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    sent_at DATETIME(3),
    UNIQUE KEY uk_outbox_event (event_type,event_key),
    KEY idx_outbox_pending (status,next_attempt_at),
    CHECK (status IN ('NEW','SENT'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS fd_order_issue (
    drop_id BIGINT PRIMARY KEY,
    winner_count INT NOT NULL,
    backfill_deadline DATETIME(3) NOT NULL,
    issued_at DATETIME(3) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS fd_backfill_cursor (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    drop_id BIGINT NOT NULL,
    bucket_key VARCHAR(64) CHARACTER SET ascii NOT NULL,
    quota INT NOT NULL,
    last_rank INT NOT NULL,
    next_rank BIGINT NOT NULL,
    exhausted_at DATETIME(3),
    exhausted_reason VARCHAR(32),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_backfill_cursor (drop_id,bucket_key),
    CHECK (quota>0 AND last_rank>=0 AND next_rank>quota),
    CHECK ((exhausted_at IS NULL) = (exhausted_reason IS NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS fd_slot_release (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    drop_id BIGINT NOT NULL,
    bucket_key VARCHAR(64) CHARACTER SET ascii NOT NULL,
    slot_no INT NOT NULL,
    last_round INT,
    reason VARCHAR(32) NOT NULL,
    released_at DATETIME(3) NOT NULL,
    slot_count INT NOT NULL DEFAULT 1,
    CONSTRAINT chk_release_range CHECK (slot_count > 0 AND (last_round IS NULL OR slot_count = 1)),
    UNIQUE KEY uk_slot_release (drop_id,bucket_key,slot_no),
    CHECK (reason IN ('WAITLIST_EXHAUSTED','DEADLINE_PASSED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Earlier payment schemas stored each release separately and used a signed INT cursor.
CALL fd_mig_add_column('fd_slot_release', 'slot_count', 'INT NOT NULL DEFAULT 1');
CALL fd_mig_add_check('fd_slot_release', 'chk_release_range', 'slot_count > 0 AND (last_round IS NULL OR slot_count = 1)');
CALL fd_mig_add_column('fd_payment', 'notified_via', 'VARCHAR(8) AFTER notified_at');

SET @fd_cursor_ddl = IF(EXISTS (
    SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE()
    AND table_name='fd_backfill_cursor' AND column_name='next_rank' AND data_type='int'),
    'ALTER TABLE fd_backfill_cursor DROP CHECK fd_backfill_cursor_chk_1, MODIFY next_rank BIGINT NOT NULL, ADD CONSTRAINT fd_backfill_cursor_chk_1 CHECK (quota>0 AND last_rank>=0 AND next_rank>quota)', 'DO 0');
CALL fd_mig_exec(@fd_cursor_ddl);
