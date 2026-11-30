package com.fairdrop.draw;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class DrawPropertiesTest {
    private DrawProperties withMargin(Duration margin) {
        return new DrawProperties("fixture", "s1", 100, 3, Duration.ofSeconds(5), margin, "fixed", Duration.ofSeconds(1));
    }

    @Test
    void freezeMarginIsIndependentOfCommitLead() {
        assertThat(withMargin(Duration.ofSeconds(120)).freezeMargin()).isEqualTo(Duration.ofMinutes(2));
        assertThat(withMargin(Duration.ofSeconds(5)).freezeMargin()).isEqualTo(Duration.ofSeconds(5));
        assertThatIllegalArgumentException().isThrownBy(() -> withMargin(Duration.ZERO));
        assertThatIllegalArgumentException().isThrownBy(() -> withMargin(Duration.ofMillis(-1)));
    }
}
