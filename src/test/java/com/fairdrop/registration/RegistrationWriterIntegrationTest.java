package com.fairdrop.registration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import com.fairdrop.support.IntegrationTestBase;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** 批量写库：重复按已存在处理、坏行单独挑出来。直接调 Mapper 和 Writer，不经过消息队列。 */
class RegistrationWriterIntegrationTest extends IntegrationTestBase {

    @Autowired
    private RegistrationMapper mapper;
    @Autowired
    private RegistrationWriter writer;
    @Autowired
    private Clock clock;

    @Test
    void duplicatesInsideTheBatchAndAgainstTheTable_areAbsorbedByOneStatement() {
        long dropId = randomDropId();
        LocalDateTime first = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MILLIS).minusMinutes(1);
        LocalDateTime later = first.plusSeconds(30);
        mapper.insertIgnoringDuplicates(List.of(Registration.of(dropId, 1, 10, first)));

        // 同一个人在库里已有（用户 1），同一批里出现两次（用户 2）：重发时就会这样
        List<Registration> batch = List.of(
                Registration.of(dropId, 1, 10, later),
                Registration.of(dropId, 2, 10, later),
                Registration.of(dropId, 2, 10, later.plusSeconds(1)),
                Registration.of(dropId, 3, 11, later));
        // 一条语句就要成功，不能靠逐条写兜底（UPDATE 子句写成 id = id 时这里会报自增冲突）
        assertThatCode(() -> mapper.insertIgnoringDuplicates(batch)).doesNotThrowAnyException();

        assertThat(mapper.countByDrop(dropId)).isEqualTo(3);
        // 已存在的保持原样：受理时间还是第一次那条的
        assertThat(mapper.findOne(dropId, 1).getAcceptedAt()).isEqualTo(first);
        assertThat(mapper.findOne(dropId, 2).getAcceptedAt()).isEqualTo(later);
    }

    @Test
    void badRow_isIsolated_goodRowsAreStillWritten() throws Exception {
        long dropId = randomDropId();
        LocalDateTime now = LocalDateTime.now(clock);
        Registration bad = Registration.of(dropId, 2, 10, now);
        bad.setSkuId(null); // sku_id NOT NULL：整批 INSERT 会失败

        RegistrationWriter.Outcome outcome = writer.write(List.of(
                Registration.of(dropId, 1, 10, now), bad, Registration.of(dropId, 3, 10, now)), () -> true);

        assertThat(outcome.failed().stream().boxed().toList()).containsExactly(1);
        assertThat(outcome.lastError()).contains("sku_id");
        assertThat(mapper.countByDrop(dropId)).isEqualTo(2);
    }

    /** 不建发售也能写登记（没有外键）；用一个大的随机 id，不和别的测试的发售撞。 */
    private static long randomDropId() {
        return 1_000_000_000L + ThreadLocalRandom.current().nextLong(1_000_000_000L);
    }
}
