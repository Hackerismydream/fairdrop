package com.fairdrop.pickup.infrastructure;

import static org.assertj.core.api.Assertions.*;

import com.fairdrop.common.BizException;

import org.junit.jupiter.api.Test;

import java.security.SecureRandom;
import java.util.*;

class HmacTicketCodesTest {
    private static String syntheticKey() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getEncoder().encodeToString(bytes);
    }

    @Test
    void separateInstancesRecoverTheSameCodeAndIndexFromBookingAndVersion() {
        String derive = syntheticKey(), index = syntheticKey();
        var first = new HmacTicketCodes(derive, index);
        var restarted = new HmacTicketCodes(derive, index);
        String booking = UUID.randomUUID().toString();
        var code = first.derive(booking, 1);
        assertThat(code.equals(restarted.derive(booking, 1))).isTrue();
        assertThat(first.lookup(code)).isEqualTo(restarted.lookup(code));
        assertThat(code.equals(first.derive(booking, 2))).isFalse();
        var independent = new HmacTicketCodes(derive, syntheticKey());
        assertThat(code.equals(independent.derive(booking, 1))).isTrue();
        assertThat(first.lookup(code)).isNotEqualTo(independent.lookup(code));
        assertThatThrownBy(() -> new HmacTicketCodes(derive, derive).lookup(code))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> new HmacTicketCodes("", index).derive(booking, 1))
                .isInstanceOf(BizException.class);
    }
}
