package com.fairdrop.registration;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

/**
 * 重启豁免关掉时：换了进程一律进核对模式，开放时间晚于 Redis 启动的发售也一样（和加开关之前的行为相同）。
 * 单独一个上下文，跑完就关掉。
 */
@TestPropertySource(properties = "fairdrop.registration.verify.restart-exemption=false")
@DirtiesContext
class RestartExemptionOffIntegrationTest extends RegistrationTestBase {

    @Test
    void switchOff_everyOpenDropEntersVerifyModeAfterTheProcessChanged() {
        assertThat(properties.verify().restartExemption()).isFalse();
        RestartExemptionCases.Outcomes o = RestartExemptionCases.run(this);

        assertThat(o.closed().status()).as("%s", o.closed()).isEqualTo(409);
        assertThat(o.closed().text("code")).isEqualTo("REGISTRATION_CLOSED");
        assertThat(o.closedVerifying()).isFalse();

        assertThat(o.before().status()).as("%s", o.before()).isEqualTo(202);
        assertThat(o.beforeVerifying()).isTrue();

        assertThat(o.after().status()).as("%s", o.after()).isEqualTo(202);
        assertThat(o.afterVerifying()).isTrue();
        assertThat(o.afterWindowRunId()).isEqualTo(gate.currentRunId());
    }
}
