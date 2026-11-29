-- walkfix：「我的登记」列表按用户查、按落库时间倒序翻页（GET /api/users/me/registrations）。
-- 只加一个索引，不加列。schema.sql 里同一个索引排在 fd_registration 的最后，和 ALTER TABLE ADD INDEX 的结果一致。
CALL fd_mig_add_index('fd_registration', 'idx_registration_user', 'INDEX', 'user_id, created_at');
