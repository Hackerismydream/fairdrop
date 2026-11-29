package com.fairdrop.registration;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * 重启豁免（fairdrop.registration.verify.restart-exemption，默认打开）：执行脚本的 Redis 进程换了，但它是重启出来的、
 * 没当过从节点，而且发售在它启动之后才开放，就不进核对模式。三场发售都把窗口的 runId 改成「另一个进程」：
 * <ul>
 *   <li>已截止的：截止判断在前，409 截止，不碰核对模式；</li>
 *   <li>开放时间早于当前进程启动的：照旧进核对模式，回 202；</li>
 *   <li>当前进程启动之后才开放的：豁免，窗口认下当前进程，确认后回 200。</li>
 * </ul>
 * 开关关掉的对照见 {@link RestartExemptionOffIntegrationTest}；真的重启、真的切主见 slow 测试
 * {@link RestartExemptionRealRedisSlowTest}。
 *
 * <p>这里不真的重启 Redis，测的是「进程换了」以后的分支，所以要求测试连着的 Redis 本身就是重启出来、没当过从节点的主节点
 * （正常情况下就是这样；切主演练之后用 bench/restore-redis.sh 恢复的也是）。
 */
class RestartExemptionIntegrationTest extends RegistrationTestBase {

    @Test
    void switchOn_onlyTheDropOpenedAfterTheRedisStartSkipsVerifyMode() {
        assertThat(properties.verify().restartExemption()).isTrue();
        RestartExemptionCases.Outcomes o = RestartExemptionCases.run(this);

        assertThat(o.closed().status()).as("%s", o.closed()).isEqualTo(409);
        assertThat(o.closed().text("code")).isEqualTo("REGISTRATION_CLOSED");
        assertThat(o.closedVerifying()).isFalse();

        assertThat(o.before().status()).as("%s", o.before()).isEqualTo(202);
        assertThat(o.beforeVerifying()).isTrue();

        assertThat(o.after().status()).as("%s", o.after()).isEqualTo(200);
        assertThat(o.after().text("status")).isEqualTo("REGISTERED");
        assertThat(o.afterVerifying()).isFalse();
        assertThat(o.afterWindowRunId()).isEqualTo(gate.currentRunId());
    }
}
