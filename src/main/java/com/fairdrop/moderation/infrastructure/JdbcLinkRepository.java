package com.fairdrop.moderation.infrastructure;

import com.fairdrop.moderation.domain.*;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.*;

@Repository
public class JdbcLinkRepository implements LinkRepository {
    private final JdbcClient db;

    public JdbcLinkRepository(JdbcClient db) {
        this.db = db;
    }

    public void add(Post p, Map<String, Long> phones, LocalDateTime now) {
        insert(p, p.authorId(), "AUTHOR", null, now);
        phones.forEach(
                (phone, user) ->
                        insert(
                                p,
                                user,
                                "PHONE",
                                phone.substring(0, 3) + "****" + phone.substring(7),
                                now));
    }

    private void insert(Post p, long user, String signal, String masked, LocalDateTime now) {
        db.sql(
                        "INSERT IGNORE INTO"
                            + " fd_scalper_link(post_id,user_id,`signal`,phone_masked,post_created_at,created_at)"
                            + " VALUES (?,?,?,?,?,?)")
                .params(p.id(), user, signal, masked, p.createdAt(), now)
                .update();
    }

    public void delete(long post) {
        db.sql("DELETE FROM fd_scalper_link WHERE post_id=?").param(post).update();
    }

    public List<ScalperLink> since(LocalDateTime start) {
        return db.sql("SELECT * FROM fd_scalper_link WHERE post_created_at>=?")
                .param(start)
                .query(ScalperLink.class)
                .list();
    }

    public List<ScalperLink> forUsers(Collection<Long> users) {
        if (users.isEmpty()) return List.of();
        return db.sql("SELECT * FROM fd_scalper_link WHERE user_id IN (:ids) ORDER BY id DESC")
                .param("ids", users)
                .query(ScalperLink.class)
                .list();
    }
}
