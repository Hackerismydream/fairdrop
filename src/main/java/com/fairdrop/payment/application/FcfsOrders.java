package com.fairdrop.payment.application;

import java.util.*;

public interface FcfsOrders {
    boolean backfillFinished(long dropId);

    Optional<java.time.LocalDateTime> backfillDeadline(long dropId);

    Map<Long, Integer> releasedBySku(long dropId);

    Map<Long, Integer> liveFcfsOrdersBySku(long dropId);

    List<Long> usersWithOrders(long dropId);

    Set<String> liveOrderNumbers(long dropId);

    String newOrderNo();

    CreateResult create(String orderNo, long dropId, long userId, long skuId);

    Optional<OrderSummary> orderOf(long userId, long dropId);

    sealed interface CreateResult {
        record Created(long orderId) implements CreateResult {}

        record AlreadyCreated(long orderId) implements CreateResult {}

        record UserHasOtherOrder(String existingOrderNo) implements CreateResult {}
    }
}
