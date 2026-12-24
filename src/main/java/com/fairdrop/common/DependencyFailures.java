package com.fairdrop.common;

import io.lettuce.core.RedisCommandExecutionException;
import io.lettuce.core.RedisCommandTimeoutException;
import io.lettuce.core.RedisConnectionException;
import io.lettuce.core.RedisLoadingException;
import io.lettuce.core.RedisReadOnlyException;
import jakarta.servlet.http.HttpServletRequest;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.sql.SQLTransientException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeoutException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.servlet.HandlerMapping;

/** 请求入口和主动降级的调用方共用的暂时故障分类。 */
public final class DependencyFailures {

    public enum Dependency { REDIS, MYSQL }
    public enum Operation { REQUEST, BACKGROUND_MYSQL_WRITE }
    public record Match(Dependency dependency, Throwable recognized) {}

    private DependencyFailures() {}

    public static Optional<Match> classify(Throwable error) {
        return classify(error, Operation.REQUEST);
    }

    /** 后台消息写库遇到只读或语句级暂时故障时可以退避并重投。 */
    public static Optional<Match> classify(Throwable error, Operation operation) {
        Throwable cause = error;
        for (int depth = 0; depth < 10 && cause != null; depth++, cause = cause.getCause()) {
            if (cause instanceof RedisCommandTimeoutException || cause instanceof RedisConnectionFailureException
                    || cause instanceof RedisConnectionException || cause instanceof RedisReadOnlyException
                    || cause instanceof RedisLoadingException
                    || (cause instanceof QueryTimeoutException && cause.getCause() instanceof TimeoutException)) {
                return Optional.of(new Match(Dependency.REDIS, cause));
            }
            if (cause instanceof RedisCommandExecutionException && cause.getMessage() != null
                    && (cause.getMessage().contains("READONLY You can't write") || cause.getMessage().startsWith("LOADING"))) {
                return Optional.of(new Match(Dependency.REDIS, cause));
            }
            if (cause instanceof CannotGetJdbcConnectionException || cause instanceof SQLTransientConnectionException
                    || (operation == Operation.BACKGROUND_MYSQL_WRITE && temporaryWriteFailure(cause))) {
                return Optional.of(new Match(Dependency.MYSQL, cause));
            }
        }
        return Optional.empty();
    }

    private static boolean temporaryWriteFailure(Throwable cause) {
        if (!(cause instanceof SQLException sql)) return false;
        String state = sql.getSQLState();
        return sql instanceof SQLTransientException
                || (state != null && (state.startsWith("08") || state.equals("25006")))
                || sql.getErrorCode() == 1290 || sql.getErrorCode() == 1836
                || sql.getErrorCode() == 1205 || sql.getErrorCode() == 1213;
    }

    /** 后台调用方可传队列或任务名，HTTP 入口传请求方法和路由模板。 */
    public static String describe(Match match, Throwable error, String operation) {
        String frame = "-";
        Throwable root = error;
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable t = error; t != null && visited.add(t); t = t.getCause()) {
            root = t;
            if (frame.equals("-")) {
                for (StackTraceElement at : t.getStackTrace()) {
                    String name = at.getClassName();
                    if (name.startsWith("com.fairdrop.") && !name.startsWith("com.fairdrop.common.")) {
                        frame = name + "." + at.getMethodName() + ":" + at.getLineNumber();
                        break;
                    }
                }
            }
        }
        return "依赖暂时不可用 " + match.dependency().name().toLowerCase(java.util.Locale.ROOT) + " " + operation
                + " recognized=" + match.recognized().getClass().getSimpleName()
                + " root=" + root.getClass().getSimpleName() + ": " + String.valueOf(root.getMessage()).replaceAll("\\R", " ")
                + " at=" + frame;
    }

    public static String requestOperation() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) {
            HttpServletRequest request = attrs.getRequest();
            Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
            return request.getMethod() + " " + (pattern == null ? "-" : pattern);
        }
        return "-";
    }
}
