package com.fairdrop.payment;

import static org.assertj.core.api.Assertions.*;

import com.fairdrop.payment.domain.*;
import com.fairdrop.payment.infrastructure.mock.MockSignature;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class PaymentRulesTest {
    @Test
    void onlyPendingMovesAndTimeoutRequiresExpiry() {
        for (var status : OrderStatus.values())
            for (boolean expired : new boolean[] {false, true}) {
                assertThat(OrderStatus.Transition.CREDIT.permits(status, expired))
                        .isEqualTo(status == OrderStatus.PENDING_PAYMENT && !expired);
                assertThat(OrderStatus.Transition.TIMEOUT.permits(status, expired))
                        .isEqualTo(status == OrderStatus.PENDING_PAYMENT && expired);
                assertThat(OrderStatus.Transition.FORFEIT.permits(status, expired))
                        .isEqualTo(status == OrderStatus.PENDING_PAYMENT);
            }
        assertThat(OrderStatus.initial(0)).isEqualTo(OrderStatus.PAID);
        assertThat(OrderStatus.initial(1)).isEqualTo(OrderStatus.PENDING_PAYMENT);
        assertThat(RefundRule.forUncredited(OrderStatus.CLOSED))
                .isEqualTo(RefundRule.PAID_AFTER_CLOSE);
        assertThat(RefundRule.forUncredited(OrderStatus.PAID))
                .isEqualTo(RefundRule.DUPLICATE_PAYMENT);
        assertThat(RefundRule.forUncredited(OrderStatus.PENDING_PAYMENT))
                .isEqualTo(RefundRule.PAID_AFTER_EXPIRE);
        assertThat(OrderNumbers.order()).matches("FD[a-z2-7]{16}");
    }

    @Test
    void signatureCoversRawBytesAndProcessKey() {
        var signer = new MockSignature("");
        var data = new byte[] {1, 2};
        assertThat(signer.verifies(data, signer.sign(data))).isTrue();
        assertThat(signer.verifies(new byte[] {2, 1}, signer.sign(data))).isFalse();
        assertThat(new MockSignature("").verifies(data, signer.sign(data))).isFalse();
    }

    @Test
    void shortConfiguredKeyFailsAtStartup() {
        new ApplicationContextRunner()
                .withUserConfiguration(MockSignature.class)
                .withPropertyValues("spring.profiles.active=test", "fairdrop.payment.mock.secret=short")
                .run(c -> assertThat(c).hasFailed());
    }
}
