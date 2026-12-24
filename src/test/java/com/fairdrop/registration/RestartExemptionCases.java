package com.fairdrop.registration;

/**
 * 重启豁免的三场发售（已截止、开放时间早于当前 Redis 进程启动、晚于启动），开关开、关两个测试共用：
 * 预热以后把窗口的 runId 改成「另一个进程」，再各登记一个新用户。
 */
final class RestartExemptionCases {

    record Outcomes(RegistrationTestBase.Response closed, boolean closedVerifying,
                    RegistrationTestBase.Response before, boolean beforeVerifying,
                    RegistrationTestBase.Response after, boolean afterVerifying, Object afterWindowRunId) {
    }

    private RestartExemptionCases() {
    }

    static Outcomes run(RegistrationTestBase t) {
        t.assertRedisIsAFreshMaster();
        RegistrationTestBase.TestDrop closed = t.closedBeforeNow();
        RegistrationTestBase.TestDrop before = t.openedBeforeRedisStart();
        RegistrationTestBase.TestDrop after = t.openedAfterRedisStart();
        for (RegistrationTestBase.TestDrop d : new RegistrationTestBase.TestDrop[] {closed, before, after}) {
            t.gate.warm(t.dropMapper.selectById(d.id()));
            t.markWindowFromAnotherRedis(d);
        }

        RegistrationTestBase.Response c = t.register(t.verifiedUser(), closed);
        RegistrationTestBase.Response b = t.register(t.verifiedUser(), before);
        RegistrationTestBase.Response a = t.register(t.verifiedUser(), after);
        return new Outcomes(c, t.gate.isVerifying(closed.id()), b, t.gate.isVerifying(before.id()),
                a, t.gate.isVerifying(after.id()),
                t.windowRunId(after));
    }
}
