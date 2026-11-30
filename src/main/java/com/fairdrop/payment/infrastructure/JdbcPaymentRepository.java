package com.fairdrop.payment.infrastructure;

import com.fairdrop.payment.domain.*;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.*;

@Repository
class JdbcPaymentRepository implements PaymentRepository {
    private final JdbcClient db;

    JdbcPaymentRepository(JdbcClient db) {
        this.db = db;
    }

    @Override
    public int create(String no, String orderNo, long userId) {
        return db.sql(
                        """
INSERT INTO fd_payment(payment_no,order_id,channel,amount_cents,status,next_query_at)
SELECT ?,id,'MOCK',amount_cents,'CREATED',NOW(3)+INTERVAL 30 SECOND FROM fd_order
WHERE order_no=? AND user_id=? AND status='PENDING_PAYMENT' AND expire_at>NOW(3)
""")
                .params(no, orderNo, userId)
                .update();
    }

    @Override
    public boolean succeed(
            String no, String txn, int amount, LocalDateTime paidAt, Payment.NoticeSource source) {
        return db.sql(
                                """
UPDATE fd_payment SET status='SUCCEEDED', channel_txn_id=?,succeeded_at=?,notified_at=NOW(3),notified_via=?,next_query_at=NULL
WHERE payment_no=? AND status='CREATED' AND amount_cents=?
""")
                        .params(txn, paidAt, source.name(), no, amount)
                        .update()
                == 1;
    }

    @Override
    public Optional<Payment> payment(String no) {
        return db.sql("SELECT * FROM fd_payment WHERE payment_no=? FOR SHARE")
                .param(no)
                .query(Payment.class)
                .optional();
    }

    @Override
    public List<String> dueQueries(int limit) {
        return db.sql(
                        "SELECT payment_no FROM fd_payment WHERE status='CREATED' AND"
                                + " next_query_at<=NOW(3) ORDER BY next_query_at LIMIT ?")
                .param(limit)
                .query(String.class)
                .list();
    }

    @Override
    public void deferQuery(String no) {
        db.sql(
                        """
UPDATE fd_payment SET next_query_at=IF(created_at<=NOW(3)-INTERVAL 24 HOUR,NULL,NOW(3)+INTERVAL 60 SECOND)
WHERE payment_no=? AND status='CREATED'
""")
                .param(no)
                .update();
    }

    @Override
    public void requestRefund(Payment p, RefundRule reason) {
        db.sql(
                        """
INSERT INTO fd_refund(refund_no,payment_id,order_id,reason,amount_cents,status,next_attempt_at)
VALUES (?,?,?,?,?,'PENDING',NOW(3))
""")
                .params(
                        OrderNumbers.generate("RF", 16),
                        p.id(),
                        p.orderId(),
                        reason.name(),
                        p.amountCents())
                .update();
    }

    @Override
    public List<Refund> refundsDue() {
        return db.sql(
                        """
SELECT r.id,r.refund_no,p.payment_no,p.channel_txn_id,r.amount_cents,r.attempts
FROM fd_refund r JOIN fd_payment p ON p.id=r.payment_id
WHERE r.status='PENDING' AND r.next_attempt_at<=NOW(3) ORDER BY r.next_attempt_at LIMIT 500
""")
                .query(Refund.class)
                .list();
    }

    @Override
    public void refundSucceeded(long id) {
        db.sql(
                        "UPDATE fd_refund SET status='SUCCEEDED',finished_at=NOW(3) WHERE id=? AND"
                                + " status='PENDING'")
                .param(id)
                .update();
    }

    @Override
    public void retryRefund(long id) {
        db.sql(
                        """
UPDATE fd_refund SET attempts=attempts+1,next_attempt_at=TIMESTAMPADD(SECOND,LEAST(300,1 << LEAST(9,attempts)),NOW(3))
WHERE id=? AND status='PENDING'
""")
                .param(id)
                .update();
    }

    @Override
    public Map<Long, List<Payment>> payments(List<Long> orderIds) {
        if (orderIds.isEmpty()) return Map.of();
        return db
                .sql("SELECT * FROM fd_payment WHERE order_id IN (:ids) ORDER BY id")
                .param("ids", orderIds)
                .query(Payment.class)
                .list()
                .stream()
                .collect(java.util.stream.Collectors.groupingBy(Payment::orderId));
    }

    @Override
    public Map<Long, List<RefundState>> refunds(List<Long> orderIds) {
        if (orderIds.isEmpty()) return Map.of();
        return db.sql(
                        "SELECT order_id,refund_no,reason,status,attempts FROM fd_refund WHERE"
                            + " order_id IN (:ids) ORDER BY id")
                .param("ids", orderIds)
                .query(
                        rs -> {
                            Map<Long, List<RefundState>> result = new HashMap<>();
                            while (rs.next()) {
                                var refund =
                                        new RefundState(
                                                rs.getString("refund_no"),
                                                rs.getString("reason"),
                                                rs.getString("status"),
                                                rs.getInt("attempts"));
                                result.computeIfAbsent(
                                                rs.getLong("order_id"), id -> new ArrayList<>())
                                        .add(refund);
                            }
                            return result;
                        });
    }

    @Override
    public RefundCounts counts(long dropId) {
        return db.sql(
                        """
SELECT COUNT(IF(r.status='PENDING',1,NULL)) pending,COUNT(IF(r.status='SUCCEEDED',1,NULL)) succeeded,
COUNT(IF(r.attempts>10,1,NULL)) stuck
FROM fd_refund r JOIN fd_order o ON o.id=r.order_id WHERE o.drop_id=?
""")
                .param(dropId)
                .query(RefundCounts.class)
                .single();
    }
}
