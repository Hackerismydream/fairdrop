package com.fairdrop.payment.application;

public interface ForfeitService {
    OrderSummary forfeit(long userId, String orderNo);
}
