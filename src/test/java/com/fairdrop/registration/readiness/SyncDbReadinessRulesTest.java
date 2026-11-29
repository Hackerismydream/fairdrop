package com.fairdrop.registration.readiness;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** SYNC_DB 的开抽条件：截止和静置期按应用的 Clock 判，队列和 Stream 照样要排空。 */
class SyncDbReadinessRulesTest {

    private static final long CLOSES = 1_000_000L;
    private static final long SETTLE = 15_000L;
    private static final QueueDepth EMPTY_MAIN = new QueueDepth("main", 0, 0, 1, null);
    private static final QueueDepth EMPTY_DLQ = new QueueDepth("dlq", 0, 0, 0, null);
    private static final StreamBacklog EMPTY_STREAM = new StreamBacklog("s", "g", 0, 0, 0, 0, null);

    @Test
    void beforeDeadline_byTheAppClock_isNotReady() {
        DrawReadinessRules.Verdict v = DrawReadinessRules.evaluateSyncDb(CLOSES - 1, CLOSES, SETTLE,
                EMPTY_MAIN, EMPTY_DLQ, EMPTY_STREAM);
        assertThat(v.ready()).isFalse();
        assertThat(v.deadlinePassed()).isFalse();
        assertThat(v.reasons()).singleElement().asString().contains("还没到截止时间").contains("按应用时钟");
    }

    @Test
    void withinSettle_waitsForInsertsStillInFlight_notForConfirms() {
        DrawReadinessRules.Verdict v = DrawReadinessRules.evaluateSyncDb(CLOSES, CLOSES, SETTLE,
                EMPTY_MAIN, EMPTY_DLQ, EMPTY_STREAM);
        assertThat(v.deadlinePassed()).isTrue();
        assertThat(v.settled()).isFalse();
        assertThat(v.ready()).isFalse();
        assertThat(v.reasons()).singleElement().asString().contains("静置期").contains("还没提交完")
                .doesNotContain("确认");
    }

    @Test
    void settledWithEmptyChannels_isReady() {
        DrawReadinessRules.Verdict v = DrawReadinessRules.evaluateSyncDb(CLOSES + SETTLE, CLOSES, SETTLE,
                EMPTY_MAIN, EMPTY_DLQ, EMPTY_STREAM);
        assertThat(v.ready()).isTrue();
        assertThat(v.reasons()).isEmpty();
    }

    @Test
    void leftoversFromAnotherMode_stillBlockTheDraw() {
        long now = CLOSES + SETTLE;
        assertThat(DrawReadinessRules.evaluateSyncDb(now, CLOSES, SETTLE,
                new QueueDepth("main", 3, 0, 1, null), EMPTY_DLQ, EMPTY_STREAM).ready()).isFalse();
        assertThat(DrawReadinessRules.evaluateSyncDb(now, CLOSES, SETTLE,
                EMPTY_MAIN, EMPTY_DLQ, new StreamBacklog("s", "g", 2, 2, 0, 0, null)).ready()).isFalse();
        assertThat(DrawReadinessRules.evaluateSyncDb(now, CLOSES, SETTLE,
                QueueDepth.failed("main", "管理 API 不可用"), EMPTY_DLQ, EMPTY_STREAM).reasons())
                .singleElement().asString().contains("管理 API 不可用");
    }
}
