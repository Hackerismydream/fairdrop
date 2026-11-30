package com.fairdrop.moderation.application;

import com.fairdrop.common.BizException;
import com.fairdrop.moderation.domain.*;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.*;
import java.util.*;

@Service
public class JudgeService {
    private static final Set<String> LABELS =
            Set.of(
                    "PROXY_DRAW",
                    "GUARANTEED_WIN",
                    "ACCOUNT_TRADE",
                    "RESALE",
                    "CONTACT_DIVERSION",
                    "OTHER");
    private final PostRepository posts;
    private final ReviewRepository reviews;
    private final LinkRepository links;
    private final UserDirectory users;
    private final RuleCatalog rules;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    private final TransactionTemplate tx;

    public JudgeService(
            PostRepository posts,
            ReviewRepository reviews,
            LinkRepository links,
            UserDirectory users,
            RuleCatalog rules,
            ApplicationEventPublisher events,
            Clock clock,
            TransactionTemplate tx) {
        this.posts = posts;
        this.reviews = reviews;
        this.links = links;
        this.users = users;
        this.rules = rules;
        this.events = events;
        this.clock = clock;
        this.tx = tx;
    }

    public Post judge(
            long id, String decision, PostStatus expected, List<String> labels, long admin) {
        if (!Set.of("NORMAL", "SCALPER").contains(decision) || !LABELS.containsAll(labels))
            throw BizException.badRequest("INVALID_REQUEST", "判定或标签无效");
        var p = posts.get(id).orElseThrow(PostService::missing);
        if (p.status() != expected) throw changed();
        if (decision.equals(p.finalVerdict()))
            throw BizException.conflict("POST_SAME_VERDICT", "结论未改变");
        var phones =
                decision.equals("SCALPER")
                        ? users.idsByPhones(
                                rules.get(p.ruleVersion()).evaluate(p.content()).phones())
                        : Map.<String, Long>of();
        return tx.execute(
                status -> {
                    var now = LocalDateTime.now(clock);
                    if (!posts.judge(id, expected, decision, now)) throw changed();
                    reviews.finish(p, decision, labels, admin, now);
                    if (decision.equals("SCALPER")) links.add(p, phones, now);
                    else links.delete(id);
                    var candidates = new HashSet<>(phones.values());
                    candidates.add(p.authorId());
                    events.publishEvent(new ScalperEvidenceChanged(Set.copyOf(candidates)));
                    return posts.get(id).orElseThrow();
                });
    }

    private static BizException changed() {
        return BizException.conflict("POST_STATUS_CHANGED", "帖子状态已改变");
    }
}
