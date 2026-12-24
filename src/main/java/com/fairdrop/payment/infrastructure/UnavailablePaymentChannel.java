package com.fairdrop.payment.infrastructure;

import com.fairdrop.common.BizException;
import com.fairdrop.payment.domain.PaymentChannel;
import com.fairdrop.payment.domain.Refund;
import java.time.Instant;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile("!dev & !test & !bench")
class UnavailablePaymentChannel implements PaymentChannel {
    public void create(String no, long dropId, long userId, int cents, Instant expires) {
        throw BizException.serviceUnavailable("PAYMENT_UNAVAILABLE", "暂未开放付款");
    }

    public QueryResult query(String no) {
        return Unpaid.UNKNOWN;
    }

    public boolean refund(Refund refund) {
        return false;
    }
}
