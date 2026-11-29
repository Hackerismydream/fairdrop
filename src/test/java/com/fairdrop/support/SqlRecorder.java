package com.fairdrop.support;

import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import org.apache.ibatis.executor.statement.StatementHandler;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Signature;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * 记下当前线程经 MyBatis 发出去的 SQL，测试用来数「一个接口发了几条 SQL」。
 * MyBatis-Plus 的自动配置会把容器里的 Interceptor 都装上。只记调用 {@link #record} 的那个线程：
 * MockMvc 的请求在测试线程上执行，后台的消费者、预热线程发的 SQL 不会混进来。
 */
@Component
@Profile("test")
@Intercepts(@Signature(type = StatementHandler.class, method = "prepare", args = {Connection.class, Integer.class}))
public class SqlRecorder implements Interceptor {

    private static final ThreadLocal<List<String>> CURRENT = new ThreadLocal<>();

    public record Recorded<T>(T result, List<String> sql) {
    }

    /** 执行 action，返回它的结果和这期间当前线程发出的 SQL（按发出顺序）。 */
    public static <T> Recorded<T> record(Supplier<T> action) {
        List<String> sql = new ArrayList<>();
        CURRENT.set(sql);
        try {
            return new Recorded<>(action.get(), List.copyOf(sql));
        } finally {
            CURRENT.remove();
        }
    }

    @Override
    public Object intercept(Invocation invocation) throws Throwable {
        List<String> sql = CURRENT.get();
        if (sql != null) {
            StatementHandler handler = (StatementHandler) invocation.getTarget();
            sql.add(handler.getBoundSql().getSql().replaceAll("\\s+", " ").trim());
        }
        return invocation.proceed();
    }
}
