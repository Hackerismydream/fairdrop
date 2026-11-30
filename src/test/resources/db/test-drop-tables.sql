-- 只在 fairdrop_test 库上执行（见 application-test.yml），先于 schema.sql。
DROP TABLE IF EXISTS fd_ai_budget;
DROP TABLE IF EXISTS fd_ai_call;
DROP TABLE IF EXISTS fd_registration;
DROP TABLE IF EXISTS fd_drop_sku;
DROP TABLE IF EXISTS fd_drop;
DROP TABLE IF EXISTS fd_store;
DROP TABLE IF EXISTS fd_user;
