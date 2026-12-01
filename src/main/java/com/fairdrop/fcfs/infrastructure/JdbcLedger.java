package com.fairdrop.fcfs.infrastructure;

import com.fairdrop.fcfs.domain.*;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.*;

@Repository
class JdbcLedger implements Ledger {
    private final JdbcClient db;

    private final com.fasterxml.jackson.databind.ObjectMapper json;

    JdbcLedger(JdbcClient db, com.fasterxml.jackson.databind.ObjectMapper json) {
        this.json = json;
        this.db = db;
    }

    private static final String COLUMNS =
            "order_no,sale_id,drop_id,user_id,sku_id,stock_bucket,accepted_at";

    private JdbcClient.StatementSpec insert(
            String table, String extra, Reservation r, Object... values) {
        var args =
                new ArrayList<Object>(
                        List.of(
                                r.orderNo(),
                                r.saleId(),
                                r.dropId(),
                                r.userId(),
                                r.skuId(),
                                r.stockBucket(),
                                r.acceptedAt()));
        args.addAll(List.of(values));
        return db.sql(
                        "INSERT INTO "
                                + table
                                + "("
                                + COLUMNS
                                + extra
                                + ") VALUES("
                                + String.join(",", Collections.nCopies(args.size(), "?"))
                                + ") ON DUPLICATE KEY UPDATE order_no=order_no")
                .params(args);
    }

    public void purchase(long id, Reservation r) {
        insert("fd_fcfs_purchase", ",order_id", r, id).update();
    }

    public boolean increment(Reservation r) {
        return db.sql(
                                "UPDATE fd_fcfs_sale_sku SET sold=sold+1 WHERE sale_id=? AND"
                                        + " sku_id=? AND sold<quantity")
                        .params(r.saleId(), r.skuId())
                        .update()
                == 1;
    }

    private boolean exists(String table, String no) {
        return db.sql("SELECT EXISTS(SELECT 1 FROM " + table + " WHERE order_no=?)")
                .param(no)
                .query(Boolean.class)
                .single();
    }

    public boolean purchased(String no) {
        return exists("fd_fcfs_purchase", no);
    }

    public boolean compensated(String no) {
        return "DONE".equals(compensationStatus(no));
    }

    public String rejection(String no) {
        return db.sql("SELECT reason FROM fd_fcfs_rejection WHERE order_no=?")
                .param(no)
                .query(String.class)
                .optional()
                .orElse(null);
    }

    public void prepareCompensation(Reservation r) {
        insert("fd_fcfs_compensation", ",status", r, "PENDING").update();
    }

    public String compensationStatus(String no) {
        return db.sql("SELECT status FROM fd_fcfs_compensation WHERE order_no=?")
                .param(no)
                .query(String.class)
                .optional()
                .orElse(null);
    }

    public List<Reservation> pendingCompensations(long sale) {
        return db.sql(
                        """
                        SELECT order_no,sale_id,drop_id,user_id,sku_id,stock_bucket,accepted_at
                        FROM fd_fcfs_compensation WHERE sale_id=? AND status='PENDING'
                        """)
                .param(sale)
                .query(
                        (rs, i) ->
                                new Reservation(
                                        rs.getString("order_no"),
                                        sale,
                                        rs.getLong("drop_id"),
                                        rs.getLong("user_id"),
                                        rs.getLong("sku_id"),
                                        rs.getString("stock_bucket"),
                                        rs.getObject("accepted_at", java.time.LocalDateTime.class)
                                                .toInstant(Sale.OFFSET)
                                                .toEpochMilli()))
                .list();
    }

    public void completeCompensation(String no) {
        db.sql(
                        "UPDATE fd_fcfs_compensation SET status='DONE' WHERE order_no=? AND"
                                + " status='PENDING'")
                .param(no)
                .update();
    }

    public void forgetCompensation(String no) {
        db.sql("DELETE FROM fd_fcfs_compensation WHERE order_no=? AND status='PENDING'")
                .param(no)
                .update();
    }

    public void reject(Reservation r, String reason) {
        insert("fd_fcfs_rejection", ",reason", r, reason).update();
    }

    public List<Failure> failures(long user, long drop, boolean rejected) {
        String from =
                rejected
                        ? "reason FROM fd_fcfs_rejection"
                        : "NULL AS reason FROM fd_fcfs_compensation";
        return db.sql(
                        "SELECT order_no,sku_id,accepted_at,"
                                + from
                                + " WHERE user_id=? AND drop_id=?"
                                + (rejected ? "" : " AND status='DONE'")
                                + " ORDER BY accepted_at DESC,"
                                + " order_no")
                .params(user, drop)
                .query(Failure.class)
                .list();
    }

    public boolean hasPurchase(long user, long drop) {
        return db.sql("SELECT EXISTS(SELECT 1 FROM fd_fcfs_purchase WHERE user_id=? AND drop_id=?)")
                .params(user, drop)
                .query(Boolean.class)
                .single();
    }

    public boolean enqueueReturn(long id) {
        return db.sql(
                                        "INSERT INTO fd_fcfs_return(order_id,sale_id) SELECT"
                                            + " p.order_id,p.sale_id FROM fd_fcfs_purchase p WHERE"
                                            + " order_id=? ON DUPLICATE KEY UPDATE"
                                            + " finished_at=fd_fcfs_return.finished_at")
                                .param(id)
                                .update()
                        > 0
                || db.sql("SELECT EXISTS(SELECT 1 FROM fd_fcfs_return WHERE order_id=?)")
                        .param(id)
                        .query(Boolean.class)
                        .single();
    }

    public boolean lockCountedReturn(long orderId) {
        return db.sql("SELECT status FROM fd_fcfs_return WHERE order_id=? FOR UPDATE")
                .param(orderId)
                .query(String.class)
                .optional()
                .filter("COUNTED"::equals)
                .isPresent();
    }

    public long lastPendingReturnId() {
        return db.sql(
                        "SELECT COALESCE(MAX(order_id),0) FROM fd_fcfs_return WHERE status IN"
                            + " ('NEW','COUNTED')")
                .query(Long.class)
                .single();
    }

    public List<Return> returns(long after, long through) {
        return db.sql(
                        "SELECT p.*,r.status FROM fd_fcfs_return r JOIN fd_fcfs_purchase p"
                            + " USING(order_id) WHERE r.status IN ('NEW','COUNTED') AND"
                            + " r.order_id>? AND r.order_id<=? ORDER BY r.order_id LIMIT 256")
                .params(after, through)
                .query(
                        (rs, i) ->
                                new Return(
                                        rs.getLong("order_id"),
                                        rs.getString("status"),
                                        new Reservation(
                                                rs.getString("order_no"),
                                                rs.getLong("sale_id"),
                                                rs.getLong("drop_id"),
                                                rs.getLong("user_id"),
                                                rs.getLong("sku_id"),
                                                rs.getString("stock_bucket"),
                                                rs.getObject(
                                                                "accepted_at",
                                                                java.time.LocalDateTime.class)
                                                        .toInstant(Sale.OFFSET)
                                                        .toEpochMilli())))
                .list();
    }

    public boolean advanceReturn(long id, String from, String to) {
        return db.sql(
                                "UPDATE fd_fcfs_return SET status=?,finished_at=IF(? IN"
                                        + " ('DONE','SKIPPED'),NOW(3),NULL) WHERE order_id=? AND"
                                        + " status=?")
                        .params(to, to, id, from)
                        .update()
                == 1;
    }

    public int decrement(Reservation r) {
        return db.sql(
                        "UPDATE fd_fcfs_sale_sku SET sold=sold-1 WHERE sale_id=? AND sku_id=? AND"
                                + " sold>0")
                .params(r.saleId(), r.skuId())
                .update();
    }

    public List<OrderFact> facts(long sale) {
        return db.sql(
                        "SELECT p.order_no,p.user_id,p.sku_id,r.status AS return_state FROM"
                            + " fd_fcfs_purchase p LEFT JOIN fd_fcfs_return r USING(order_id) WHERE"
                            + " p.sale_id=?")
                .param(sale)
                .query(OrderFact.class)
                .list();
    }

    public void audit(
            long sale,
            long sku,
            String action,
            String reason,
            String no,
            long expected,
            long actual) {
        db.sql(
                        """
INSERT INTO fd_reconcile_run(kind,scope_key,expected,actual,diff,action,detail)
VALUES('FCFS_STOCK',?,?,?,?,?,JSON_OBJECT('reason',?,'orders',IF(?='',JSON_ARRAY(),JSON_ARRAY(?))))
ON DUPLICATE KEY UPDATE detail=IF(?='' OR JSON_CONTAINS(detail,JSON_QUOTE(?),'$.orders'),detail,
 JSON_ARRAY_APPEND(detail,'$.orders',?))
""")
                .params(
                        "sale:" + sale + ":sku:" + sku,
                        expected,
                        actual,
                        actual - expected,
                        action,
                        reason,
                        no,
                        no,
                        no,
                        no,
                        no)
                .update();
    }

    private String detail(Map<String, Object> detail) {
        try {
            return json.writeValueAsString(detail);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("无法写入库存核对明细", e);
        }
    }

    public void settled(
            long sale, long sku, long expected, long actual, List<BucketCount> buckets) {
        recordRun(
                sale,
                sku,
                expected,
                actual,
                "NONE",
                Map.of("reason", "SETTLED", "buckets", buckets));
    }

    public void compensationRun(long sale, long sku, List<String> orders) {
        recordRun(
                sale,
                sku,
                orders.size(),
                orders.size(),
                "COMPENSATED",
                Map.of("reason", "UNCONFIRMED", "orders", orders));
    }

    private void recordRun(
            long sale,
            long sku,
            long expected,
            long actual,
            String action,
            Map<String, Object> details) {
        db.sql(
                        """
INSERT INTO fd_reconcile_run(kind,scope_key,expected,actual,diff,action,detail)
VALUES('FCFS_STOCK',?,?,?,?,?,CAST(? AS JSON))
""")
                .params(
                        "sale:" + sale + ":sku:" + sku,
                        expected,
                        actual,
                        actual - expected,
                        action,
                        detail(details))
                .update();
    }

    public void redisLoss(Reservation r, String lost) {
        db.sql(
                        """
INSERT INTO fd_reconcile_run(kind,scope_key,expected,actual,diff,action,detail)
VALUES('FCFS_STOCK',?,0,0,0,'MANUAL',JSON_OBJECT('reason','REDIS_LOSS','orders',JSON_ARRAY(?),'losses',JSON_OBJECT(?,?)))
ON DUPLICATE KEY UPDATE detail=JSON_MERGE_PATCH(
    IF(JSON_CONTAINS(detail,JSON_QUOTE(?),'$.orders'),detail,JSON_ARRAY_APPEND(detail,'$.orders',?)),
    JSON_OBJECT('losses',JSON_OBJECT(?,?)))
""")
                .params(
                        "sale:" + r.saleId() + ":sku:" + r.skuId(),
                        r.orderNo(),
                        r.orderNo(),
                        lost,
                        r.orderNo(),
                        r.orderNo(),
                        r.orderNo(),
                        lost)
                .update();
    }

    public Optional<String> blocked(long sale) {
        return db.sql(
                        "SELECT JSON_UNQUOTE(JSON_EXTRACT(detail,'$.orders[0]')) FROM"
                            + " fd_reconcile_run WHERE kind='FCFS_STOCK' AND scope_key LIKE ? AND"
                            + " manual_reason='SETTLE_BLOCKED' ORDER BY id DESC LIMIT 1")
                .param("sale:" + sale + ":sku:%")
                .query(String.class)
                .optional();
    }

    public List<Audit> audits(long sale) {
        return db.sql(
                        "SELECT SUBSTRING_INDEX(scope_key,':',-1) sku_id,action,manual_reason"
                            + " reason,diff,created_at FROM fd_reconcile_run WHERE"
                            + " kind='FCFS_STOCK' AND scope_key LIKE ? ORDER BY id DESC LIMIT 20")
                .param("sale:" + sale + ":sku:%")
                .query(Audit.class)
                .list();
    }

    public List<ManualItem> manualItems(long sale) {
        return db.sql(
                        """
SELECT SUBSTRING_INDEX(scope_key,':',-1) AS sku_id, manual_reason, detail, expected, actual
FROM fd_reconcile_run WHERE kind='FCFS_STOCK' AND scope_key LIKE ? AND action='MANUAL'
ORDER BY id DESC
""")
                .param("sale:" + sale + ":sku:%")
                .query(
                        (rs, i) -> {
                            try {
                                var detail = json.readTree(rs.getString("detail"));
                                var orderNos = new ArrayList<String>();
                                String reason = rs.getString("manual_reason");
                                if (!reason.equals("SETTLE_BLOCKED"))
                                    detail.path("orders").forEach(no -> orderNos.add(no.asText()));
                                Map<String, String> losses = new LinkedHashMap<>();
                                detail.path("losses")
                                        .fields()
                                        .forEachRemaining(
                                                e -> losses.put(e.getKey(), e.getValue().asText()));
                                return new ManualItem(
                                        rs.getLong("sku_id"),
                                        reason,
                                        orderNos,
                                        losses,
                                        rs.getLong("expected"),
                                        rs.getLong("actual"));
                            } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                                throw new java.sql.SQLException("人工核对明细无法解析", e);
                            }
                        })
                .list();
    }
}
