package com.fairdrop.pickup.infrastructure;

import com.fairdrop.pickup.domain.Pickups;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
class JdbcPickups implements Pickups {
    private final JdbcClient db;

    JdbcPickups(JdbcClient db) {
        this.db = db;
    }

    public Optional<Binding> ticket(String no) {
        return db.sql("SELECT * FROM fd_pickup_ticket WHERE order_no=?")
                .param(no)
                .query(Binding.class)
                .optional();
    }

    public void issue(Binding binding) {
        db.sql(
                        "INSERT INTO"
                            + " fd_pickup_ticket(order_no,store_id,booking_id,code_version,code_hash)"
                            + " VALUES (?,?,?,?,?)")
                .params(
                        binding.orderNo(),
                        binding.storeId(),
                        binding.bookingId(),
                        binding.codeVersion(),
                        binding.codeHash())
                .update();
    }

    public Optional<Binding> lockCode(String hash, long store) {
        return db.sql("SELECT * FROM fd_pickup_ticket WHERE code_hash=? AND store_id=? FOR UPDATE")
                .params(hash, store)
                .query(Binding.class)
                .optional();
    }

    public Optional<Long> terminalStore(long user) {
        return db.sql("SELECT store_id FROM fd_pickup_terminal WHERE user_id=? FOR SHARE")
                .param(user)
                .query(Long.class)
                .optional();
    }

    public void bind(long user, long store) {
        db.sql("INSERT INTO fd_pickup_terminal VALUES (?,?) ON DUPLICATE KEY UPDATE store_id=?")
                .params(user, store, store)
                .update();
    }

    public void revoke(long user) {
        db.sql("DELETE FROM fd_pickup_terminal WHERE user_id=?").param(user).update();
    }

    public String bindRequest(long terminal, String key, String no) {
        db.sql(
                        "INSERT INTO fd_pickup_request VALUES (?,?,?) ON DUPLICATE KEY UPDATE"
                                + " order_no=order_no")
                .params(terminal, key, no)
                .update();
        return db.sql(
                        "SELECT order_no FROM fd_pickup_request WHERE terminal_id=? AND"
                                + " request_key=? FOR UPDATE")
                .params(terminal, key)
                .query(String.class)
                .single();
    }

    public boolean consume(String no) {
        return db.sql(
                                "UPDATE fd_pickup_ticket SET status='USED' WHERE order_no=? AND"
                                        + " status='READY'")
                        .param(no)
                        .update()
                == 1;
    }

    public void record(String no, long store, long terminal) {
        db.sql("INSERT INTO fd_pickup_receipt(order_no,store_id,terminal_id) VALUES (?,?,?)")
                .params(no, store, terminal)
                .update();
    }

    public Receipt receipt(String no) {
        return db.sql("SELECT * FROM fd_pickup_receipt WHERE order_no=? FOR SHARE")
                .param(no)
                .query(Receipt.class)
                .single();
    }

    public List<Receipt> recent() {
        return db.sql(
                        "SELECT * FROM fd_pickup_receipt ORDER BY redeemed_at DESC, order_no LIMIT"
                                + " 100")
                .query(Receipt.class)
                .list();
    }
}
