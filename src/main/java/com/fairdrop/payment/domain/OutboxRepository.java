package com.fairdrop.payment.domain;

import java.util.*;

public interface OutboxRepository {
    void append(BackfillEvent e);

    List<OutboxEvent> pending();

    Optional<OutboxEvent> find(long id);

    void sent(long id);

    void retry(long id);
}
