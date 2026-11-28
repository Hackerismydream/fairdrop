package com.fairdrop.registration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.fairdrop.support.MysqlAdmin;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;

/**
 * 数据库整体写不进去（这里用 MySQL 全局 read_only 模拟主从切换后新主还没关只读）时，消费端的表现：
 * broker 已经确认、用户已经看到「登记成功」的登记，留在主队列里等库恢复，不进死信。
 */
class ConsumerDatabaseOutageIntegrationTest extends RegistrationTestBase {

    @Test
    void readOnlyDatabase_confirmedRegistrationsWaitInTheMainQueue_notTheDeadLetterQueue_thenLand() {
        TestDrop drop = openDrop();
        List<TestUser> users = verifiedUsers(5);
        String dlq = properties.rabbit().deadLetterQueue();
        long deadBefore = liveReady(dlq);

        MysqlAdmin.setReadOnly(true);
        try {
            for (TestUser u : users) {
                Response r = register(u, drop);
                assertThat(r.status()).as("%s", r).isEqualTo(200);
                assertThat(r.text("status")).isEqualTo("REGISTERED");
            }
            // 改之前：整批重试 3 次（200ms、400ms）再逐条写，不到 1 秒全部进死信。这里多等一会儿
            sleep(3000);
            assertThat(liveReady(dlq) - deadBefore).as("死信队列").isZero();
            assertThat(dbCount(drop)).isZero();
        } finally {
            MysqlAdmin.setReadOnly(false);
        }

        // 库恢复后自己写进去，不用人工处理
        awaitDbCount(drop, users.size());
        awaitMainQueueEmpty();
        assertThat(dbCount(drop)).isEqualTo(users.size());
        assertThat(liveReady(dlq) - deadBefore).as("死信队列").isZero();
    }

    /**
     * 1290 被翻译成什么异常，决定了它算不算「这一行的数据有问题」。它必须不是数据类错误。
     * 本机实测（MySQL 8.4.13、spring-jdbc 6.2.19）翻译成的是 UncategorizedSQLException：既不是 TransientDataAccessException，
     * 也不是 DataAccessResourceFailureException。所以写库时不能只把这几种「列出来的」当成系统性错误，见 RegistrationWriter。
     */
    @Test
    void readOnlyError_isNotADataIntegrityViolation() {
        MysqlAdmin.setReadOnly(true);
        DataAccessException e;
        try {
            e = catchThrowableOfType(DataAccessException.class, () -> registrationMapper.insertIgnoringDuplicates(
                    List.of(Registration.of(2_000_000_001L, 1, 1, LocalDateTime.now(clock)))));
        } finally {
            MysqlAdmin.setReadOnly(false);
        }
        assertThat(e).isNotNull();
        assertThat(e).isNotInstanceOf(DataIntegrityViolationException.class);
        assertThat(e.getMostSpecificCause().getMessage()).contains("read-only");
    }
}
