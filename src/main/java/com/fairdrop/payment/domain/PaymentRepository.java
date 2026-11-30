package com.fairdrop.payment.domain;

import java.time.LocalDateTime;
import java.util.*;

public interface PaymentRepository {
    record RefundState(String refundNo, String reason, String status, int attempts) {}

    record RefundCounts(long pending, long succeeded, long stuck) {}

    int create(String no, String orderNo, long userId);

    boolean succeed(
            String no, String txn, int amount, LocalDateTime paidAt, Payment.NoticeSource source);

    Optional<Payment> payment(String no);

    List<String> dueQueries(int limit);

    void deferQuery(String no);

    void requestRefund(Payment p, RefundRule reason);

    List<Refund> refundsDue();

    void refundSucceeded(long id);

    void retryRefund(long id);

    Map<Long, List<Payment>> payments(List<Long> orderIds);

    Map<Long, List<RefundState>> refunds(List<Long> orderIds);

    RefundCounts counts(long dropId);
}
