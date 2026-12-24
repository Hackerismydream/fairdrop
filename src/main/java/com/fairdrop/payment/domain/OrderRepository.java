package com.fairdrop.payment.domain;

import java.time.LocalDateTime;
import java.util.*;

public interface OrderRepository {
    void insert(List<NewOrder> orders);

    Optional<Order> byNo(String orderNo, boolean latest);

    Optional<Order> lockOwned(String orderNo, long userId);

    Set<String> persistedNumbers(long userId, Collection<String> numbers);

    Order byId(long id);

    Optional<Order> byUser(long dropId, long userId, boolean latest);

    boolean credit(long id, long paymentId);

    boolean timeout(long id);

    boolean forfeit(long userId, String orderNo);

    List<Long> expired(int limit);

    List<Order> page(Collection<Long> dropIds, Long userId, String status, long offset, int limit);

    long count(Collection<Long> dropIds, Long userId, String status);

    List<Long> users(long dropId);

    Map<Long, Long> liveFcfs(long dropId);

    Set<String> liveFcfsNumbers(long dropId);

    List<Order> payable(long dropId, String orderNo);

    LocalDateTime now();
}
