CREATE TABLE IF NOT EXISTS fd_pickup_terminal (
    user_id BIGINT PRIMARY KEY,
    store_id BIGINT NOT NULL
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS fd_pickup_ticket (
    order_no VARCHAR(32) PRIMARY KEY,
    booking_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL UNIQUE,
    code_version INT NOT NULL,
    code_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL UNIQUE,
    store_id BIGINT NOT NULL,
    status VARCHAR(8) NOT NULL DEFAULT 'READY',
    CHECK (status IN ('READY','USED'))
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS fd_pickup_receipt (
    order_no VARCHAR(32) PRIMARY KEY,
    store_id BIGINT NOT NULL,
    terminal_id BIGINT NOT NULL,
    redeemed_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    KEY idx_pickup_time (redeemed_at)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS fd_pickup_request (
    terminal_id BIGINT NOT NULL,
    request_key CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    order_no VARCHAR(32) NOT NULL,
    PRIMARY KEY (terminal_id,request_key)
) ENGINE=InnoDB;
