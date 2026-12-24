-- 迁移用的辅助存储过程。MySQL 8.4 没有 ADD COLUMN IF NOT EXISTS / ADD INDEX IF NOT EXISTS，
-- 这几个过程先查 information_schema，没有才改，所以每个迁移文件都能重复执行。
-- 表不存在时什么都不做：这样的库（比如还没启动过应用的 fairdrop_bench）由 schema.sql 直接建成最终形态。
--
-- 建在被迁移的那个库里（db/migrate.sh 对每个库都执行一遍本文件），名字都以 fd_mig_ 开头。
--   CALL fd_mig_add_column('表', '列', '列定义，比如 BIGINT NULL COMMENT ''...'' AFTER sku_id');
--   CALL fd_mig_add_index('表', '索引名', 'INDEX' 或 'UNIQUE INDEX', '列，比如 user_id, created_at');
--   CALL fd_mig_drop_index('表', '索引名');
--   CALL fd_mig_add_check('表', '约束名', '表达式');      -- 同名约束已经在就不动；要改表达式，先 drop 再 add
--   CALL fd_mig_drop_check('表', '约束名');
--   CALL fd_mig_set_column_comment('表', '列', '不含 COMMENT 的列定义，比如 DATETIME(3) NOT NULL', '注释');
--       列注释和给的不一样（按字节比）才执行 MODIFY COLUMN，列定义要和 schema.sql 里的一致，位置不变

DROP PROCEDURE IF EXISTS fd_mig_exec;
DROP PROCEDURE IF EXISTS fd_mig_add_column;
DROP PROCEDURE IF EXISTS fd_mig_add_index;
DROP PROCEDURE IF EXISTS fd_mig_drop_index;
DROP PROCEDURE IF EXISTS fd_mig_add_check;
DROP PROCEDURE IF EXISTS fd_mig_drop_check;
DROP PROCEDURE IF EXISTS fd_mig_set_column_comment;

DELIMITER //

CREATE PROCEDURE fd_mig_exec(IN p_sql TEXT)
BEGIN
    SET @fd_mig_sql = p_sql;
    PREPARE fd_mig_stmt FROM @fd_mig_sql;
    EXECUTE fd_mig_stmt;
    DEALLOCATE PREPARE fd_mig_stmt;
END//

CREATE PROCEDURE fd_mig_add_column(IN p_table VARCHAR(64), IN p_column VARCHAR(64), IN p_definition TEXT)
BEGIN
    IF EXISTS (SELECT 1 FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = p_table)
       AND NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS
                       WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = p_table AND COLUMN_NAME = p_column) THEN
        CALL fd_mig_exec(CONCAT('ALTER TABLE `', p_table, '` ADD COLUMN `', p_column, '` ', p_definition));
    END IF;
END//

CREATE PROCEDURE fd_mig_add_index(IN p_table VARCHAR(64), IN p_index VARCHAR(64), IN p_kind VARCHAR(16),
                                  IN p_columns TEXT)
BEGIN
    IF p_kind NOT IN ('INDEX', 'UNIQUE INDEX') THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'fd_mig_add_index: p_kind 只能是 INDEX 或 UNIQUE INDEX';
    END IF;
    IF EXISTS (SELECT 1 FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = p_table)
       AND NOT EXISTS (SELECT 1 FROM information_schema.STATISTICS
                       WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = p_table AND INDEX_NAME = p_index) THEN
        CALL fd_mig_exec(CONCAT('ALTER TABLE `', p_table, '` ADD ', p_kind, ' `', p_index, '` (', p_columns, ')'));
    END IF;
END//

CREATE PROCEDURE fd_mig_drop_index(IN p_table VARCHAR(64), IN p_index VARCHAR(64))
BEGIN
    IF EXISTS (SELECT 1 FROM information_schema.STATISTICS
               WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = p_table AND INDEX_NAME = p_index) THEN
        CALL fd_mig_exec(CONCAT('ALTER TABLE `', p_table, '` DROP INDEX `', p_index, '`'));
    END IF;
END//

CREATE PROCEDURE fd_mig_add_check(IN p_table VARCHAR(64), IN p_name VARCHAR(64), IN p_expression TEXT)
BEGIN
    IF EXISTS (SELECT 1 FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = p_table)
       AND NOT EXISTS (SELECT 1 FROM information_schema.TABLE_CONSTRAINTS
                       WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = p_table AND CONSTRAINT_NAME = p_name
                         AND CONSTRAINT_TYPE = 'CHECK') THEN
        CALL fd_mig_exec(CONCAT('ALTER TABLE `', p_table, '` ADD CONSTRAINT `', p_name, '` CHECK (', p_expression, ')'));
    END IF;
END//

CREATE PROCEDURE fd_mig_drop_check(IN p_table VARCHAR(64), IN p_name VARCHAR(64))
BEGIN
    IF EXISTS (SELECT 1 FROM information_schema.TABLE_CONSTRAINTS
               WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = p_table AND CONSTRAINT_NAME = p_name
                 AND CONSTRAINT_TYPE = 'CHECK') THEN
        CALL fd_mig_exec(CONCAT('ALTER TABLE `', p_table, '` DROP CHECK `', p_name, '`'));
    END IF;
END//

CREATE PROCEDURE fd_mig_set_column_comment(IN p_table VARCHAR(64), IN p_column VARCHAR(64), IN p_definition TEXT,
                                           IN p_comment TEXT)
BEGIN
    IF EXISTS (SELECT 1 FROM information_schema.COLUMNS
               WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = p_table AND COLUMN_NAME = p_column
                 AND CAST(COLUMN_COMMENT AS BINARY) <> CAST(p_comment AS BINARY)) THEN
        CALL fd_mig_exec(CONCAT('ALTER TABLE `', p_table, '` MODIFY COLUMN `', p_column, '` ', p_definition,
                                ' COMMENT ', QUOTE(p_comment)));
    END IF;
END//

DELIMITER ;
