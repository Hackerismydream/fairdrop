package com.fairdrop.cs.domain;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface CsRepository {
    Optional<CsSession> session(String no);

    Optional<CsSession> byToken(String hash);

    Optional<CsSession> byAgent(String id);

    void token(long id, String hash);

    void revoke(long id, String expectedHash);

    boolean attached(long id, String agentId);

    void create(long user, String no, String run);

    int countActive(long user);

    int countToday(long user);

    LocalDateTime now();

    List<CsSession> mine(long user);

    List<CsSession> page(String status, long offset, int size);

    long count(String status);

    boolean change(long id, String from, String to, String reason, String note);

    boolean claim(long id, int limit);

    boolean finish(long id, int turn);

    void message(
            long id,
            int turn,
            String role,
            String clientId,
            String text,
            String result,
            String error,
            String tools);

    List<CsMessage> messages(long id);

    Integer replay(long id, String clientId);

    String blocked(long id);

    List<CsSession> interrupted(Duration age);

    void revokeAll();

    List<CsSession> stale(Duration age, boolean all);

    boolean closeIdle(long id, Duration age);

    boolean claimPurge(long id, Duration age);

    void purge(CsSession session);

    List<CsAction> actions(long id);

    Optional<CsAction> action(String no);

    CsAction request(CsSession s, String orderNo, String no, Duration ttl);

    boolean claimAction(CsAction a);

    void expire();

    void expire(String no);

    boolean update(String no, String from, String to, String error);

    List<CsAction> stuckActions();
}
