-- 以 root 身份执行，早于 10-schema.sql。
-- fairdrop 库和 fairdrop 账号由镜像的 MYSQL_DATABASE / MYSQL_USER 创建，这里只补测试库。
-- 测试库的表由 mvn test 启动时自己建（先删后建），所以这里不建表。
CREATE DATABASE IF NOT EXISTS fairdrop_test DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
GRANT ALL PRIVILEGES ON fairdrop_test.* TO 'fairdrop'@'%';
