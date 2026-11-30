package com.fairdrop.moderation.application;

import com.fairdrop.draw.DrawExclusionQuery;
import com.fairdrop.drop.DropQueryService;
import com.fairdrop.moderation.domain.*;

import org.springframework.stereotype.Service;

import java.time.*;
import java.util.*;

@Service
public class ScalperLeadQuery {
    public record Evidence(
            long linkId,
            String signal,
            String phoneMasked,
            long postId,
            String postKind,
            long postDropId,
            OffsetDateTime postCreatedAt,
            String content,
            String decidedBy,
            boolean countsForThisDrop) {}

    public record LeadView(
            long id,
            long userId,
            String nickname,
            String phoneMasked,
            LeadStatus status,
            long evidenceLinkId,
            long latestLinkId,
            Long reviewedLinkId,
            String exclusionReason,
            String note,
            Long reviewerId,
            OffsetDateTime decidedAt,
            boolean evidenceRevoked,
            List<Evidence> evidence) {}

    public record Page(
            long dropId,
            String dropStatus,
            boolean frozen,
            OffsetDateTime closesAt,
            Map<String, Integer> summary,
            List<LeadView> items) {}

    private final DropQueryService drops;
    private final DrawExclusionQuery draw;
    private final LeadAssessment assessment;
    private final LinkRepository links;
    private final PostRepository posts;
    private final UserDirectory users;
    private final ModerationProperties config;

    public ScalperLeadQuery(
            DropQueryService drops,
            DrawExclusionQuery draw,
            LeadAssessment assessment,
            LinkRepository links,
            PostRepository posts,
            UserDirectory users,
            ModerationProperties config) {
        this.drops = drops;
        this.draw = draw;
        this.assessment = assessment;
        this.links = links;
        this.posts = posts;
        this.users = users;
        this.config = config;
    }

    static OffsetDateTime time(LocalDateTime t) {
        return t == null ? null : t.atOffset(ZoneOffset.ofHours(8));
    }

    public Page page(long id, LeadStatus filter) {
        var drop = drops.requireInActiveSkin(id);
        var close = drop.getClosesAt();
        var s = assessment.assess(id, close);
        var summary = new LinkedHashMap<String, Integer>();
        for (var value : LeadStatus.values()) summary.put(value.name(), 0);
        var ids = new ArrayList<Long>();
        for (var l : s.leads().values()) {
            summary.merge(l.status().name(), 1, Integer::sum);
            if (filter == null || filter == l.status()) ids.add(l.userId());
        }
        var briefs = users.briefs(ids);
        var evidence = new HashMap<Long, List<Evidence>>();
        var cache = new HashMap<Long, Post>();
        for (var link : links.forUsers(ids)) {
            var p = cache.computeIfAbsent(link.postId(), key -> posts.get(key).orElseThrow());
            evidence.computeIfAbsent(link.userId(), k -> new ArrayList<>())
                    .add(
                            new Evidence(
                                    link.id(),
                                    link.signal(),
                                    link.phoneMasked(),
                                    p.id(),
                                    p.kind(),
                                    p.dropId(),
                                    time(p.createdAt()),
                                    p.content(),
                                    p.decidedBy(),
                                    LeadRules.inWindow(link, close, config.lead().lookback())));
        }
        var items = new ArrayList<LeadView>();
        for (long user : ids) {
            var l = s.leads().get(user);
            var b = briefs.get(user);
            items.add(
                    new LeadView(
                            l.id(),
                            user,
                            b.nickname(),
                            b.phoneMasked(),
                            l.status(),
                            l.evidenceLinkId(),
                            s.latest().getOrDefault(user, 0L),
                            l.reviewedLinkId(),
                            l.exclusionReason(),
                            l.note(),
                            l.reviewerId(),
                            time(l.decidedAt()),
                            s.evidenceRevoked().contains(user),
                            evidence.getOrDefault(user, List.of())));
        }
        summary.put("unreviewed", s.unreviewed().size());
        summary.put("evidenceRevoked", s.evidenceRevoked().size());
        return new Page(
                id, drop.getStatus().name(), draw.isFrozen(id), time(close), summary, items);
    }
}
