package com.fairdrop.payment.infrastructure;

import com.fairdrop.payment.domain.*;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.*;

@Repository
class JdbcOrderRepository implements OrderRepository {
    private final JdbcClient db;
    private static final String FILTER =
            "WHERE drop_id IN (:drops) AND (:user IS NULL OR user_id=:user) AND (:status IS NULL OR"
                + " status=:status)";

    private record SkuCount(long skuId, long count) {}

    private final NamedParameterJdbcTemplate batch;

    JdbcOrderRepository(JdbcClient db, NamedParameterJdbcTemplate batch) {
        this.db = db;
        this.batch = batch;
    }

    @Override
    public void insert(List<NewOrder> orders) {
        if (orders.isEmpty()) return;
        var rows =
                orders.stream()
                        .map(
                                o ->
                                        new MapSqlParameterSource()
                                                .addValue("no", o.orderNo())
                                                .addValue("drop", o.dropId())
                                                .addValue("user", o.userId())
                                                .addValue("sku", o.skuId())
                                                .addValue("source", o.source())
                                                .addValue("bucket", o.bucketKey())
                                                .addValue("slot", o.slotNo())
                                                .addValue("round", o.slotRound())
                                                .addValue("rank", o.bucketRank())
                                                .addValue("amount", o.amountCents())
                                                .addValue(
                                                        "status",
                                                        OrderStatus.initial(o.amountCents()).name())
                                                .addValue("window", o.windowMinutes()))
                        .toArray(MapSqlParameterSource[]::new);
        batch.batchUpdate(
                """
INSERT INTO fd_order(order_no,drop_id,user_id,sku_id,source,bucket_key,slot_no,slot_round,
    bucket_rank,amount_cents,status,expire_at,paid_at)
VALUES (:no,:drop,:user,:sku,:source,:bucket,:slot,:round,:rank,:amount,:status,
    NOW(3)+INTERVAL :window MINUTE, IF(:amount=0,NOW(3),NULL))
""",
                rows);
    }

    @Override
    public Optional<Order> byNo(String orderNo, boolean latest) {
        return db.sql("SELECT * FROM fd_order WHERE order_no=?" + (latest ? " FOR SHARE" : ""))
                .param(orderNo)
                .query(Order.class)
                .optional();
    }

    @Override
    public Optional<Order> lockOwned(String orderNo, long userId) {
        return db.sql("SELECT * FROM fd_order WHERE order_no=? AND user_id=? FOR UPDATE")
                .params(orderNo,userId).query(Order.class).optional();
    }

    @Override
    public Order byId(long id) {
        return db.sql("SELECT * FROM fd_order WHERE id=? FOR SHARE")
                .param(id)
                .query(Order.class)
                .single();
    }

    @Override
    public Optional<Order> byUser(long dropId, long userId, boolean latest) {
        return db.sql(
                        "SELECT * FROM fd_order WHERE drop_id=? AND user_id=?"
                                + (latest ? " FOR SHARE" : ""))
                .params(dropId, userId)
                .query(Order.class)
                .optional();
    }

    @Override
    public boolean credit(long id, long paymentId) {
        return transition(
                OrderStatus.Transition.CREDIT,
                "paid_at=NOW(3),paid_payment_id=?",
                "id=?",
                paymentId,
                id);
    }

    @Override
    public boolean timeout(long id) {
        return transition(
                OrderStatus.Transition.TIMEOUT,
                "closed_at=NOW(3),close_reason='TIMEOUT'",
                "id=?",
                id);
    }

    @Override
    public boolean forfeit(long userId, String orderNo) {
        return transition(
                OrderStatus.Transition.FORFEIT,
                "closed_at=NOW(3),close_reason='FORFEIT'",
                "order_no=? AND user_id=?",
                orderNo,
                userId);
    }

    private boolean transition(
            OrderStatus.Transition rule, String columns, String identity, Object... keys) {
        String deadline =
                switch (rule.expiry) {
                    case BEFORE -> " AND expire_at>NOW(3)";
                    case AT_OR_AFTER -> " AND expire_at<=NOW(3)";
                    case ANY -> "";
                };
        var args = new ArrayList<Object>();
        args.add(rule.to.name());
        Collections.addAll(args, keys);
        args.add(rule.from.name());
        return db.sql(
                                "UPDATE fd_order SET status=?, "
                                        + columns
                                        + " WHERE "
                                        + identity
                                        + " AND status=?"
                                        + deadline)
                        .params(args)
                        .update()
                == 1;
    }

    @Override
    public List<Long> expired(int limit) {
        return db.sql(
                        "SELECT id FROM fd_order WHERE status='PENDING_PAYMENT' AND"
                                + " expire_at<=NOW(3) ORDER BY expire_at LIMIT ?")
                .param(limit)
                .query(Long.class)
                .list();
    }

    @Override
    public Set<String> liveFcfsNumbers(long dropId) {
        return Set.copyOf(db.sql("SELECT order_no FROM fd_order WHERE drop_id=? AND source='FCFS' AND status IN ('PENDING_PAYMENT','PAID')").param(dropId).query(String.class).list());
    }

    @Override

    public Set<String> persistedNumbers(long userId, Collection<String> numbers) {
        if (numbers.isEmpty()) return Set.of();
        return Set.copyOf(
                db.sql(
                                "SELECT order_no FROM fd_order WHERE user_id=:user AND order_no IN"
                                    + " (:numbers)")
                        .param("user", userId)
                        .param("numbers", numbers)
                        .query(String.class)
                        .list());
    }

    @Override
    public List<Order> page(Collection<Long> dropIds, Long userId, String status, long offset, int limit) {
        if (dropIds.isEmpty()) return List.of();
        return db.sql(
                        "SELECT * FROM fd_order "
                                + FILTER
                                + " ORDER BY created_at DESC,id DESC LIMIT :limit OFFSET :offset")
                .param("drops", dropIds)
                .param("user", userId)
                .param("status", status)
                .param("limit", limit)
                .param("offset", offset)
                .query(Order.class)
                .list();
    }

    @Override
    public long count(Collection<Long> dropIds, Long userId, String status) {
        if (dropIds.isEmpty()) return 0;
        return db.sql("SELECT COUNT(*) FROM fd_order " + FILTER)
                .param("drops", dropIds).param("user", userId).param("status", status)
                .query(Long.class)
                .single();
    }

    @Override
    public List<Long> users(long dropId) {
        return db.sql("SELECT user_id FROM fd_order WHERE drop_id=?")
                .param(dropId)
                .query(Long.class)
                .list();
    }

    @Override
    public Map<Long, Long> liveFcfs(long dropId) {
        return db
                .sql(
                        "SELECT sku_id,COUNT(*) AS count FROM fd_order WHERE drop_id=? AND"
                                + " source='FCFS' AND status<>'CLOSED' GROUP BY sku_id")
                .param(dropId)
                .query(SkuCount.class)
                .list()
                .stream()
                .collect(java.util.stream.Collectors.toMap(SkuCount::skuId, SkuCount::count));
    }

    @Override
    public List<Order> payable(long dropId, String orderNo) {
        return db.sql(
                        """
SELECT o.* FROM fd_order o WHERE drop_id=? AND status='PENDING_PAYMENT' AND expire_at>NOW(3)
AND ((? IS NULL AND NOT EXISTS (SELECT 1 FROM fd_payment p WHERE p.order_id=o.id)) OR order_no=?)
""")
                .params(dropId, orderNo, orderNo)
                .query(Order.class)
                .list();
    }

    @Override
    public LocalDateTime now() {
        return db.sql("SELECT NOW(3)").query(LocalDateTime.class).single();
    }
}
