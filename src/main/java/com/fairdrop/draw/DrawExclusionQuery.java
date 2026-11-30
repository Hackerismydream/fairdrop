package com.fairdrop.draw;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.util.*;

@Component
public class DrawExclusionQuery {
    private final JdbcClient db;

    public DrawExclusionQuery(JdbcClient db) {
        this.db = db;
    }

    public boolean isFrozen(long dropId) {
        return db.sql("SELECT EXISTS(SELECT 1 FROM fd_draw WHERE drop_id=? AND round_no=1)")
                .param(dropId)
                .query(Boolean.class)
                .single();
    }

    public Map<Long, String> exclusionReasons(long dropId, Collection<Long> userIds) {
        var ids = List.copyOf(userIds);
        var result = new HashMap<Long, String>();
        for (int i = 0; i < ids.size(); i += 1000) {
            db.sql(
                            "SELECT user_id,reason_code FROM fd_draw_exclusion WHERE drop_id=:drop"
                                + " AND user_id IN (:ids)")
                    .param("drop", dropId)
                    .param("ids", ids.subList(i, Math.min(i + 1000, ids.size())))
                    .query((rs, n) -> Map.entry(rs.getLong(1), rs.getString(2)))
                    .list()
                    .forEach(e -> result.put(e.getKey(), e.getValue()));
        }
        return result;
    }
}
