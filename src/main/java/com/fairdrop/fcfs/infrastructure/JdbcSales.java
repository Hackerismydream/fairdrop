package com.fairdrop.fcfs.infrastructure;

import com.fairdrop.fcfs.domain.*;
import com.fairdrop.fcfs.domain.StockStore.Transfer;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.*;
import java.util.*;

@Repository
class JdbcSales implements SaleRepository {
    private final JdbcClient db;

    JdbcSales(JdbcClient db) {
        this.db = db;
    }

    public long create(
            long drop,
            LocalDateTime opens,
            LocalDateTime closes,
            int buckets,
            int percent,
            long admin) {
        db.sql(
                        "INSERT INTO"
                            + " fd_fcfs_sale(drop_id,opens_at,closes_at,stock_buckets,pool_percent,created_by)"
                            + " VALUES(?,?,?,?,?,?)")
                .params(drop, opens, closes, buckets, percent, admin)
                .update();
        return db.sql("SELECT LAST_INSERT_ID()").query(Long.class).single();
    }

    public void addSku(long sale, Sku sku, Map<String, Long> distribution) {
        db.sql("INSERT INTO fd_fcfs_sale_sku(sale_id,sku_id,restock_qty,quantity) VALUES(?,?,?,?)")
                .params(sale, sku.skuId(), sku.restockQty(), sku.quantity())
                .update();
        distribution.forEach(
                (bucket, n) ->
                        db.sql(
                                        "INSERT INTO"
                                            + " fd_stock_bucket(sale_id,sku_id,stock_bucket,initial_stock)"
                                            + " VALUES(?,?,?,?)")
                                .params(sale, sku.skuId(), bucket, n)
                                .update());
    }

    public Optional<Sale> sale(long id) {
        return db.sql("SELECT * FROM fd_fcfs_sale WHERE id=?")
                .param(id)
                .query(Sale.class)
                .optional();
    }

    public boolean lockActive(long id, LockMode mode) {
        String lock = mode == LockMode.EXCLUSIVE ? " FOR UPDATE" : " FOR SHARE";
        return db.sql("SELECT status FROM fd_fcfs_sale WHERE id=?" + lock)
                .param(id)
                .query(String.class)
                .optional()
                .filter("ACTIVE"::equals)
                .isPresent();
    }

    public List<Sale> active() {
        return db.sql("SELECT * FROM fd_fcfs_sale WHERE status='ACTIVE'").query(Sale.class).list();
    }

    public List<Sale> history(long drop) {
        return db.sql("SELECT * FROM fd_fcfs_sale WHERE drop_id=? ORDER BY id DESC")
                .param(drop)
                .query(Sale.class)
                .list();
    }

    public List<Sku> skus(long sale) {
        return db.sql("SELECT * FROM fd_fcfs_sale_sku WHERE sale_id=? ORDER BY sku_id")
                .param(sale)
                .query(Sku.class)
                .list();
    }

    public List<Bucket> buckets(long sale) {
        return db.sql("SELECT * FROM fd_stock_bucket WHERE sale_id=? ORDER BY id")
                .param(sale)
                .query(Bucket.class)
                .list();
    }

    public long restocked(long drop, long sku) {
        return db.sql(
                        "SELECT COALESCE(SUM(k.restock_qty),0) FROM fd_fcfs_sale_sku k JOIN"
                            + " fd_fcfs_sale s ON s.id=k.sale_id WHERE s.drop_id=? AND k.sku_id=?")
                .params(drop, sku)
                .query(Long.class)
                .single();
    }

    public void warmed(long sale) {
        db.sql("UPDATE fd_fcfs_sale SET warmed_at=NOW(3) WHERE id=? AND warmed_at IS NULL")
                .param(sale)
                .update();
    }

    public boolean cancel(long sale) {
        return db.sql(
                                "UPDATE fd_fcfs_sale SET cancelled_at=COALESCE(cancelled_at,NOW(3))"
                                        + " WHERE id=? AND status='ACTIVE'")
                        .param(sale)
                        .update()
                > 0;
    }

    public boolean settle(long sale) {
        // Redis 和订单快照核对期间，payment 仍可提交关单。提交结算前要再查一次待退库存。
        return db.sql(
                                """
                                UPDATE fd_fcfs_sale s SET status='SETTLED',settled_at=NOW(3)
                                WHERE s.id=? AND s.status='ACTIVE'
                                  AND NOT EXISTS (SELECT 1 FROM fd_fcfs_return r
                                      WHERE r.sale_id=s.id AND r.status IN ('NEW','COUNTED'))
                                  AND NOT EXISTS (SELECT 1 FROM fd_stock_transfer t
                                      WHERE t.sale_id=s.id AND t.status='STARTED')
                                """)
                        .param(sale)
                        .update()
                == 1;
    }

    public boolean start(Transfer t) {
        try {
            db.sql(
                            "INSERT INTO"
                                + " fd_stock_transfer(transfer_no,sale_id,sku_id,from_bucket,to_bucket,requested)"
                                + " VALUES(?,?,?,?,?,?)")
                    .params(
                            t.transferNo(),
                            t.saleId(),
                            t.skuId(),
                            t.fromBucket(),
                            t.toBucket(),
                            t.requested())
                    .update();
            return true;
        } catch (org.springframework.dao.DuplicateKeyException duplicate) {
            return false;
        }
    }

    public long lastSequence(long sale, String bucket) {
        return db.sql(
                        """
SELECT COALESCE(MAX(CAST(SUBSTRING_INDEX(transfer_no,':',-1) AS UNSIGNED)),0)
FROM fd_stock_transfer WHERE sale_id=? AND to_bucket=?
""")
                .params(sale, bucket)
                .query(Long.class)
                .single();
    }

    public List<Transfer> stalled(long sale) {
        return db.sql(
                        "SELECT * FROM fd_stock_transfer WHERE sale_id=? AND status='STARTED' AND"
                                + " created_at<=NOW(3)-INTERVAL 10 SECOND")
                .param(sale)
                .query(Transfer.class)
                .list();
    }

    public void done(String no, long n) {
        db.sql(
                        "UPDATE fd_stock_transfer SET status='DONE',taken=? WHERE transfer_no=? AND"
                                + " status='STARTED'")
                .params(n, no)
                .update();
    }

    public long transfers(long sale, String state) {
        return db.sql("SELECT COUNT(*) FROM fd_stock_transfer WHERE sale_id=? AND status=?")
                .params(sale, state)
                .query(Long.class)
                .single();
    }
}
