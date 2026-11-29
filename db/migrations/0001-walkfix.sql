-- walkfix：「我的登记」列表按用户查、按落库时间倒序翻页（GET /api/users/me/registrations）。
-- 加一个索引，不加列。schema.sql 里同一个索引排在 fd_registration 的最后，和 ALTER TABLE ADD INDEX 的结果一致。
CALL fd_mig_add_index('fd_registration', 'idx_registration_user', 'INDEX', 'user_id, created_at');

-- fd_registration.accepted_at 的列注释按确认模式分开写（原来写的是「受理时间（服务端时钟）」）。只改注释。
CALL fd_mig_set_column_comment('fd_registration', 'accepted_at', 'DATETIME(3) NOT NULL',
                               '受理时间：BROKER_CONFIRM、REDIS_STREAM 取 Redis 的 TIME，SYNC_DB 取应用的 Clock');
