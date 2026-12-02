-- FairDrop 表结构（唯一一份）。
--
-- 谁会执行它：
--   1. docker compose 首次创建 MySQL 数据卷时，容器入口脚本在 fairdrop 库上执行（挂载为 10-schema.sql）。
--   2. mvn test 时，Spring 在 fairdrop_test 库上先删表、再执行本文件。
--   3. bench profile 启动时在 fairdrop_bench 库上执行（全是 CREATE TABLE IF NOT EXISTS，库是空的才建表）。
-- 这里始终是最终形态。已有的库（旧数据卷）加列、加索引靠 db/migrations/ 下的迁移：改了这里的表结构，
-- 同时加一个迁移文件，make db-migrate 对 fairdrop、fairdrop_bench 执行；bench/check-migrations.sh 检查两边一致。
-- 用 ALTER TABLE 加的索引排在表的最后，这里也写在最后，SHOW CREATE TABLE 才对得上。
--
-- 约定：
--   1. 表名统一加 fd_ 前缀。user 是 MySQL 关键字、drop 是保留字，加前缀免得每条 SQL 都写反引号。
--   2. 时间列都是业务时区（Asia/Shanghai，+08:00）的 DATETIME(3)。应用侧用 LocalDateTime + 统一的 Clock，
--      MySQL 容器的 default-time-zone 也是 +08:00，所以 CURRENT_TIMESTAMP 和应用写入的时间是同一口径。
--   3. 不建外键：按架构约定，每张表只归一个模块读写，别的模块要数据调这个模块提供的方法；建了外键，库就把两个模块绑在一起了。
--      关联完整性由应用保证。这个项目不做分库分表；按 user_id 查的表保留 user_id 打头的索引（现在是 fd_registration 的 idx_registration_user）。
--   4. 主键都用 MySQL 自增（BIGINT AUTO_INCREMENT，实体上是 MyBatis-Plus 的 IdType.AUTO），不换分布式 ID。
--      用户 id 是稠密的自增编号，登记去重直接拿它当 Redis BitMap 的偏移量。
--      自增 id 能被猜出数量和顺序，以后对外、不能被猜的编号（订单号、核销码）另外生成，不拿主键充当（计划中）。

SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS fd_user (
    id                    BIGINT          NOT NULL AUTO_INCREMENT,
    phone                 CHAR(11)        NOT NULL COMMENT '手机号，登录账号',
    nickname              VARCHAR(32)     NOT NULL,
    role                  VARCHAR(16)     NOT NULL DEFAULT 'USER' COMMENT 'USER / ADMIN',
    real_name_hash        CHAR(64)        NULL COMMENT '实名信息的 HMAC-SHA256（十六进制），明文不落库；NULL 表示未实名',
    real_name_verified_at DATETIME(3)     NULL COMMENT '完成实名的时间',
    created_at            DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at            DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_user_phone (phone),
    -- 一个证件只能绑一个账号，这是「一人一签」的身份基础；MySQL 的唯一索引允许多个 NULL
    UNIQUE KEY uk_user_real_name_hash (real_name_hash),
    CONSTRAINT chk_user_role CHECK (role IN ('USER', 'ADMIN'))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '用户';

CREATE TABLE IF NOT EXISTS fd_store (
    id         BIGINT          NOT NULL AUTO_INCREMENT,
    name       VARCHAR(64)     NOT NULL COMMENT '门店名称',
    x          DOUBLE          NOT NULL COMMENT '经度',
    y          DOUBLE          NOT NULL COMMENT '纬度',
    address    VARCHAR(255)    NOT NULL,
    open_time  TIME            NOT NULL COMMENT '每日营业开始',
    close_time TIME            NOT NULL COMMENT '每日营业结束（不支持跨零点营业）',
    -- 门店只停用、不删除：提货预约和核销记录按 store_id 引用门店，又没有外键，删掉之后这些记录就查不到门店了
    enabled    BOOLEAN         NOT NULL DEFAULT TRUE COMMENT '是否启用；停用的门店不出现在用户端门店列表',
    created_at DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_store_name (name),
    -- 范围与 Redis GEO 一致，门店写进 GEO 时不会被拒
    CONSTRAINT chk_store_x CHECK (x BETWEEN -180 AND 180),
    CONSTRAINT chk_store_y CHECK (y BETWEEN -85.05112878 AND 85.05112878),
    CONSTRAINT chk_store_hours CHECK (open_time < close_time)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '提货门店';

-- 发售。status 只记生命周期，不记「登记中 / 已截止」：
-- 是否在登记期由服务端时钟和 opens_at / closes_at 现算，不靠定时任务去翻状态，
-- 这样不会出现「定时任务晚跑了几秒，截止后还能登记」这类问题。
CREATE TABLE IF NOT EXISTS fd_drop (
    id                     BIGINT          NOT NULL AUTO_INCREMENT,
    title                  VARCHAR(128)    NOT NULL COMMENT '标题',
    skin                   VARCHAR(32)     NOT NULL COMMENT '外壳：trendy-toy / concert / campus',
    opens_at               DATETIME(3)     NOT NULL COMMENT '开放登记时间',
    closes_at              DATETIME(3)     NOT NULL COMMENT '登记截止时间（不含）',
    draw_at                DATETIME(3)     NOT NULL COMMENT '抽签时间',
    payment_window_minutes INT             NOT NULL COMMENT '中签后的付款窗口（分钟），超时递补',
    status                 VARCHAR(16)     NOT NULL DEFAULT 'DRAFT' COMMENT 'DRAFT / PUBLISHED / DRAWN / CANCELLED',
    created_at             DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at             DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    config_hash CHAR(64) NULL,
    config_snapshot MEDIUMTEXT NULL,
    draw_freeze_at DATETIME(3) NULL,
    PRIMARY KEY (id),
    KEY idx_drop_status_opens (status, opens_at),
    CONSTRAINT chk_drop_window CHECK (opens_at < closes_at),
    CONSTRAINT chk_drop_draw CHECK (closes_at <= draw_at),
    CONSTRAINT chk_drop_payment CHECK (payment_window_minutes BETWEEN 1 AND 1440),
    CONSTRAINT chk_drop_status CHECK (status IN ('DRAFT', 'PUBLISHED', 'DRAWN', 'CANCELLED'))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '发售';

CREATE TABLE IF NOT EXISTS fd_drop_sku (
    id          BIGINT          NOT NULL AUTO_INCREMENT,
    drop_id     BIGINT          NOT NULL,
    name        VARCHAR(64)     NOT NULL COMMENT '款式名',
    total_quota INT             NOT NULL COMMENT '总名额',
    created_at  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    price_cents INT NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uk_drop_sku_name (drop_id, name),
    CONSTRAINT chk_drop_sku_quota CHECK (total_quota > 0),
    CONSTRAINT chk_drop_sku_price CHECK (price_cents >= 0)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '发售款式';

-- 登记。accepted_at 是受理时间，取值看确认模式：BROKER_CONFIRM、REDIS_STREAM 是 register.lua 里 Redis TIME 的结果，
-- 随消息带过来；SYNC_DB 是应用的 Clock 判登记阶段的那个时刻。created_at 是落库时间。
-- 前两种模式下登记经「受理 → MQ → 批量落库」写进来，两者之间隔着队列；判断「是否截止前登记」只看 accepted_at。
CREATE TABLE IF NOT EXISTS fd_registration (
    id          BIGINT          NOT NULL AUTO_INCREMENT,
    drop_id     BIGINT          NOT NULL,
    user_id     BIGINT          NOT NULL,
    sku_id      BIGINT          NOT NULL,
    accepted_at DATETIME(3)     NOT NULL COMMENT '受理时间：BROKER_CONFIRM、REDIS_STREAM 取 Redis 的 TIME，SYNC_DB 取应用的 Clock',
    created_at  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '落库时间',
    PRIMARY KEY (id),
    -- 一场发售一人只能登记一次；Redis 去重丢了位，这里是最终兜底
    UNIQUE KEY uk_registration_drop_user (drop_id, user_id),
    KEY idx_registration_drop_sku (drop_id, sku_id),
    -- 「我的登记」列表：WHERE user_id = ? AND drop_id IN (...) ORDER BY created_at DESC, id DESC（迁移 0001-walkfix）
    KEY idx_registration_user (user_id, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '登记';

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
    CONSTRAINT chk_exclusion_reason CHECK (reason_code IN ('MULTI_ACCOUNT','RATE_ABUSE','MANUAL','SCALPER_LEAD'))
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

CREATE TABLE IF NOT EXISTS fd_ai_call (
    id BIGINT NOT NULL AUTO_INCREMENT,
    call_key VARCHAR(128) COLLATE utf8mb4_0900_bin NOT NULL,
    feature VARCHAR(32) NOT NULL,
    ref_type VARCHAR(32) NOT NULL,
    ref_key VARCHAR(64) NOT NULL,
    eval_run_id VARCHAR(64),
    provider VARCHAR(32) NOT NULL,
    model VARCHAR(64) NOT NULL,
    prompt_id VARCHAR(64) NOT NULL,
    prompt_version VARCHAR(32) NOT NULL,
    prompt_sha256 CHAR(64) NOT NULL,
    input_sha256 CHAR(64) NOT NULL,
    status VARCHAR(24) NOT NULL,
    error_code VARCHAR(64),
    attempts INT NOT NULL DEFAULT 0,
    output_summary JSON,
    uncached_input_tokens INT,
    cache_read_tokens INT,
    cache_write_tokens INT,
    output_tokens INT,
    cost_micro_yuan BIGINT,
    cost_estimated BOOLEAN NOT NULL DEFAULT FALSE,
    latency_ms INT,
    started_at DATETIME(3) NOT NULL,
    finished_at DATETIME(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_ai_call_key (call_key),
    KEY idx_ai_call_feature (feature, started_at),
    KEY idx_ai_call_ref (ref_type, ref_key),
    KEY idx_ai_call_status (status, started_at),
    KEY idx_ai_call_eval (eval_run_id),
    CONSTRAINT chk_ai_call_feature CHECK (feature IN ('ANNOUNCEMENT_CHECK','POST_MODERATION','CS_AGENT')),
    CONSTRAINT chk_ai_call_status CHECK (status IN ('PENDING','OK','TIMEOUT','ERROR','PARSE_FAILED','CIRCUIT_OPEN',
        'CONCURRENCY_LIMITED','BUDGET_EXCEEDED','DISABLED','ABANDONED')),
    CONSTRAINT chk_ai_call_pending CHECK ((status = 'PENDING') = (finished_at IS NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS fd_ai_budget (
    feature VARCHAR(32) NOT NULL,
    day DATE NOT NULL,
    calls_used INT NOT NULL DEFAULT 0 CHECK (calls_used >= 0),
    cost_micro_yuan BIGINT NOT NULL DEFAULT 0 CHECK (cost_micro_yuan >= 0),
    updated_at DATETIME(3) NOT NULL,
    PRIMARY KEY (feature, day),
    CONSTRAINT chk_ai_budget_feature CHECK (feature IN ('ANNOUNCEMENT_CHECK','POST_MODERATION','CS_AGENT'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS fd_post (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    drop_id BIGINT NOT NULL,
    parent_id BIGINT NULL,
    kind VARCHAR(8) NOT NULL CHECK (kind IN ('POST','COMMENT')),
    author_id BIGINT NOT NULL,
    content VARCHAR(500) NOT NULL,
    content_sha256 CHAR(64) NOT NULL,
    client_request_id CHAR(36) NOT NULL,
    publish_policy VARCHAR(8) NOT NULL CHECK (publish_policy IN ('PRE','POST')),
    policy_reason VARCHAR(24) NULL,
    status VARCHAR(16) NOT NULL CHECK (status IN ('QUEUED_HIDDEN','QUEUED_VISIBLE','IN_REVIEW','VISIBLE','REMOVED')),
    rule_version VARCHAR(16) NOT NULL,
    rule_verdict VARCHAR(8) NOT NULL CHECK (rule_verdict IN ('PASS','SUSPECT','BLOCK')),
    rule_hits VARCHAR(255) NOT NULL DEFAULT '',
    model_attempt INT NOT NULL DEFAULT 0,
    model_claimed_at DATETIME(3) NULL,
    model_status VARCHAR(24) NULL,
    model_verdict VARCHAR(8) NULL CHECK (model_verdict IN ('SCALPER','NORMAL','UNSURE')),
    model_labels VARCHAR(255) NULL,
    ai_call_id BIGINT NULL,
    prompt_version VARCHAR(32) NULL,
    keyword_hit BOOLEAN NULL,
    auto_outcome VARCHAR(8) NULL CHECK (auto_outcome IN ('BLOCK','REVIEW','PASS')),
    auto_stage VARCHAR(8) NULL CHECK (auto_stage IN ('RULE','MODEL','KEYWORD')),
    auto_at DATETIME(3) NULL,
    final_verdict VARCHAR(8) NULL CHECK (final_verdict IN ('SCALPER','NORMAL')),
    decided_by VARCHAR(8) NULL CHECK (decided_by IN ('RULE','MODEL','KEYWORD','HUMAN')),
    decided_at DATETIME(3) NULL,
    next_dispatch_at DATETIME(3) NULL,
    dispatch_count INT NOT NULL DEFAULT 0,
    last_dispatched_at DATETIME(3) NULL,
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    UNIQUE KEY uk_post_client (author_id, client_request_id),
    KEY idx_post_feed (drop_id, kind, status, id),
    KEY idx_post_parent (parent_id, status, id),
    KEY idx_post_author (author_id, created_at),
    KEY idx_post_dispatch (next_dispatch_at),
    KEY idx_post_status (status, created_at),
    KEY idx_post_created (created_at),
    CONSTRAINT chk_post_kind_parent CHECK ((kind = 'POST' AND parent_id IS NULL) OR (kind = 'COMMENT' AND parent_id IS NOT NULL)),
    CONSTRAINT chk_post_final CHECK ((status IN ('VISIBLE','REMOVED')) = (final_verdict IS NOT NULL AND decided_by IS NOT NULL AND decided_at IS NOT NULL)),
    CONSTRAINT chk_post_auto CHECK ((auto_outcome IS NULL) = (auto_stage IS NULL) AND (auto_outcome IS NULL) = (auto_at IS NULL)),
    CONSTRAINT chk_post_dispatch CHECK (next_dispatch_at IS NULL OR status IN ('QUEUED_HIDDEN','QUEUED_VISIBLE'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS fd_post_review (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    post_id BIGINT NOT NULL,
    post_created_at DATETIME(3) NOT NULL,
    reason VARCHAR(16) NOT NULL CHECK (reason IN ('MODEL_UNSURE','KEYWORD_HIT','DIRECT','REJUDGE')),
    status VARCHAR(8) NOT NULL CHECK (status IN ('OPEN','DONE')),
    open_post_id BIGINT GENERATED ALWAYS AS (CASE WHEN status = 'OPEN' THEN post_id END) STORED,
    from_status VARCHAR(16) NOT NULL,
    candidate_user_ids JSON NULL,
    decision VARCHAR(8) NULL CHECK (decision IN ('SCALPER','NORMAL')),
    labels VARCHAR(255) NULL,
    reviewer_id BIGINT NULL,
    created_at DATETIME(3) NOT NULL,
    decided_at DATETIME(3) NULL,
    UNIQUE KEY uk_review_open (open_post_id),
    KEY idx_review_status (status, post_created_at),
    KEY idx_review_post (post_id, id),
    KEY idx_review_decided (decided_at),
    CONSTRAINT chk_review_done CHECK ((status = 'DONE') = (decision IS NOT NULL AND reviewer_id IS NOT NULL AND decided_at IS NOT NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS fd_scalper_link (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    post_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    `signal` VARCHAR(8) NOT NULL CHECK (`signal` IN ('AUTHOR','PHONE')),
    phone_masked CHAR(11) NULL,
    post_created_at DATETIME(3) NOT NULL,
    created_at DATETIME(3) NOT NULL,
    UNIQUE KEY uk_link (post_id, user_id, `signal`),
    KEY idx_link_user (user_id, post_created_at),
    KEY idx_link_post_time (post_created_at),
    CONSTRAINT chk_link_phone CHECK ((`signal` = 'PHONE') = (phone_masked IS NOT NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS fd_scalper_lead (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    drop_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    status VARCHAR(12) NOT NULL CHECK (status IN ('PENDING','EXCLUDED','DISMISSED','WITHDRAWN','LATE')),
    evidence_link_id BIGINT NOT NULL,
    reviewed_link_id BIGINT NULL,
    exclusion_reason VARCHAR(32) NULL,
    reviewer_id BIGINT NULL,
    note VARCHAR(255) NULL,
    decided_at DATETIME(3) NULL,
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    UNIQUE KEY uk_lead (drop_id, user_id),
    KEY idx_lead_status (drop_id, status),
    CONSTRAINT chk_lead_decided CHECK (status NOT IN ('EXCLUDED','DISMISSED') OR (reviewer_id IS NOT NULL AND reviewed_link_id IS NOT NULL AND decided_at IS NOT NULL)),
    CONSTRAINT chk_lead_exclusion CHECK ((status = 'EXCLUDED') = (exclusion_reason IS NOT NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS fd_draw_cancellation (
    drop_id     BIGINT      NOT NULL,
    record_json TEXT        NOT NULL COMMENT '取消记录的规范 JSON 原文；公示日志里这场 round_no = -1 那一行的 draw_json_sha256 是它的 SHA-256',
    created_at  DATETIME(3) NOT NULL COMMENT '等于记录里的 cancelledAt',
    PRIMARY KEY (drop_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '名单承诺以后取消的发售：取消记录原文';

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

CREATE TABLE IF NOT EXISTS fd_fcfs_sale (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, drop_id BIGINT NOT NULL,
    opens_at DATETIME(3) NOT NULL, closes_at DATETIME(3) NOT NULL,
    stock_buckets INT NOT NULL, pool_percent INT NOT NULL, status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    active_drop_id BIGINT GENERATED ALWAYS AS (IF(status='ACTIVE',drop_id,NULL)) STORED,
    warmed_at DATETIME(3), cancelled_at DATETIME(3), settled_at DATETIME(3), created_by BIGINT NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3), updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_fcfs_sale_active(active_drop_id), INDEX idx_fcfs_sale_drop(drop_id,id),
    INDEX idx_fcfs_sale_status(status,closes_at), CHECK(opens_at < closes_at),
    CHECK(stock_buckets BETWEEN 1 AND 32), CHECK(pool_percent BETWEEN 0 AND 50),
    CHECK(status IN ('ACTIVE','SETTLED')), CHECK((status='SETTLED')=(settled_at IS NOT NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS fd_fcfs_sale_sku (
    sale_id BIGINT NOT NULL, sku_id BIGINT NOT NULL, restock_qty INT NOT NULL,
    quantity BIGINT NOT NULL, sold BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY(sale_id,sku_id), CHECK(restock_qty>=0), CHECK(quantity>=restock_qty),
    CHECK(sold BETWEEN 0 AND quantity)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS fd_stock_bucket (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, sale_id BIGINT NOT NULL, sku_id BIGINT NOT NULL,
    stock_bucket VARCHAR(8) NOT NULL, initial_stock BIGINT NOT NULL, CHECK(initial_stock>=0),
    UNIQUE KEY uk_stock_bucket(sale_id,sku_id,stock_bucket),
    CHECK(stock_bucket='pool' OR stock_bucket REGEXP '^[0-9]{1,2}$')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS fd_stock_transfer (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, transfer_no VARCHAR(64) NOT NULL,
    sale_id BIGINT NOT NULL, sku_id BIGINT NOT NULL, from_bucket VARCHAR(8) NOT NULL, to_bucket VARCHAR(8) NOT NULL,
    requested INT NOT NULL, taken INT, status VARCHAR(16) NOT NULL DEFAULT 'STARTED',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3), updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_stock_transfer_no(transfer_no), INDEX idx_stock_transfer_status(status,created_at),
    INDEX idx_stock_transfer_sale(sale_id,id), CHECK(requested>0), CHECK(taken IS NULL OR taken>=0),
    CHECK(status IN ('STARTED','DONE')), CHECK((status='DONE')=(taken IS NOT NULL)), CHECK(from_bucket<>to_bucket)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS fd_fcfs_purchase (
    order_id BIGINT PRIMARY KEY, order_no VARCHAR(32) NOT NULL, sale_id BIGINT NOT NULL, drop_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL, sku_id BIGINT NOT NULL, stock_bucket VARCHAR(8) NOT NULL,
    accepted_at DATETIME(3) NOT NULL, created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_fcfs_purchase_no(order_no), INDEX idx_fcfs_purchase_sale(sale_id), INDEX idx_fcfs_purchase_user(drop_id,user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS fd_fcfs_return (
    order_id BIGINT PRIMARY KEY, sale_id BIGINT NOT NULL, status VARCHAR(16) NOT NULL DEFAULT 'NEW',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3), finished_at DATETIME(3), INDEX idx_fcfs_return_status(status,created_at),
    INDEX idx_fcfs_return_sale(sale_id,status), CHECK(status IN ('NEW','COUNTED','DONE','SKIPPED')),
    CHECK((status IN ('NEW','COUNTED'))=(finished_at IS NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS fd_fcfs_compensation (
    order_no VARCHAR(32) NOT NULL, sale_id BIGINT NOT NULL, drop_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL, sku_id BIGINT NOT NULL, stock_bucket VARCHAR(8) NOT NULL,
    accepted_at DATETIME(3) NOT NULL, status ENUM('PENDING','DONE') NOT NULL DEFAULT 'DONE', created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3), PRIMARY KEY(order_no), INDEX idx_fcfs_compensation_sale(sale_id), INDEX idx_fcfs_compensation_user(user_id,drop_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS fd_fcfs_rejection (
    order_no VARCHAR(32) NOT NULL, sale_id BIGINT NOT NULL, drop_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL, sku_id BIGINT NOT NULL, stock_bucket VARCHAR(8) NOT NULL,
    accepted_at DATETIME(3) NOT NULL, created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3), reason VARCHAR(24) NOT NULL, PRIMARY KEY(order_no), INDEX idx_fcfs_rejection_sale(sale_id),
    INDEX idx_fcfs_rejection_user(user_id,drop_id), CHECK(reason IN ('OVERSOLD','HAS_ORDER','RESERVATION_LOST'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS fd_reconcile_run (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, kind VARCHAR(32) NOT NULL, scope_key VARCHAR(128) NOT NULL,
    expected BIGINT NOT NULL, actual BIGINT NOT NULL, diff BIGINT NOT NULL, action VARCHAR(32) NOT NULL,
    detail JSON, manual_reason VARCHAR(32) GENERATED ALWAYS AS
        (IF(action='MANUAL',JSON_UNQUOTE(JSON_EXTRACT(detail,'$.reason')),NULL)) STORED,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3), INDEX idx_reconcile(kind,scope_key,created_at), UNIQUE KEY uk_reconcile_reason(kind,scope_key,manual_reason)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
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
