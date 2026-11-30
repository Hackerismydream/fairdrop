package com.fairdrop.common;

import static com.fairdrop.common.DependencyFailures.Dependency.MYSQL;
import static com.fairdrop.common.DependencyFailures.Dependency.REDIS;
import static org.assertj.core.api.Assertions.assertThat;

import io.lettuce.core.RedisBusyException;
import io.lettuce.core.RedisCommandExecutionException;
import io.lettuce.core.RedisCommandTimeoutException;
import io.lettuce.core.RedisConnectionException;
import io.lettuce.core.RedisLoadingException;
import io.lettuce.core.RedisReadOnlyException;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.sql.SQLTransientConnectionException;
import java.util.List;
import java.util.concurrent.TimeoutException;
import org.apache.ibatis.exceptions.PersistenceException;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.MyBatisSystemException;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.RedisSystemException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.transaction.CannotCreateTransactionException;

class DependencyFailuresTest {
    @Test
    void recognizesTranslatedRedisFailures() {
        for (Throwable cause : List.of(new QueryTimeoutException("query", new RedisCommandTimeoutException("command")),
                new QueryTimeoutException("query", new TimeoutException()),
                new RedisConnectionFailureException("connect"), new RedisConnectionException("connect"),
                new RedisReadOnlyException("readonly"), new RedisLoadingException("loading"),
                new RedisCommandExecutionException("ERR Error running script: READONLY You can't write against a read only replica."),
                new RedisCommandExecutionException("LOADING Redis is loading the dataset"))) {
            assertThat(DependencyFailures.classify(new RedisSystemException("redis", cause)))
                    .as("%s", cause).get().extracting(DependencyFailures.Match::dependency).isEqualTo(REDIS);
        }
    }

    @Test
    void recognizesMyBatisAndTransactionConnectionFailures() {
        var pool = new SQLTransientConnectionException("Connection is not available");
        var jdbc = new CannotGetJdbcConnectionException("jdbc", pool);
        var myBatis = new MyBatisSystemException("query", new PersistenceException(jdbc));
        assertThat(DependencyFailures.classify(myBatis)).contains(new DependencyFailures.Match(MYSQL, jdbc));
        assertThat(DependencyFailures.classify(new CannotCreateTransactionException("transaction", pool)))
                .contains(new DependencyFailures.Match(MYSQL, pool));
    }

    @Test
    void leavesOtherFailuresVisible() {
        for (Throwable error : List.of(new RedisBusyException("BUSY"), new TimeoutException(),
                new QueryTimeoutException("statement", new SQLTimeoutException()),
                new QueryTimeoutException("query", new RuntimeException(new TimeoutException())),
                new RedisCommandExecutionException("ERR user_script:1: READONLY in script"),
                new RedisCommandExecutionException("ERR user_script:1: LOADING"),
                new RedisCommandExecutionException("WRONGTYPE"), new CannotAcquireLockException("deadlock"),
                new DataIntegrityViolationException("integrity"), new IllegalStateException(),
                new UncategorizedSQLException("read only", "INSERT", new SQLException("read only")),
                new java.sql.SQLRecoverableException("link lost"))) {
            assertThat(DependencyFailures.classify(error)).as("%s", error).isEmpty();
        }
    }

    @Test
    void brokerWriteCanRetryMysqlFailuresThatStayVisibleToHttpCallers() {
        var operation = DependencyFailures.Operation.BACKGROUND_MYSQL_WRITE;
        for (SQLException sql : List.of(
                new SQLException("read only", "HY000", 1290),
                new SQLException("read only transaction", "25006"),
                new SQLTimeoutException("statement"),
                new SQLException("lost connection", "08S01"),
                new SQLException("lock wait timeout", "HY000", 1205))) {
            var error = new UncategorizedSQLException("write", "UPDATE", sql);
            assertThat(DependencyFailures.classify(error)).isEmpty();
            assertThat(DependencyFailures.classify(error, operation))
                    .contains(new DependencyFailures.Match(MYSQL, sql));
        }
        assertThat(DependencyFailures.classify(new SQLException("bad row", "23000", 1062), operation)).isEmpty();
        assertThat(DependencyFailures.classify(new RedisReadOnlyException("replica"), operation))
                .get().extracting(DependencyFailures.Match::dependency).isEqualTo(REDIS);
    }

    @Test
    void limitsClassificationToTenCauses() {
        Throwable cause = new RedisConnectionException("connect");
        for (int i = 1; i < 10; i++) {
            cause = new RuntimeException(cause);
        }
        assertThat(DependencyFailures.classify(cause)).isPresent();
        assertThat(DependencyFailures.classify(new RuntimeException(cause))).isEmpty();
    }

    @Test
    void diagnosticsKeepMatchedTypeRootAndFirstOuterBusinessFrameOnOneLine() {
        var root = new java.net.ConnectException("connection\nrefused");
        var cause = new RedisConnectionFailureException("connect", root);
        var outer = new RuntimeException(cause);
        outer.setStackTrace(new StackTraceElement[]{
                new StackTraceElement("com.fairdrop.common.Handler", "log", "Handler.java", 1),
                new StackTraceElement("com.fairdrop.auth.TokenStore", "findAndRefresh", "TokenStore.java", 9)});
        assertThat(DependencyFailures.describe(DependencyFailures.classify(outer).orElseThrow(), outer, "GET /api/users/me"))
                .startsWith("依赖暂时不可用 redis GET /api/users/me")
                .contains("recognized=RedisConnectionFailureException", "root=ConnectException: connection refused",
                        "at=com.fairdrop.auth.TokenStore.findAndRefresh:9").doesNotContain("\n");
    }
}
