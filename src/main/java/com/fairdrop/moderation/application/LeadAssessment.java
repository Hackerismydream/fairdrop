package com.fairdrop.moderation.application;

import com.fairdrop.draw.DrawExclusionQuery;
import com.fairdrop.moderation.domain.*;

import org.springframework.stereotype.Service;

import java.time.*;
import java.util.*;

@Service
public class LeadAssessment {
    private final LeadRepository leads;
    private final LinkRepository links;
    private final RegistrationLookup registrations;
    private final DrawExclusionQuery draw;
    private final Duration lookback;

    public LeadAssessment(
            LeadRepository leads,
            LinkRepository links,
            RegistrationLookup registrations,
            DrawExclusionQuery draw,
            ModerationProperties config) {
        this.leads = leads;
        this.links = links;
        this.registrations = registrations;
        this.draw = draw;
        this.lookback = config.lead().lookback();
    }

    public LeadRules.Snapshot assess(long id, LocalDateTime close) {
        var recent = links.since(close.minus(lookback));
        var rows = leads.forDrop(id);
        var linked =
                recent.stream()
                        .filter(l -> LeadRules.inWindow(l, close, lookback))
                        .map(ScalperLink::userId)
                        .distinct()
                        .toList();
        var registered =
                linked.isEmpty() ? Set.<Long>of() : registrations.registeredAmong(id, linked);
        var excluded =
                rows.stream()
                        .filter(l -> l.status() == LeadStatus.EXCLUDED)
                        .map(ScalperLead::userId)
                        .toList();
        return LeadRules.assess(
                close, lookback, recent, registered, rows, draw.exclusionReasons(id, excluded));
    }
}
