package com.fairdrop.registration;

import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(properties = "fairdrop.registration.confirm-timeout=4s")
class LongCooldownRedisTimeoutIntegrationTest extends LostGateReplyTestBase {
    @Test
    void lateRedisReplyNeedsASecondRetryAfterCooldown() {
        checkLostReply(true, 503, 202, 200);
    }
}
