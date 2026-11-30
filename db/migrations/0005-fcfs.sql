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

-- 旧版已向用户公布的补偿仍是终态，新意图由应用显式写 PENDING。
CALL fd_mig_add_column('fd_fcfs_compensation','status',"ENUM('PENDING','DONE') NOT NULL DEFAULT 'DONE' AFTER accepted_at");
