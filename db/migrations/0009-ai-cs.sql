CREATE TABLE IF NOT EXISTS fd_cs_session (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    session_no VARCHAR(32) COLLATE utf8mb4_bin NOT NULL UNIQUE,
    user_id BIGINT NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE' CHECK(status IN ('ACTIVE','HANDOFF','CLOSED')),
    close_reason VARCHAR(32),
    dsh_session_id VARCHAR(64) COLLATE utf8mb4_bin UNIQUE,
    mcp_token_hash CHAR(64) COLLATE utf8mb4_bin UNIQUE,
    turns INT NOT NULL DEFAULT 0,
    turn_state VARCHAR(16) NOT NULL DEFAULT 'IDLE' CHECK(turn_state IN ('IDLE','RUNNING')),
    turn_started_at DATETIME(3),
    handoff_reason VARCHAR(200),
    handoff_at DATETIME(3),
    closed_at DATETIME(3),
    eval_run_id VARCHAR(64),
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    last_active_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    INDEX(user_id,status), INDEX(user_id,created_at), INDEX(status,handoff_at), INDEX(status,last_active_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS fd_cs_message (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    session_id BIGINT NOT NULL,
    turn_no INT NOT NULL,
    role VARCHAR(16) NOT NULL CHECK(role IN ('USER','ASSISTANT','SYSTEM')),
    client_message_id VARCHAR(64) COLLATE utf8mb4_bin,
    content TEXT NOT NULL,
    result VARCHAR(16),
    error_code VARCHAR(32),
    tools JSON,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE(session_id,client_message_id), INDEX(session_id,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS fd_cs_action (
    action_no VARCHAR(32) COLLATE utf8mb4_bin PRIMARY KEY,
    session_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    turn_no INT NOT NULL,
    kind VARCHAR(16) NOT NULL DEFAULT 'FORFEIT' CHECK(kind='FORFEIT'),
    order_no VARCHAR(32) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING' CHECK(status IN ('PENDING','CONFIRMING','DONE','FAILED','CANCELLED','EXPIRED')),
    error_code VARCHAR(32),
    pending_key VARCHAR(80) GENERATED ALWAYS AS (IF(status IN ('PENDING','CONFIRMING'),CONCAT(session_id,':',order_no),NULL)) STORED UNIQUE,
    expires_at DATETIME(3) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    INDEX(session_id,created_at), INDEX(status,expires_at), INDEX(status,updated_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS fd_cs_dsh_session (
    session_id VARCHAR(64) COLLATE utf8mb4_bin PRIMARY KEY,
    header JSON NOT NULL,
    fence BIGINT NOT NULL,
    lease_owner VARCHAR(64),
    lease_expires_at DATETIME(6),
    next_seq BIGINT NOT NULL DEFAULT 0,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS fd_cs_dsh_event (
    session_id VARCHAR(64) COLLATE utf8mb4_bin NOT NULL,
    seq BIGINT NOT NULL,
    event JSON NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY(session_id,seq)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS fd_cs_turn_stat (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    dsh_session_id VARCHAR(64) COLLATE utf8mb4_bin NOT NULL,
    kind VARCHAR(8) NOT NULL CHECK(kind IN ('TURN','BLOCK')),
    plugin_turn INT NOT NULL,
    steps INT NOT NULL,
    llm_ms INT,
    tool_ms INT,
    input_tokens BIGINT,
    cache_read_tokens BIGINT,
    cache_creation_tokens BIGINT,
    output_tokens BIGINT,
    blocked_reason VARCHAR(32),
    started_at DATETIME(6) NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    INDEX(dsh_session_id,created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
