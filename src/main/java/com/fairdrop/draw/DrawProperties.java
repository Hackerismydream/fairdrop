package com.fairdrop.draw;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

@Validated
@ConfigurationProperties("fairdrop.draw")
public record DrawProperties(
        @NotBlank String entryPepper,
        @NotBlank String fixedSeed,
        long genesis,
        @Positive int period,
        Duration commitLead,
        Duration freezeMargin,
        String beacon,
        Duration cancelGuard) {
    public DrawProperties {
        if (commitLead == null || commitLead.toMillis() <= 0) {
            throw new IllegalArgumentException("抽签承诺提前量至少为 1 毫秒");
        }
        if (!"fixed".equals(beacon) && !"drand".equals(beacon)) {
            throw new IllegalArgumentException("信标必须是 fixed 或 drand");
        }
        if (cancelGuard == null || cancelGuard.isZero() || cancelGuard.isNegative() || cancelGuard.compareTo(commitLead) >= 0) {
            throw new IllegalArgumentException("取消余量必须大于零，且必须小于承诺提前量");
        }
        if (freezeMargin == null || freezeMargin.toMillis() <= 0
                || freezeMargin.compareTo(commitLead) >= 0) {
            throw new IllegalArgumentException("自动冻结余量至少为 1 毫秒，且必须小于承诺提前量");
        }
    }
}
