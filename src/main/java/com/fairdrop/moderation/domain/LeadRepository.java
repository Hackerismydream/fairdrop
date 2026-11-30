package com.fairdrop.moderation.domain;

import java.time.LocalDateTime;
import java.util.*;

public interface LeadRepository {
    List<ScalperLead> forDrop(long drop);

    void add(long drop, long user, LeadStatus status, long evidence, LocalDateTime now);

    void sync(ScalperLead lead, LeadStatus next, long evidence, String reason, LocalDateTime now);

    boolean decide(
            ScalperLead lead,
            LeadStatus expected,
            LeadStatus next,
            long reviewed,
            long admin,
            String note,
            String reason,
            LocalDateTime now);
}
