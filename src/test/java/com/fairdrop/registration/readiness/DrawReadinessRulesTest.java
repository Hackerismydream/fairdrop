package com.fairdrop.registration.readiness;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

class DrawReadinessRulesTest {

    private static final long CLOSES = 1_000_000L;
    private static final long SETTLE = 15_000L;
    private static final QueueDepth EMPTY_MAIN = new QueueDepth("main", 0, 0, 1, null);
    private static final QueueDepth EMPTY_DLQ = new QueueDepth("dlq", 0, 0, 0, null);
    private static final StreamBacklog EMPTY_STREAM = new StreamBacklog("s", "g", 0, 0, 0, 0, null);

    @Test
    void allDrainedAndSettled_isReady() {
        DrawReadinessRules.Verdict v = evaluate(CLOSES + SETTLE, EMPTY_MAIN, EMPTY_DLQ, EMPTY_STREAM);
        assertThat(v.ready()).isTrue();
        assertThat(v.deadlinePassed()).isTrue();
        assertThat(v.settled()).isTrue();
        assertThat(v.reasons()).isEmpty();
    }

    @Test
    void beforeDeadline_orWithinSettleWindow_isNotReady() {
        DrawReadinessRules.Verdict before = evaluate(CLOSES - 1, EMPTY_MAIN, EMPTY_DLQ, EMPTY_STREAM);
        assertThat(before.ready()).isFalse();
        assertThat(before.deadlinePassed()).isFalse();
        assertThat(before.reasons()).singleElement().asString().contains("还没到截止时间");

        // 截止时间不含：正好到点算已截止，但还在静置期里
        DrawReadinessRules.Verdict justClosed = evaluate(CLOSES, EMPTY_MAIN, EMPTY_DLQ, EMPTY_STREAM);
        assertThat(justClosed.deadlinePassed()).isTrue();
        assertThat(justClosed.settled()).isFalse();
        assertThat(justClosed.ready()).isFalse();
        assertThat(justClosed.reasons()).singleElement().asString().contains("静置期");
    }

    @Test
    void anyBacklogInAnyChannel_blocksTheDraw() {
        long now = CLOSES + SETTLE;
        Map<String, DrawReadinessRules.Verdict> cases = Map.of(
                "主队列 ready", evaluate(now, new QueueDepth("main", 3, 0, 1, null), EMPTY_DLQ, EMPTY_STREAM),
                "主队列 unacked", evaluate(now, new QueueDepth("main", 0, 500, 1, null), EMPTY_DLQ, EMPTY_STREAM),
                "死信队列", evaluate(now, EMPTY_MAIN, new QueueDepth("dlq", 1, 0, 0, null), EMPTY_STREAM),
                "Stream pending", evaluate(now, EMPTY_MAIN, EMPTY_DLQ, new StreamBacklog("s", "g", 2, 2, 0, 0, null)),
                "Stream 未投递", evaluate(now, EMPTY_MAIN, EMPTY_DLQ, new StreamBacklog("s", "g", 7, 0, 7, 0, null)),
                "Stream lag 未知", evaluate(now, EMPTY_MAIN, EMPTY_DLQ, new StreamBacklog("s", "g", 0, 0, -1, 0, null)),
                "Stream 死信", evaluate(now, EMPTY_MAIN, EMPTY_DLQ, new StreamBacklog("s", "g", 0, 0, 0, 4, null)));
        cases.forEach((name, v) -> {
            assertThat(v.ready()).as(name).isFalse();
            assertThat(v.reasons()).as(name).hasSize(1);
        });
    }

    @Test
    void unknownCounts_areTreatedAsNotDrained() {
        long now = CLOSES + SETTLE;
        DrawReadinessRules.Verdict v = evaluate(now, QueueDepth.failed("main", "管理 API 不可用"), EMPTY_DLQ,
                StreamBacklog.failed("s", "g", "读 Stream 信息失败"));
        assertThat(v.ready()).isFalse();
        assertThat(v.reasons()).hasSize(2);
        assertThat(String.join("\n", v.reasons())).contains("管理 API 不可用").contains("读 Stream 信息失败");
    }

    @Test
    void streamLag_fallsBackToIdComparison_whenRedisCannotComputeIt() {
        assertThat(StreamBacklogProbe.lag(Map.of("lag", 3L), "1-0", "4-0")).isEqualTo(3);
        java.util.HashMap<String, Object> nullLag = new java.util.HashMap<>();
        nullLag.put("lag", null);
        assertThat(StreamBacklogProbe.lag(nullLag, "4-0", "4-0")).isZero();
        assertThat(StreamBacklogProbe.lag(nullLag, "3-0", "4-0")).isEqualTo(-1);
    }

    @Test
    void remainingTime_isReadable() {
        assertThat(DrawReadinessRules.humanize(800)).isEqualTo("800 毫秒");
        assertThat(DrawReadinessRules.humanize(42_000)).isEqualTo("42 秒");
        assertThat(DrawReadinessRules.humanize(125_000)).isEqualTo("2 分 5 秒");
        assertThat(DrawReadinessRules.humanize(595_285_166)).isEqualTo("165 小时 21 分");
    }

    private static DrawReadinessRules.Verdict evaluate(long now, QueueDepth main, QueueDepth dlq, StreamBacklog s) {
        return DrawReadinessRules.evaluate(now, CLOSES, SETTLE, main, dlq, s);
    }
}
