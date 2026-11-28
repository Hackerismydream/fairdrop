package com.fairdrop.registration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.SQLException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.jdbc.UncategorizedSQLException;

/**
 * 写库失败怎么分类：只有数据类错误会把某一行判成坏行（进死信），其他错误一律当成库暂时写不进去，退避重试。
 * Mapper 是假的，按顺序抛出指定的异常；退避间隔压到几毫秒。
 */
class RegistrationWriterTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 28, 20, 0);

    private final RegistrationMapper mapper = mock(RegistrationMapper.class);
    private final RegistrationWriter writer = new RegistrationWriter(mapper, properties());

    private final Registration r1 = Registration.of(1, 1, 10, NOW);
    private final Registration r2 = Registration.of(1, 2, 10, NOW);
    private final Registration r3 = Registration.of(1, 3, 10, NOW);
    private final List<Registration> batch = List.of(r1, r2, r3);

    @Test
    void databaseNotWritable_isRetriedUntilItRecovers_noRowIsPoisoned() throws Exception {
        when(mapper.insertIgnoringDuplicates(batch))
                .thenThrow(new CannotGetJdbcConnectionException("连接池满了"))
                .thenThrow(readOnly())
                .thenThrow(new QueryTimeoutException("超时"))
                .thenThrow(new CannotAcquireLockException("死锁"))
                .thenReturn(3);

        RegistrationWriter.Outcome outcome = writer.write(batch, () -> true);

        assertThat(outcome.allSucceeded()).isTrue();
        // 一直是整批重试，不拆开逐条写
        verify(mapper, times(5)).insertIgnoringDuplicates(batch);
        verify(mapper, times(5)).insertIgnoringDuplicates(anyList());
    }

    @Test
    void dataErrorInTheBatch_onlyTheBadRowIsPoisoned() throws Exception {
        when(mapper.insertIgnoringDuplicates(batch)).thenThrow(dataError());
        when(mapper.insertIgnoringDuplicates(List.of(r1))).thenReturn(1);
        when(mapper.insertIgnoringDuplicates(List.of(r2))).thenThrow(dataError());
        when(mapper.insertIgnoringDuplicates(List.of(r3))).thenReturn(1);

        RegistrationWriter.Outcome outcome = writer.write(batch, () -> true);

        assertThat(outcome.failed().stream().boxed().toList()).containsExactly(1);
        assertThat(outcome.lastError()).contains("Column 'sku_id' cannot be null");
    }

    @Test
    void databaseGoesDownWhileIsolating_thatRowIsRetried_notPoisoned() throws Exception {
        when(mapper.insertIgnoringDuplicates(batch)).thenThrow(dataError());
        when(mapper.insertIgnoringDuplicates(List.of(r1))).thenReturn(1);
        when(mapper.insertIgnoringDuplicates(List.of(r2)))
                .thenThrow(readOnly())
                .thenThrow(new CannotGetJdbcConnectionException("连不上"))
                .thenReturn(1);
        when(mapper.insertIgnoringDuplicates(List.of(r3))).thenThrow(dataError());

        RegistrationWriter.Outcome outcome = writer.write(batch, () -> true);

        assertThat(outcome.failed().stream().boxed().toList()).containsExactly(2);
        verify(mapper, times(3)).insertIgnoringDuplicates(List.of(r2));
    }

    @Test
    void everyRowFailsWithADataError_isNotTreatedAsBadData_keepsWaiting() {
        // 比如表上加了一个没有默认值的 NOT NULL 列：每一行都是数据类错误，但不是这几行数据的问题
        when(mapper.insertIgnoringDuplicates(argThat(rows -> rows != null && !rows.isEmpty())))
                .thenThrow(dataError());
        AtomicInteger checks = new AtomicInteger();

        assertThatThrownBy(() -> writer.write(batch, () -> checks.incrementAndGet() < 5))
                .isInstanceOf(RegistrationWriter.Abandoned.class);
        // 整批、逐条各试过不止一轮，始终没有返回「坏行」，直到调用方不等了
        verify(mapper, atLeast(2)).insertIgnoringDuplicates(batch);
        verify(mapper, atLeast(2)).insertIgnoringDuplicates(List.of(r1));
    }

    @Test
    void aSingleRowWithADataError_isPoisoned() throws Exception {
        when(mapper.insertIgnoringDuplicates(List.of(r1))).thenThrow(dataError());

        RegistrationWriter.Outcome outcome = writer.write(List.of(r1), () -> true);

        assertThat(outcome.failed().stream().boxed().toList()).containsExactly(0);
    }

    @Test
    void callerStopsWaiting_abandonsWithoutMarkingAnything() {
        when(mapper.insertIgnoringDuplicates(batch)).thenThrow(readOnly());

        assertThatThrownBy(() -> writer.write(batch, () -> false))
                .isInstanceOf(RegistrationWriter.Abandoned.class);
        verify(mapper, times(1)).insertIgnoringDuplicates(anyList());
    }

    /** MySQL 1290 的样子（真实的翻译结果见 ConsumerDatabaseOutageIntegrationTest）。 */
    private static UncategorizedSQLException readOnly() {
        return new UncategorizedSQLException("insert", "INSERT ...", new SQLException(
                "The MySQL server is running with the --read-only option so it cannot execute this statement",
                "HY000", 1290));
    }

    private static DataIntegrityViolationException dataError() {
        return new DataIntegrityViolationException("insert",
                new SQLException("Column 'sku_id' cannot be null", "23000", 1048));
    }

    private static RegistrationProperties properties() {
        RegistrationProperties.Consumer consumer = new RegistrationProperties.Consumer(true, 500,
                Duration.ofSeconds(1), Duration.ofMillis(100), 1, Duration.ofMillis(1), Duration.ofMillis(4));
        // 写库只用到 consumer 这一组设置
        return new RegistrationProperties(null, null, null, null, null, consumer, null, null, null, null);
    }
}
