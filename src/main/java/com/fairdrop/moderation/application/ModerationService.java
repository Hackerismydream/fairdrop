package com.fairdrop.moderation.application;

import com.fairdrop.moderation.domain.*;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.*;
import java.util.*;

@Service
public class ModerationService {
    public enum Result {
        CONCLUDED,
        ALREADY_DONE,
        DEFERRED
    }

    private final PostRepository posts;
    private final LinkRepository links;
    private final ReviewRepository reviews;
    private final RuleCatalog rules;
    private final UserDirectory users;
    private final PostJudge judge;
    private final Clock clock;
    private final TransactionTemplate tx;
    private final ApplicationEventPublisher events;
    private final ModerationProperties config;

    public ModerationService(
            PostRepository posts,
            LinkRepository links,
            ReviewRepository reviews,
            RuleCatalog rules,
            UserDirectory users,
            PostJudge judge,
            Clock clock,
            TransactionTemplate tx,
            ApplicationEventPublisher events,
            ModerationProperties config) {
        this.posts = posts;
        this.links = links;
        this.reviews = reviews;
        this.rules = rules;
        this.users = users;
        this.judge = judge;
        this.clock = clock;
        this.tx = tx;
        this.events = events;
        this.config = config;
    }

    public Result moderate(long id) {
        Post p = posts.get(id).orElse(null);
        if (p == null || !p.status().queued()) return Result.ALREADY_DONE;
        var now = LocalDateTime.now(clock);
        int attempt = 0;
        if (!p.ruleVerdict().equals("BLOCK")) {
            if (liveLease(p, now)) return deferLease(p);
            if (p.modelAttempt() < config.maxModelAttempts()) {
                if (!posts.claim(
                        id,
                        p.modelAttempt(),
                        config.maxModelAttempts(),
                        now,
                        now.minus(config.modelClaimLease()))) {
                    var other = posts.get(id).orElseThrow();
                    return other.status().queued() ? deferLease(other) : Result.ALREADY_DONE;
                }
                attempt = p.modelAttempt() + 1;
            }
        }
        var match = rules.get(p.ruleVersion()).evaluate(p.content());
        var result =
                new ModerationChain()
                        .run(
                                p.ruleVerdict(),
                                match.keyword(),
                                judge,
                                new PostJudge.Request(
                                        String.valueOf(id), attempt, p.kind(), p.content(), null));
        if (result.outcome().equals("DEFERRED")) {
            posts.defer(
                    id, attempt, LocalDateTime.now(clock).plus(config.inFlightRedispatchAfter()));
            return Result.DEFERRED;
        }
        var phones =
                result.outcome().equals("PASS")
                        ? Map.<String, Long>of()
                        : users.idsByPhones(match.phones());
        return tx.execute(
                status -> {
                    var at = LocalDateTime.now(clock);
                    if (!posts.conclude(id, result, at)) {
                        status.setRollbackOnly();
                        return Result.ALREADY_DONE;
                    }
                    if (!result.outcome().equals("PASS")) {
                        var candidates = new HashSet<>(phones.values());
                        candidates.add(p.authorId());
                        if (result.outcome().equals("BLOCK")) links.add(p, phones, at);
                        else reviews.open(p, result.reason(), candidates, at);
                        events.publishEvent(new ScalperEvidenceChanged(Set.copyOf(candidates)));
                    }
                    return Result.CONCLUDED;
                });
    }

    private boolean liveLease(Post p, LocalDateTime now) {
        return p.modelClaimedAt() != null
                && now.isBefore(p.modelClaimedAt().plus(config.modelClaimLease()));
    }

    private Result deferLease(Post p) {
        posts.defer(p.id(), p.modelAttempt(), p.modelClaimedAt().plus(config.modelClaimLease()));
        return Result.DEFERRED;
    }
}
