package com.fairdrop.moderation.application;

import com.fairdrop.drop.DropQueryService;
import com.fairdrop.moderation.domain.*;
import com.fairdrop.registration.readiness.DrawReadinessContributor;

import org.springframework.stereotype.Component;

import java.util.*;

@Component
public class ScalperLeadReadiness implements DrawReadinessContributor {
    private final DropQueryService drops;
    private final PostRepository posts;
    private final ReviewRepository reviews;
    private final RegistrationLookup registrations;
    private final LeadAssessment assessment;
    private final ModerationProperties config;

    public ScalperLeadReadiness(
            DropQueryService drops,
            PostRepository posts,
            ReviewRepository reviews,
            RegistrationLookup registrations,
            LeadAssessment assessment,
            ModerationProperties config) {
        this.drops = drops;
        this.posts = posts;
        this.reviews = reviews;
        this.registrations = registrations;
        this.assessment = assessment;
        this.config = config;
    }

    public List<String> check(long id) {
        var close = drops.requireInActiveSkin(id).getClosesAt();
        if (!posts.hasPosts()) return List.of();
        var start = close.minus(config.lead().lookback());
        var reasons = new ArrayList<String>();
        long queued = posts.queuedBetween(start, close);
        if (queued > 0) reasons.add("截止前发的帖子还有 " + queued + " 条在排队等审核，审完才能确定黄牛线索");
        var open = reviews.candidates(start, close);
        if (!open.isEmpty()) {
            Set<Long> ids = new HashSet<>();
            open.forEach(ids::addAll);
            var registered =
                    ids.isEmpty() ? Set.<Long>of() : registrations.registeredAmong(id, ids);
            long count = open.stream().filter(r -> !Collections.disjoint(r, registered)).count();
            if (count > 0) reasons.add("有 " + count + " 条待人工审核的帖子关联到本场登记的账号，审完才能开抽");
        }
        var live = assessment.assess(id, close);
        if (!live.unreviewed().isEmpty())
            reasons.add("有 " + live.unreviewed().size() + " 个关联到黄牛帖的登记账号还没复核（黄牛线索页）");
        if (!live.evidenceRevoked().isEmpty())
            reasons.add("有 " + live.evidenceRevoked().size() + " 个已剔除的账号证据已撤销，请到黄牛线索页确认");
        return reasons;
    }
}
