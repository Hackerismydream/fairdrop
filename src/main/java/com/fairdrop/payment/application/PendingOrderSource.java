package com.fairdrop.payment.application;

import java.util.List;

public interface PendingOrderSource {
    List<PendingOrder> pending(long userId);
}
