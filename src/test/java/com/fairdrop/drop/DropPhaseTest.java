package com.fairdrop.drop;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

class DropPhaseTest {

    private static final LocalDateTime OPENS = LocalDateTime.of(2026, 12, 1, 10, 0);
    private static final LocalDateTime CLOSES = LocalDateTime.of(2026, 12, 1, 12, 0);

    @Test
    void publishedDrop_phaseFollowsServerTime() {
        Drop drop = drop(DropStatus.PUBLISHED);
        assertThat(drop.phaseAt(OPENS.minusNanos(1_000_000))).isEqualTo(DropPhase.UPCOMING);
        assertThat(drop.phaseAt(OPENS)).isEqualTo(DropPhase.OPEN);
        assertThat(drop.phaseAt(CLOSES.minusNanos(1_000_000))).isEqualTo(DropPhase.OPEN);
        // 截止时间不含：正好到点就已截止
        assertThat(drop.phaseAt(CLOSES)).isEqualTo(DropPhase.CLOSED);
    }

    @Test
    void nonPublishedDrop_ignoresTime() {
        LocalDateTime inWindow = OPENS.plusMinutes(30);
        assertThat(drop(DropStatus.DRAFT).phaseAt(inWindow)).isEqualTo(DropPhase.UNAVAILABLE);
        assertThat(drop(DropStatus.CANCELLED).phaseAt(inWindow)).isEqualTo(DropPhase.UNAVAILABLE);
        assertThat(drop(DropStatus.DRAWN).phaseAt(inWindow)).isEqualTo(DropPhase.CLOSED);
    }

    private static Drop drop(DropStatus status) {
        Drop d = new Drop();
        d.setStatus(status);
        d.setOpensAt(OPENS);
        d.setClosesAt(CLOSES);
        d.setDrawAt(CLOSES.plusHours(1));
        return d;
    }
}
