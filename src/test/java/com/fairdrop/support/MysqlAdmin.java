package com.fairdrop.support;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * 用 root 账号改 MySQL 的全局设置，模拟「整个库暂时写不进去」。账号密码是 docker-compose.yml 里的 dev 值。
 *
 * <p>改的是实例级别的设置：开发库 fairdrop 也会一起变成只读。测试里一定要在 finally 里改回来；
 * 每个测试上下文启动时 {@link RegistrationStateReset} 也会先改回可写，防止上一轮中途退出留下只读状态。
 */
public final class MysqlAdmin {

    private static final String URL = "jdbc:mysql://127.0.0.1:13306/?connectTimeout=3000";
    private static final String USER = "root";
    private static final String PASSWORD = "fairdrop-root";

    private MysqlAdmin() {
    }

    /**
     * read_only = ON 之后，没有 SUPER / CONNECTION_ADMIN 权限的账号（应用用的 fairdrop 就是）执行写语句时
     * 报 1290（ER_OPTION_PREVENTS_STATEMENT），读不受影响。主从切换后新主还没关掉只读，就是这个样子。
     */
    public static void setReadOnly(boolean readOnly) {
        execute("SET GLOBAL read_only = " + (readOnly ? "ON" : "OFF"));
    }

    private static void execute(String sql) {
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD);
             Statement st = c.createStatement()) {
            st.execute(sql);
        } catch (SQLException e) {
            throw new IllegalStateException("用 root 执行失败（docker compose 起了吗？）: " + sql, e);
        }
    }
}
