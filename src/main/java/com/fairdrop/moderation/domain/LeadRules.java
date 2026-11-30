package com.fairdrop.moderation.domain;

import java.time.*;
import java.util.*;

public final class LeadRules {
    public record Snapshot(
            Map<Long, Long> latest,
            Map<Long, ScalperLead> leads,
            Map<Long, String> exclusions,
            Set<Long> unreviewed,
            Set<Long> evidenceRevoked) {}

    public static boolean inWindow(ScalperLink link, LocalDateTime closesAt, Duration lookback) {
        return !link.postCreatedAt().isBefore(closesAt.minus(lookback))
                && (link.signal().equals("AUTHOR") || link.postCreatedAt().isBefore(closesAt));
    }

    public static Snapshot assess(
            LocalDateTime close,
            Duration lookback,
            List<ScalperLink> links,
            Set<Long> registered,
            List<ScalperLead> leads,
            Map<Long, String> exclusions) {
        var latest = new LinkedHashMap<Long, Long>();
        for (var link : links)
            if (registered.contains(link.userId()) && inWindow(link, close, lookback))
                latest.merge(link.userId(), link.id(), Math::max);
        var pending = new HashSet<>(latest.keySet());
        var revoked = new HashSet<Long>();
        var byUser = new LinkedHashMap<Long, ScalperLead>();
        for (var lead : leads) {
            long user = lead.userId();
            byUser.put(user, lead);
            if (lead.status() == LeadStatus.EXCLUDED) {
                if (!exclusions.containsKey(user)) pending.add(user);
                else if (!latest.containsKey(user)) revoked.add(user);
                else pending.remove(user);
            }
            if (lead.status() == LeadStatus.DISMISSED
                    && lead.reviewedLinkId() >= latest.getOrDefault(user, 0L)) pending.remove(user);
        }
        return new Snapshot(latest, byUser, exclusions, pending, revoked);
    }
}
